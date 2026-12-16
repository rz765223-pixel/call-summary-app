package __PKG__;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.DocumentsContract;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * העלאה ישירה של הקלטות שיחה מהטלפון לשרת (בלי DriveSync ובלי SMS Backup).
 * תיקיית ההקלטות נבחרת פעם אחת (הרשאת גישה לתיקייה בלבד, לא לכל הקבצים בטלפון).
 * שם איש הקשר והמספר נלקחים מיומן השיחות של הטלפון, אם ניתנה הרשאה.
 */
public class RecSyncCore {
    static final String PREFS = "recsync";
    static final Pattern AUDIO = Pattern.compile("(?i).*\\.(aac|mp3|m4a|wav|ogg|flac|amr|opus|3gp)$");
    static final int MAX_PER_RUN = 5;
    static final long MAX_BYTES = 25L * 1024 * 1024;
    static final long MIN_AGE_MS = 60_000;
    static final Object LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static class F { String id, name; long modified, size; }

    static JSONObject status(Context c) {
        SharedPreferences p = prefs(c);
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", p.getBoolean("enabled", false));
            o.put("folder", p.getString("folderName", ""));
            o.put("hasFolder", p.getString("tree", null) != null);
            o.put("connected", p.getString("url", null) != null && p.getString("key", null) != null);
            o.put("callLog", c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED);
            o.put("lastRun", p.getLong("lastRun", 0));
            o.put("lastMsg", p.getString("lastMsg", ""));
            o.put("count", p.getInt("count", 0));
            o.put("since", p.getLong("since", 0));
            o.put("notify", p.getBoolean("notify", false));
            o.put("wa", p.getBoolean("wa", false));
            o.put("waCount", p.getInt("waCount", 0));
            o.put("waLast", p.getLong("waLast", 0));
            String lst = android.provider.Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            o.put("waAccess", lst != null && lst.contains(c.getPackageName()));
            o.put("notifyPerm", Build.VERSION.SDK_INT < 33 || c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED);
        } catch (Exception ignored) { }
        return o;
    }

    static void note(Context c, String msg) {
        prefs(c).edit().putLong("lastRun", System.currentTimeMillis()).putString("lastMsg", msg).apply();
    }

    /** ריצה אחת ברקע: העלאת הקלטות (אם פעילה) ואז התראות על שיחות שסוכמו (אם פעילות). */
    static void runAll(Context c) {
        try { run(c); } catch (Exception ignored) { }
        try { waSend(c); } catch (Exception ignored) { }
        try { news(c); } catch (Exception ignored) { }
    }

    /** שולח לשרת את הודעות הוואטסאפ שנאספו מההתראות */
    static void waSend(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null);
        if (url == null || key == null) return;
        JSONArray q;
        synchronized (LOCK) { q = new JSONArray(p.getString("waQueue", "[]")); }
        if (q.length() == 0) return;
        JSONArray args = new JSONArray(); args.put(q);
        JSONObject req = new JSONObject(); req.put("k", key); req.put("fn", "appWaIngest"); req.put("args", args);
        JSONObject res = post(url, req.toString());
        if (!res.optBoolean("ok", false)) return;
        synchronized (LOCK) {
            JSONArray cur = new JSONArray(p.getString("waQueue", "[]")), rest = new JSONArray();
            for (int i = q.length(); i < cur.length(); i++) rest.put(cur.get(i));   // מה שנוסף בזמן השליחה נשאר
            p.edit().putString("waQueue", rest.toString()).putLong("waLast", System.currentTimeMillis())
                    .putInt("waCount", p.getInt("waCount", 0) + q.length()).apply();
        }
    }

    /** שואל את השרת אילו שיחות סוכמו מאז הפעם הקודמת, ומציג התראה לכל אחת */
    static void news(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null);
        if (!p.getBoolean("notify", false) || url == null || key == null) return;
        long since = p.getLong("newsSince", 0);
        JSONObject req = new JSONObject();
        JSONArray args = new JSONArray(); args.put(since);
        req.put("k", key); req.put("fn", "appCallNews"); req.put("args", args);
        JSONObject res = post(url, req.toString());
        if (!res.optBoolean("ok", false)) return;
        JSONObject r = res.optJSONObject("r"); if (r == null) return;
        JSONArray items = r.optJSONArray("items");
        long max = since == 0 ? r.optLong("now", System.currentTimeMillis()) : since;
        if (since != 0 && items != null) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("calls", "סיכומי שיחות", NotificationManager.IMPORTANCE_DEFAULT));
            Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            PendingIntent pi = open == null ? null : PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            boolean can = Build.VERSION.SDK_INT < 33 || c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
            for (int i = 0; i < items.length(); i++) {
                JSONObject x = items.getJSONObject(i);
                max = Math.max(max, x.optLong("t", 0));
                if (!can) continue;
                int tasks = x.optInt("tasks", 0);
                String who = x.optString("who", "");
                String title = x.optString("title", "");
                if (title.isEmpty()) title = "שיחה" + (who.isEmpty() ? "" : " עם " + who) + (tasks > 0 ? " · " + (tasks == 1 ? "משימה אחת חדשה" : tasks + " משימות חדשות") : "");
                String body = x.optString("summary", "") + (tasks > 0 ? "\nלחיצה פותחת את המשימות לאישור." : "");
                NotificationCompat.Builder b = new NotificationCompat.Builder(c, "calls")
                        .setSmallIcon(android.R.drawable.sym_action_call)
                        .setContentTitle(title).setContentText(x.optString("summary", ""))
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                        .setAutoCancel(true);
                if (pi != null) b.setContentIntent(pi);
                nm.notify((int) (x.optLong("t", i) % 100000), b.build());
            }
        }
        p.edit().putLong("newsSince", max).apply();
    }

    /** העלאה: עד MAX_PER_RUN הקלטות חדשות. מחזיר כמה הועלו. */
    static int run(Context c) {
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            String tree = p.getString("tree", null), url = p.getString("url", null), key = p.getString("key", null);
            if (!p.getBoolean("enabled", false)) return 0;
            if (tree == null) { note(c, "לא נבחרה תיקיית הקלטות"); return 0; }
            if (url == null || key == null) { note(c, "האפליקציה לא מחוברת לשרת"); return 0; }
            long since = p.getLong("since", 0);
            Set<String> done = new HashSet<>(p.getStringSet("done", new HashSet<>()));
            List<F> files = new ArrayList<>();
            try {
                Uri t = Uri.parse(tree);
                list(c, t, DocumentsContract.getTreeDocumentId(t), files, 0);
            } catch (Exception e) {
                note(c, "אין גישה לתיקייה. צריך לבחור אותה שוב. (" + e.getMessage() + ")");
                return 0;
            }
            files.sort((a, b) -> Long.compare(a.modified, b.modified));
            long now = System.currentTimeMillis();
            int sent = 0, waiting = 0;
            for (F f : files) {
                String sig = f.name + "|" + f.size;
                if (f.modified < since || done.contains(sig)) continue;
                if (now - f.modified < MIN_AGE_MS) continue;            // אולי עוד נכתבת
                if (f.size > MAX_BYTES) { done.add(sig); continue; }
                if (sent >= MAX_PER_RUN) { waiting++; continue; }
                try {
                    JSONObject meta = callMeta(c, f.modified);
                    meta.put("modified", f.modified);
                    meta.put("size", f.size);
                    byte[] bytes = read(c, Uri.parse(tree), f.id);
                    JSONArray args = new JSONArray();
                    args.put(f.name);
                    args.put(Base64.encodeToString(bytes, Base64.NO_WRAP));
                    args.put(meta);
                    JSONObject req = new JSONObject();
                    req.put("k", key); req.put("fn", "appUploadRecording"); req.put("args", args);
                    JSONObject res = post(url, req.toString());
                    if (!res.optBoolean("ok", false)) {
                        note(c, "שגיאה מהשרת: " + res.optString("err", "לא ידוע"));
                        break;
                    }
                    done.add(sig); sent++;
                    p.edit().putStringSet("done", new HashSet<>(done)).putInt("count", p.getInt("count", 0) + 1).apply();
                } catch (Exception e) {
                    note(c, "ההעלאה נכשלה, ננסה שוב: " + e.getMessage());
                    return sent;
                }
            }
            p.edit().putStringSet("done", new HashSet<>(done)).apply();
            note(c, sent > 0 ? "הועלו " + sent + " הקלטות" + (waiting > 0 ? ", עוד " + waiting + " בתור" : "")
                    : (waiting > 0 ? waiting + " הקלטות בתור" : "אין הקלטות חדשות"));
            return sent;
        }
    }

    static void list(Context c, Uri tree, String docId, List<F> out, int depth) {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = { DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE };
        try (Cursor cur = c.getContentResolver().query(kids, cols, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                String id = cur.getString(0), name = cur.getString(1), mime = cur.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth < 2) list(c, tree, id, out, depth + 1);
                    continue;
                }
                if (name == null || !AUDIO.matcher(name).matches()) continue;
                F f = new F(); f.id = id; f.name = name; f.modified = cur.getLong(3); f.size = cur.getLong(4);
                out.add(f);
            }
        }
    }

    static byte[] read(Context c, Uri tree, String docId) throws Exception {
        Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, docId);
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            if (in == null) throw new Exception("לא ניתן לקרוא את הקובץ");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    /** השיחה ביומן שהסתיימה הכי קרוב לזמן שבו קובץ ההקלטה נסגר */
    static JSONObject callMeta(Context c, long modified) {
        JSONObject m = new JSONObject();
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return m;
        String[] cols = { CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION };
        String sel = CallLog.Calls.DATE + " > ? AND " + CallLog.Calls.DATE + " < ?";
        String[] args = { String.valueOf(modified - 4 * 3600_000L), String.valueOf(modified + 120_000L) };
        try (Cursor cur = c.getContentResolver().query(CallLog.Calls.CONTENT_URI, cols, sel, args, CallLog.Calls.DATE + " DESC")) {
            if (cur == null) return m;
            long best = Long.MAX_VALUE;
            while (cur.moveToNext()) {
                long start = cur.getLong(3), dur = cur.getLong(4);
                if (dur <= 0) continue;
                long diff = Math.abs(start + dur * 1000 - modified);
                if (diff < best && diff < 5 * 60_000L) {
                    best = diff;
                    m.put("number", cur.getString(0) == null ? "" : cur.getString(0));
                    m.put("name", cur.getString(1) == null ? "" : cur.getString(1));
                    m.put("type", cur.getInt(2));
                    m.put("date", start);
                    m.put("duration", dur);
                }
            }
        } catch (Exception ignored) { }
        return m;
    }

    /** POST לסקריפט (כמו האפליקציה עצמה), כולל המעבר (redirect) של גוגל לתשובה */
    static JSONObject post(String url, String body) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(30_000); h.setReadTimeout(300_000);
        h.setRequestMethod("POST"); h.setDoOutput(true); h.setInstanceFollowRedirects(false);
        h.setRequestProperty("Content-Type", "text/plain;charset=utf-8");
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        h.setFixedLengthStreamingMode(data.length);
        try (OutputStream os = h.getOutputStream()) { os.write(data); }
        int code = h.getResponseCode();
        for (int i = 0; i < 5 && code >= 300 && code < 400; i++) {
            String loc = h.getHeaderField("Location");
            h.disconnect();
            if (loc == null) break;
            h = (HttpURLConnection) new URL(loc).openConnection();
            h.setConnectTimeout(30_000); h.setReadTimeout(120_000); h.setInstanceFollowRedirects(false);
            code = h.getResponseCode();
        }
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        if (in != null) { byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) b.write(buf, 0, n); in.close(); }
        h.disconnect();
        String txt = b.toString("UTF-8");
        try { return new JSONObject(txt); }
        catch (Exception e) { throw new Exception("תשובה לא צפויה מהשרת (" + code + ")"); }
    }
}
