package __PKG__;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** תזכורות למשימות לפי שעה מדויקת.
    הרשימה מגיעה מהמסך (מיד, גם בלי קליטה) ומהשרת (כל רבע שעה, כדי שתזכורת שנקבעה במכשיר אחר תצלצל גם כאן).
    בכל רגע קבוע שעון מעורר אחד: לתזכורת הקרובה. כשהוא מצלצל מוצגות כל התזכורות שהגיע זמנן, ונקבע הבא. */
public class Remind extends BroadcastReceiver {
    static final String FIRE = "bizmind.remind.FIRE", DONE = "bizmind.remind.DONE", LATER = "bizmind.remind.LATER";
    static final long LATE = 12 * 3600_000L, SNOOZE = 10 * 60_000L, KEEP = 3 * 86400_000L;
    static final Object LOCK = new Object();

    /* ===== לוגיקה בלי אנדרואיד (נבדקת בנפרד) ===== */
    static String key(JSONObject o) { return o.optLong("w") + "|" + o.optString("t"); }
    /** מתי לצלצל בפועל: השעה שנקבעה, או השעה שנדחתה אליה */
    static long at(JSONObject o, JSONObject snooze) { return snooze.optLong(key(o), o.optLong("w")); }
    static List<JSONObject> due(JSONArray list, JSONObject shown, JSONObject snooze, long now) {
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i); if (o == null) continue;
            long a = at(o, snooze);
            if (a <= now && now - a < LATE && shown.optLong(key(o), 0) != a) out.add(o);
        }
        return out;
    }
    static long next(JSONArray list, JSONObject snooze, long now) {
        long n = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i); if (o == null) continue;
            long a = at(o, snooze);
            if (a > now && (n == 0 || a < n)) n = a;
        }
        return n;
    }
    /** רשימה מהשרת: לא דורסת משימות שיש להן שינוי במכשיר שעוד לא נשלח (hold, או מזהה זמני שלילי) */
    static JSONArray merge(JSONArray server, JSONArray local, JSONArray hold) throws Exception {
        Set<String> h = new HashSet<>();
        for (int i = 0; i < hold.length(); i++) h.add(hold.optString(i));
        JSONArray out = new JSONArray();
        for (int i = 0; i < server.length(); i++) {
            JSONObject o = server.optJSONObject(i); if (o == null || h.contains(o.optString("r"))) continue;
            if (o.optString("p").isEmpty()) for (int j = 0; j < local.length(); j++) {   // הטלפון ידוע רק למסך
                JSONObject l = local.optJSONObject(j);
                if (l != null && l.optString("r").equals(o.optString("r"))) { o.put("p", l.optString("p")); o.put("n", l.optString("n")); }
            }
            out.put(o);
        }
        for (int i = 0; i < local.length(); i++) {
            JSONObject l = local.optJSONObject(i); if (l == null) continue;
            String r = l.optString("r"); if (r.startsWith("-") || h.contains(r)) out.put(l);
        }
        return out;
    }
    /** מה שסומן "בוצע" בהתראה לא חוזר, גם אם הרשימה שהגיעה עוד לא יודעת על זה */
    static JSONArray without(JSONArray list, JSONObject done) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < list.length(); i++) { JSONObject o = list.optJSONObject(i); if (o != null && !done.has(key(o))) out.put(o); }
        return out;
    }
    static void prune(JSONObject m, long now) {
        List<String> old = new ArrayList<>();
        for (Iterator<String> it = m.keys(); it.hasNext(); ) { String k = it.next(); if (now - m.optLong(k, 0) > KEEP) old.add(k); }
        for (String k : old) m.remove(k);
    }

    /* ===== שמירה במכשיר ===== */
    static JSONArray arr(SharedPreferences p, String k) { try { return new JSONArray(p.getString(k, "[]")); } catch (Exception e) { return new JSONArray(); } }
    static JSONObject obj(SharedPreferences p, String k) { try { return new JSONObject(p.getString(k, "{}")); } catch (Exception e) { return new JSONObject(); } }
    static int id(String key) { return 400000 + Math.abs(key.hashCode() % 90000); }
    static NotificationManager nm(Context c) { return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE); }

    static void set(Context c, JSONArray list, JSONArray hold) {
        synchronized (LOCK) {
            SharedPreferences p = RecSyncCore.prefs(c);
            JSONArray l = without(list, obj(p, "remDone"));
            SharedPreferences.Editor ed = p.edit().putString("remList", l.toString());
            if (hold != null) ed.putString("remHold", hold.toString());
            // התראה של משימה שכבר נסגרה במכשיר אחר, או שהשעה שלה שונתה, יורדת
            Set<String> have = new HashSet<>(); JSONArray on = arr(p, "remOn"), left = new JSONArray();
            for (int i = 0; i < l.length(); i++) have.add(key(l.optJSONObject(i)));
            for (int i = 0; i < on.length(); i++) { String k = on.optString(i); if (have.contains(k)) left.put(k); else nm(c).cancel(id(k)); }
            ed.putString("remOn", left.toString()).apply();
        }
        ring(c);
    }

    /** מציג את כל מה שהגיע זמנו, וקובע את השעון המעורר הבא */
    static void ring(Context c) {
        synchronized (LOCK) {
            SharedPreferences p = RecSyncCore.prefs(c);
            JSONArray l = arr(p, "remList"), on = arr(p, "remOn");
            JSONObject shown = obj(p, "remShown"), snooze = obj(p, "remSnooze");
            long now = System.currentTimeMillis();
            List<JSONObject> d = due(l, shown, snooze, now);
            for (JSONObject o : d) {
                try { show(c, o, now); shown.put(key(o), at(o, snooze)); on.put(key(o)); } catch (Exception e) { android.util.Log.e("Remind", "show", e); }
            }
            if (!d.isEmpty()) {
                prune(shown, now); prune(snooze, now);
                while (on.length() > 60) on.remove(0);
                p.edit().putString("remShown", shown.toString()).putString("remSnooze", snooze.toString()).putString("remOn", on.toString()).apply();
            }
            arm(c, next(l, snooze, now));
        }
    }

    static boolean exact(Context c) {
        return Build.VERSION.SDK_INT < 31 || ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).canScheduleExactAlarms();
    }
    static void arm(Context c, long when) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = PendingIntent.getBroadcast(c, 7700, new Intent(c, Remind.class).setAction(FIRE), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (when <= 0) am.cancel(pi);
            // שעון מעורר אמיתי: מצלצל בדיוק בזמן גם כשהמכשיר ישן וגם במצב חיסכון בסוללה
            else if (exact(c)) am.setAlarmClock(new AlarmManager.AlarmClockInfo(when, open(c, "", 7701)), pi);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        }
    }

    static PendingIntent open(Context c, String row, int code) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        if (i == null) i = new Intent(c, MainActivity.class);
        i.putExtra("remRow", row);
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
    static PendingIntent act(Context c, String action, JSONObject o, int code) {
        Intent i = new Intent(c, Remind.class).setAction(action).putExtra("key", key(o)).putExtra("r", o.optString("r")).putExtra("t", o.optString("t"));
        return PendingIntent.getBroadcast(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void show(Context c, JSONObject o, long now) {
        NotificationManager nm = nm(c);
        int res = c.getResources().getIdentifier("bizmind_chime", "raw", c.getPackageName());
        Uri sound = res == 0 ? null : Uri.parse("android.resource://" + c.getPackageName() + "/" + res);
        long[] buzz = { 0, 400, 200, 400, 200, 600 };
        // לפי "צלצול והקראה": בשעות השקט או בזמן הקלטת פגישה רק רטט. ואם בחרת שתזכורת תצלצל גם כשהטלפון על שקט: כמו שעון מעורר
        JSONObject set = Quiet.get(c); boolean loud = set.optBoolean("remLoud");
        boolean quiet = Meet.live != null || (!set.optBoolean("remNight", true) && Quiet.now(c));
        String chan = quiet ? "remindq" : loud ? "remindl" : "remind1";
        if (quiet) sound = null;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(chan, quiet ? "תזכורות בשעות השקט" : loud ? "תזכורות שמצלצלות גם על שקט" : "תזכורות למשימות", NotificationManager.IMPORTANCE_HIGH);
            ch.enableVibration(true); ch.setVibrationPattern(buzz);
            if (sound == null) ch.setSound(null, null); else ch.setSound(sound, new android.media.AudioAttributes.Builder()
                    .setUsage(loud ? android.media.AudioAttributes.USAGE_ALARM : android.media.AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            nm.createNotificationChannel(ch);
        }
        String k = key(o), who = o.optString("n"), tel = o.optString("p").replaceAll("[^0-9+*]", "");
        long w = o.optLong("w");
        String time = new java.text.SimpleDateFormat(now - w > 20 * 3600_000L ? "d/M HH:mm" : "HH:mm", java.util.Locale.US).format(new java.util.Date(w));
        int n = id(k), code = 410000 + (n - 400000) * 4;
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, chan)
                .setSmallIcon(RecSyncCore.bird(c, android.R.drawable.ic_popup_reminder))
                .setContentTitle(o.optString("t"))
                .setContentText("תזכורת ל-" + time + (who.isEmpty() ? "" : " · " + who))
                .setStyle(new NotificationCompat.BigTextStyle().bigText(o.optString("t") + "\nתזכורת ל-" + time + (who.isEmpty() ? "" : " · " + who)))
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVibrate(buzz).setAutoCancel(true)
                .setContentIntent(open(c, o.optString("r"), code));
        if (sound != null) { if (loud) b.setSound(sound, android.media.AudioManager.STREAM_ALARM); else b.setSound(sound); }
        if (!tel.isEmpty()) b.addAction(android.R.drawable.sym_action_call, "התקשר",
                PendingIntent.getActivity(c, code + 1, new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(tel))), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        b.addAction(android.R.drawable.ic_popup_reminder, "עוד 10 דקות", act(c, LATER, o, code + 2));
        if (!o.optString("r").startsWith("-")) b.addAction(android.R.drawable.checkbox_on_background, "בוצע", act(c, DONE, o, code + 3));
        nm.notify(n, b.build());
    }

    @Override public void onReceive(Context c, Intent i) {
        try {
            String a = String.valueOf(i.getAction()), k = i.getStringExtra("key");
            if ((DONE.equals(a) || LATER.equals(a)) && k != null) synchronized (LOCK) {
                SharedPreferences p = RecSyncCore.prefs(c);
                long now = System.currentTimeMillis();
                nm(c).cancel(id(k));
                if (LATER.equals(a)) { JSONObject s = obj(p, "remSnooze"); s.put(k, now + SNOOZE); p.edit().putString("remSnooze", s.toString()).apply(); }
                else {
                    JSONObject d = obj(p, "remDone"); prune(d, now); d.put(k, now);
                    JSONArray acts = arr(p, "remActs"); acts.put(new JSONObject().put("r", i.getStringExtra("r")).put("t", i.getStringExtra("t")));
                    p.edit().putString("remDone", d.toString()).putString("remActs", acts.toString()).putString("remList", without(arr(p, "remList"), d).toString()).apply();
                    RecSyncPlugin.now(c);   // נשלח לשרת ברגע שיש קליטה
                }
            }
            ring(c);   // גם אחרי הפעלה מחדש של המכשיר, עדכון של האפליקציה או שינוי שעון
        } catch (Exception e) { android.util.Log.e("Remind", "receive", e); }
    }

    /* ===== מול השרת (רץ ברקע, ב-RecSyncCore.runAll) ===== */
    static JSONObject call(Context c, String fn, JSONArray args) throws Exception {
        SharedPreferences p = RecSyncCore.prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null);
        if (url == null || key == null) return null;
        JSONObject res = RecSyncCore.post(url, new JSONObject().put("k", key).put("fn", fn).put("args", args).toString());
        return res.optBoolean("ok", false) ? res : null;
    }
    static void flush(Context c) throws Exception {
        while (true) {
            JSONObject a; SharedPreferences p = RecSyncCore.prefs(c);
            synchronized (LOCK) { a = arr(p, "remActs").optJSONObject(0); }
            if (a == null) return;
            if (call(c, "appRemindDone", new JSONArray().put(Long.parseLong(a.optString("r"))).put(a.optString("t"))) == null) return;
            synchronized (LOCK) { JSONArray l = arr(p, "remActs"); if (l.length() > 0) l.remove(0); p.edit().putString("remActs", l.toString()).putBoolean("remDirty", true).apply(); }
        }
    }
    static void sync(Context c) throws Exception {
        JSONObject res = call(c, "appReminders", new JSONArray());
        JSONArray s = res == null ? null : res.optJSONArray("r");
        if (s == null) return;
        SharedPreferences p = RecSyncCore.prefs(c);
        JSONArray l;
        synchronized (LOCK) { l = merge(s, arr(p, "remList"), arr(p, "remHold")); }
        set(c, l, null);
    }
}
