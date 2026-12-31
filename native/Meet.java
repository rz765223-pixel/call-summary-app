package __PKG__;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import androidx.core.app.NotificationCompat;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** הקלטת פגישה.
    ההקלטה נכתבת כל הזמן לקובץ במכשיר (גם בלי קליטה, גם במסך כבוי), בפורמט שכל שנייה בו עומדת בפני עצמה:
    אם האפליקציה נסגרת באמצע, מה שהוקלט עד אז שמור. כשיש קליטה הקובץ עולה לשרת בחלקים של 8 דקות,
    והשרת מתמלל ומסכם רק אחרי שלוחצים "סיום". הקובץ נמחק מהמכשיר שבוע אחרי שהגיע לשרת.
    לכל פגישה תיקייה: files/meet/<מזהה>/audio.aac ו-meta.json. */
public class Meet extends Service {
    static final String PAUSE = "bizmind.meet.PAUSE", RESUME = "bizmind.meet.RESUME", STOP = "bizmind.meet.STOP", START = "bizmind.meet.START";
    static final int RATE = 16000, BITS = 32000, NOTE = 430000;
    static final double PART = 480, TAIL = 120;                 // שניות: אורך חלק, ושארית שמצטרפת לחלק האחרון
    static final long KEEP = 7 * 86400_000L, MAX_MS = 6 * 3600_000L;
    static final Object LOCK = new Object(), SEND = new Object();
    static volatile Meet live;                                  // השירות שמקליט עכשיו

    /* ===== לוגיקה בלי אנדרואיד (נבדקת בנפרד) ===== */
    /** כמה בתים מההתחלה הם מסגרות שלמות, עד max שניות. out[0] = כמה שניות יצא. */
    static int frames(byte[] b, int n, double max, double[] out) {
        int i = 0; double per = 1024.0 / RATE, s = 0;
        while (i + 7 <= n && s < max) {
            if ((b[i] & 255) != 255 || (b[i + 1] & 0xF6) != 0xF0) {      // שארית של מסגרת שנקטעה (למשל האפליקציה נסגרה): מדלגים עד המסגרת הבאה
                int j = i + 1; while (j + 1 < n && !((b[j] & 255) == 255 && (b[j + 1] & 0xF6) == 0xF0)) j++;
                if (j + 1 >= n) break; i = j; continue;
            }
            int len = ((b[i + 3] & 3) << 11) | ((b[i + 4] & 255) << 3) | ((b[i + 5] & 255) >> 5);
            if (len < 8) { i++; continue; }
            if (i + len > n) break;
            i += len; s += per;
        }
        out[0] = s; return i;
    }
    static class Cut { byte[] data; long end; boolean last; }
    /** החלק הבא לשליחה, או null אם עוד אין. done = ההקלטה הסתיימה ואפשר לשלוח גם את הסוף. */
    static Cut next(File f, long from, boolean done) throws Exception {
        long left = f.length() - from; if (left <= 0) return null;
        byte[] b = new byte[(int) Math.min(left, (long) ((PART + TAIL + 30) * BITS / 8 * 1.6))];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { r.seek(from); r.readFully(b); }
        double[] s = new double[1]; int all = frames(b, b.length, 1e9, s);
        Cut c = new Cut();
        boolean whole = b.length == left;
        if (done && whole && s[0] <= PART + TAIL) { if (all == 0) return null; c.last = true; c.end = f.length(); c.data = Arrays.copyOf(b, all); return c; }
        if (s[0] < PART + 30) return null;                       // באמצע הקלטה: תמיד נשארת שארית לחלק האחרון
        int cut = frames(b, b.length, PART, s); c.end = from + cut; c.data = Arrays.copyOf(b, cut); return c;
    }

    /* ===== קבצים ===== */
    static File root(Context c) { File d = new File(c.getFilesDir(), "meet"); d.mkdirs(); return d; }
    static File dir(Context c, String mid) { return new File(root(c), mid.replaceAll("[^A-Za-z0-9]", "")); }
    static JSONObject read(File d) {
        try (FileInputStream in = new FileInputStream(new File(d, "meta.json"))) {
            byte[] b = new byte[(int) new File(d, "meta.json").length()]; int o = 0, n; while (o < b.length && (n = in.read(b, o, b.length - o)) > 0) o += n;
            return new JSONObject(new String(b, 0, o, StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }
    static void write(File d, JSONObject m) throws Exception {
        File t = new File(d, "meta.tmp");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(m.toString().getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
        if (!t.renameTo(new File(d, "meta.json"))) throw new Exception("rename");
    }
    interface Ed { void go(JSONObject m) throws Exception; }
    static JSONObject edit(Context c, String mid, Ed e) throws Exception {
        synchronized (LOCK) { File d = dir(c, mid); JSONObject m = read(d); if (m == null) return null; e.go(m); write(d, m); return m; }
    }
    static void wipe(File d) { File[] l = d.listFiles(); if (l != null) for (File f : l) f.delete(); d.delete(); }
    static File audio(File d) { return new File(d, "audio.aac"); }

    /** כל הפגישות שבמכשיר. הקלטה שנקטעה (האפליקציה נסגרה) מסומנת כמושהית, וממשיכים או מסיימים אותה */
    static List<JSONObject> all(Context c) {
        List<JSONObject> out = new ArrayList<>(); File[] l = root(c).listFiles(); if (l == null) return out;
        for (File d : l) {
            JSONObject m = read(d); if (m == null) { if (System.currentTimeMillis() - d.lastModified() > 86400_000L) wipe(d); continue; }
            Meet s = live;
            if ("rec".equals(m.optString("st")) && (s == null || !m.optString("mid").equals(s.mid)))
                try { m = edit(c, m.optString("mid"), x -> { x.put("st", "pause"); x.put("cut", true); x.put("sec", length(audio(d))); }); } catch (Exception ignored) { }
            if (m != null) out.add(m);
        }
        out.sort((a, b) -> Long.compare(b.optLong("t0"), a.optLong("t0")));
        return out;
    }
    static double length(File f) { return f.length() / (BITS / 8.0); }   // הערכה, רק לתצוגה

    /* ===== פקודות מהמסך ===== */
    static JSONObject state(Context c) throws Exception {
        Meet s = live; JSONObject o = new JSONObject(); JSONArray a = new JSONArray();
        for (JSONObject m : all(c)) {
            if ("del".equals(m.optString("st"))) continue;
            JSONObject x = new JSONObject();
            for (String k : new String[] { "mid", "t0", "title", "people", "proj", "st", "cut", "sec", "gaps", "part", "up", "err" }) if (m.has(k)) x.put(k, m.get(k));
            x.put("mb", Math.round(audio(dir(c, m.optString("mid"))).length() / 104857.6) / 10.0);
            if (s != null && s.mid.equals(m.optString("mid"))) { x.put("live", true); x.put("sec", s.sec()); x.put("level", s.level()); x.put("mute", s.muted); }
            a.put(x);
        }
        return o.put("ok", true).put("live", s != null).put("list", a);
    }
    static void command(Context c, String action, String mid) {
        Intent i = new Intent(c, Meet.class).setAction(action).putExtra("mid", mid);
        if (Build.VERSION.SDK_INT >= 26 && (START.equals(action) || RESUME.equals(action))) c.startForegroundService(i); else c.startService(i);
    }
    /** פגישה חדשה. מחזיר את המזהה */
    static String create(Context c, JSONObject info) throws Exception {
        if (root(c).getUsableSpace() < 60L * 1048576) throw new Exception("אין מספיק מקום פנוי במכשיר");
        String mid = "an" + Long.toString(System.currentTimeMillis(), 36) + Integer.toString((int) (Math.random() * 1296), 36);
        File d = dir(c, mid); if (!d.mkdirs()) throw new Exception("אי אפשר לשמור במכשיר");
        write(d, new JSONObject().put("mid", mid).put("t0", System.currentTimeMillis()).put("title", info.optString("title")).put("people", info.optJSONArray("people") == null ? new JSONArray() : info.optJSONArray("people"))
                .put("proj", info.optString("proj")).put("st", "pause").put("sec", 0).put("gaps", new JSONArray()).put("sent", 0).put("part", 0));
        return mid;
    }
    /** סיום של פגישה מושהית (גם כזאת שנקטעה), בלי להפעיל את המיקרופון */
    static void finish(Context c, String mid) throws Exception {
        JSONObject m = read(dir(c, mid)); if (m == null) return;
        if (audio(dir(c, mid)).length() < 3 * BITS / 8 && m.optInt("part") == 0) { wipe(dir(c, mid)); return; }
        edit(c, mid, x -> { x.put("st", "done"); x.remove("cut"); });
        RecSyncPlugin.now(c);
    }
    static void drop(Context c, String mid) throws Exception {
        JSONObject m = read(dir(c, mid)); if (m == null) return;
        if (m.optInt("part") == 0 || m.optBoolean("up")) wipe(dir(c, mid));     // לא נשלח עדיין, או שכבר נמצאת בשרת: מוחקים רק מכאן
        else { audio(dir(c, mid)).delete(); edit(c, mid, x -> x.put("st", "del")); RecSyncPlugin.now(c); }
    }

    /* ===== העלאה (רצה ב-RecSyncCore.runAll, ותוך כדי הקלטה) ===== */
    static void flush(Context c) {
        synchronized (SEND) {
            SharedPreferences p = RecSyncCore.prefs(c); String url = p.getString("url", null), key = p.getString("key", null); if (url == null || key == null) return;
            for (JSONObject m : all(c)) {
                String mid = m.optString("mid"); File d = dir(c, mid);
                try {
                    if ("del".equals(m.optString("st"))) { if (post(url, key, "appMeetDrop", new JSONArray().put(mid)) != null) wipe(d); continue; }
                    if (m.optBoolean("up")) { if (System.currentTimeMillis() - m.optLong("upAt") > KEEP) wipe(d); continue; }
                    while (true) {
                        JSONObject x = read(d); if (x == null || "del".equals(x.optString("st"))) break;
                        Cut k = next(audio(d), x.optLong("sent"), "done".equals(x.optString("st"))); if (k == null) break;
                        int part = x.optInt("part") + 1;
                        JSONObject meet = new JSONObject().put("mid", mid).put("part", part).put("last", k.last).put("title", x.optString("title")).put("people", x.optJSONArray("people")).put("proj", x.optString("proj"))
                                .put("gaps", x.optJSONArray("gaps")).put("src", c.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? "tablet" : "phone");
                        JSONObject meta = new JSONObject().put("date", x.optLong("t0")).put("modified", x.optLong("t0")).put("manual", true).put("meet", meet);
                        post(url, key, "appUploadRecording", new JSONArray().put("meeting.aac").put(Base64.encodeToString(k.data, Base64.NO_WRAP)).put(meta));
                        edit(c, mid, y -> { y.put("sent", k.end); y.put("part", part); y.remove("err"); if (k.last) { y.put("up", true); y.put("upAt", System.currentTimeMillis()); } });
                        if (k.last) break;
                    }
                } catch (Exception e) { try { edit(c, mid, y -> y.put("err", String.valueOf(e.getMessage()))); } catch (Exception ignored) { } }
            }
        }
    }
    static JSONObject post(String url, String key, String fn, JSONArray args) throws Exception {
        JSONObject r = RecSyncCore.post(url, new JSONObject().put("k", key).put("fn", fn).put("args", args).toString());
        if (!r.optBoolean("ok", false)) throw new Exception(r.optString("err", "השרת לא ענה")); return r;
    }

    /* ===== השירות עצמו ===== */
    String mid = ""; File file; MediaRecorder rec; FileOutputStream out; PowerManager.WakeLock wake;
    long from, acc; volatile boolean muted; double muteAt = -1; long size, sizeAt, saved, pushed;
    final Handler h = new Handler(Looper.getMainLooper());

    double sec() { return (acc + (rec == null ? 0 : SystemClock.elapsedRealtime() - from)) / 1000.0; }
    int level() { MediaRecorder r = rec; try { return r == null ? 0 : (int) Math.min(100, Math.round(Math.sqrt(r.getMaxAmplitude() / 32767.0) * 130)); } catch (Exception e) { return 0; } }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? "" : String.valueOf(i.getAction()), m = i == null ? null : i.getStringExtra("mid");
        try {
            if ((START.equals(a) || RESUME.equals(a)) && m != null) {
                if (rec != null && !m.equals(mid)) close("pause");
                mid = m; note(true);                             // חייב לבוא מיד, לפני כל דבר אחר
                if (rec == null) open();
            } else if (PAUSE.equals(a)) { if (rec != null) close("pause"); }
            else if (STOP.equals(a)) { String x = mid.isEmpty() ? m : mid; if (rec != null) close("pause"); if (x != null) finish(this, x); }
        } catch (Exception e) {
            android.util.Log.e("Meet", a, e);
            try { if (!mid.isEmpty()) edit(this, mid, x -> { x.put("st", "pause"); x.put("cut", true); x.put("err", "ההקלטה לא נפתחה: " + e.getMessage()); }); } catch (Exception ignored) { }
            release();
        }
        if (rec == null) { live = null; bye(); }
        return START_NOT_STICKY;
    }
    private void bye() { if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE); else stopForeground(true); stopSelf(); }

    @SuppressWarnings("deprecation")
    private void open() throws Exception {
        File d = dir(this, mid); JSONObject m = read(d); if (m == null) throw new Exception("הפגישה לא נמצאה");
        file = audio(d); acc = Math.round(m.optDouble("sec", 0) * 1000);
        out = new FileOutputStream(file, true);                  // ממשיכים את אותו קובץ
        MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
        r.setAudioSource(MediaRecorder.AudioSource.MIC);
        r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS); r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        r.setAudioChannels(1); r.setAudioSamplingRate(RATE); r.setAudioEncodingBitRate(BITS);
        r.setOutputFile(out.getFD());
        r.setOnErrorListener((x, w, e) -> h.post(this::again));
        rec = r; r.prepare(); r.start();
        from = SystemClock.elapsedRealtime(); size = -1; sizeAt = from; muted = false; muteAt = -1; live = this;
        if (wake == null) { wake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bizmind:meet"); wake.setReferenceCounted(false); }
        wake.acquire(MAX_MS + 600_000L);
        edit(this, mid, x -> { x.put("st", "rec"); x.remove("cut"); x.remove("err"); });
        note(false); h.removeCallbacksAndMessages(null); h.postDelayed(this::tick, 2000);
    }
    /** כל שתי שניות: האם המיקרופון תפוס בשיחת טלפון, האם הקובץ באמת גדל, ושמירת המצב */
    private void tick() {
        if (rec == null) return;
        try {
            boolean q = false;
            if (Build.VERSION.SDK_INT >= 29) { AudioRecordingConfiguration c = rec.getActiveRecordingConfiguration(); q = c != null && c.isClientSilenced(); }
            else q = ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).getMode() == AudioManager.MODE_IN_CALL;
            double s = sec();
            if (q != muted) { muted = q; if (q) muteAt = Math.max(0, s - 2); else gap(s); note(false); }
            long now = SystemClock.elapsedRealtime(), z = file.length();
            if (z != size) { size = z; sizeAt = now; } else if (now - sizeAt > 12000) { again(); return; }
            if (now - saved > 30000) { saved = now; edit(this, mid, x -> x.put("sec", s)); if (file.getUsableSpace() < 20L * 1048576) { close("pause"); edit(this, mid, x -> x.put("err", "נגמר המקום במכשיר")); live = null; bye(); return; } }
            if (now - pushed > 60000 && s > PART) { pushed = now; new Thread(() -> flush(getApplicationContext())).start(); }
            if (acc + now - from > MAX_MS) { close("pause"); live = null; bye(); return; }
        } catch (Exception e) { android.util.Log.e("Meet", "tick", e); }
        h.postDelayed(this::tick, 2000);
    }
    private void gap(double to) throws Exception { double a = muteAt; muteAt = -1; if (a >= 0 && to - a > 3) edit(this, mid, x -> x.getJSONArray("gaps").put(new JSONArray().put(Math.round(a)).put(Math.round(to)))); }
    /** המיקרופון נעצר מעצמו: פותחים אותו שוב וממשיכים באותו קובץ */
    private void again() {
        if (rec == null) return;
        try { close("rec"); open(); } catch (Exception e) {
            android.util.Log.e("Meet", "again", e); release();
            try { edit(this, mid, x -> { x.put("st", "pause"); x.put("cut", true); x.put("err", "ההקלטה נעצרה: " + e.getMessage()); }); } catch (Exception ignored) { }
            live = null; bye();
        }
    }
    private void close(String st) throws Exception {
        double s = sec(); if (muted) gap(s); muted = false;
        release(); acc = Math.round(s * 1000);
        edit(this, mid, x -> { x.put("sec", s); x.put("st", st); });
        if (!"rec".equals(st)) live = null;
    }
    private void release() {
        h.removeCallbacksAndMessages(null);
        MediaRecorder r = rec; rec = null;
        if (r != null) { try { r.stop(); } catch (Exception ignored) { } try { r.release(); } catch (Exception ignored) { } }
        if (out != null) { try { out.getFD().sync(); } catch (Exception ignored) { } try { out.close(); } catch (Exception ignored) { } out = null; }
        if (wake != null && wake.isHeld()) wake.release();
    }
    @Override public void onDestroy() { if (rec != null) try { close("pause"); } catch (Exception ignored) { } if (live == this) live = null; super.onDestroy(); }

    private PendingIntent act(String a, int code) { return PendingIntent.getService(this, code, new Intent(this, Meet.class).setAction(a).putExtra("mid", mid), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT); }
    private void note(boolean first) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) { NotificationChannel ch = new NotificationChannel("meet1", "הקלטת פגישה", NotificationManager.IMPORTANCE_LOW); ch.setSound(null, null); nm.createNotificationChannel(ch); }
        Intent o = getPackageManager().getLaunchIntentForPackage(getPackageName()); if (o == null) o = new Intent(this, MainActivity.class); o.putExtra("meet", mid);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, "meet1").setSmallIcon(RecSyncCore.bird(this, android.R.drawable.ic_btn_speak_now))
                .setContentTitle(muted ? "המיקרופון תפוס בשיחת טלפון" : "פגישה מוקלטת").setContentText(muted ? "ההקלטה תמשיך לבד כשהשיחה תסתיים" : "לחיצה פותחת את הפגישה")
                .setOngoing(true).setSilent(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setWhen(System.currentTimeMillis() - Math.round(sec() * 1000)).setShowWhen(true).setUsesChronometer(true)
                .setContentIntent(PendingIntent.getActivity(this, 7710, o, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(android.R.drawable.ic_media_pause, "השהיה", act(PAUSE, 7711)).addAction(android.R.drawable.ic_menu_save, "סיום וסיכום", act(STOP, 7712));
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);
        if (!first) { if (rec != null) nm.notify(NOTE, b.build()); return; }
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTE, b.build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); else startForeground(NOTE, b.build());
    }
    static boolean allowed(Context c) { return c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }
}
