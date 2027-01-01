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

    static SharedPreferences prefs(Context c) { if (ctx == null && c != null) ctx = c.getApplicationContext(); return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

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
            o.put("contacts", c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED);
            o.put("contactsCount", p.getInt("contactsCount", 0));
            o.put("missed", p.getBoolean("missed", true));
            o.put("waTree", p.getString("waTree", null) != null);
            o.put("waFolder", p.getString("waFolderName", ""));
            o.put("waMediaCount", p.getInt("waMediaCount", 0));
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
        try { Remind.flush(c); } catch (Exception ignored) { }
        try { Remind.sync(c); } catch (Exception ignored) { }
        try { Meet.flush(c); } catch (Exception ignored) { }
        try { run(c); } catch (Exception ignored) { }
        try { waSend(c); } catch (Exception ignored) { }
        try { news(c); } catch (Exception ignored) { }
        try { missed(c); } catch (Exception ignored) { }
        try { phoneContacts(c); } catch (Exception ignored) { }
        try { waMedia(c); } catch (Exception ignored) { }
    }

    /* ===== קבצי מדיה מוואטסאפ (רגיל ועסקי) =====
       ההתראה אומרת "ממי" ו"מתי" (hint), והקובץ מופיע בתיקיית המדיה של וואטסאפ בערך באותו זמן.
       מתאימים לפי סוג וזמן, ושולחים לשרת: הודעה קולית מתומללת, תמונה/מסמך נשמרים בדרייב. */
    static void hint(String name, long ts, String kind) {
        Context c = ctx; if (c == null) return;
        synchronized (LOCK) {
            SharedPreferences p = prefs(c);
            try {
                JSONArray h = new JSONArray(p.getString("waHints", "[]"));
                JSONObject o = new JSONObject(); o.put("name", name); o.put("ts", ts); o.put("kind", kind);
                h.put(o); while (h.length() > 80) h.remove(0);
                p.edit().putString("waHints", h.toString()).apply();
            } catch (Exception ignored) { }
        }
    }
    static Context ctx;
    static final long MEDIA_MAX = 15L * 1024 * 1024;
    static String folderKind(String dir) {
        String d = dir.toLowerCase();
        if (d.contains("voice notes")) return "voice";
        if (d.contains("images")) return "image";
        if (d.contains("documents")) return "doc";
        if (d.contains("video")) return "video";
        if (d.contains("audio")) return "audio";
        return null;
    }
    static boolean walkDir(String name) {
        String n = name.toLowerCase();
        return n.equals("com.whatsapp") || n.equals("com.whatsapp.w4b") || n.equals("whatsapp") || n.equals("whatsapp business")
                || n.equals("media") || n.equals("android") || folderKind(n) != null || n.matches("\\d{6}");
    }
    static class MF { String id, name, kind; long modified, size; }
    static void walkMedia(Context c, Uri tree, String docId, String kind, List<MF> out, int depth, long since) {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = { DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE };
        try (Cursor cur = c.getContentResolver().query(kids, cols, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                String id = cur.getString(0), name = cur.getString(1), mime = cur.getString(2);
                if (name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth >= 7 || name.equalsIgnoreCase("Sent") || name.startsWith(".") || name.equalsIgnoreCase("Private") || !walkDir(name)) continue;
                    if (name.matches("\\d{6}") && cur.getLong(3) > 0 && cur.getLong(3) < since - 8 * 86400_000L) continue;   // שבועות ישנים של הודעות קוליות
                    String k = folderKind(name);
                    walkMedia(c, tree, id, k != null ? k : kind, out, depth + 1, since);
                    continue;
                }
                if (kind == null || cur.getLong(3) <= since || name.startsWith(".")) continue;
                MF f = new MF(); f.id = id; f.name = name; f.kind = kind; f.modified = cur.getLong(3); f.size = cur.getLong(4);
                out.add(f);
            }
        }
    }
    static void waMedia(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null), tree = p.getString("waTree", null);
        if (url == null || key == null || tree == null || !p.getBoolean("wa", false)) return;
        long now = System.currentTimeMillis();
        long since = p.getLong("waMediaSince", 0);
        if (since == 0) { p.edit().putLong("waMediaSince", now).apply(); return; }   // רק ממה שמגיע מעכשיו
        List<MF> files = new ArrayList<>();
        Uri t = Uri.parse(tree);
        walkMedia(c, t, DocumentsContract.getTreeDocumentId(t), null, files, 0, since);
        files.sort((a, b) -> Long.compare(a.modified, b.modified));
        JSONArray hints;
        synchronized (LOCK) { hints = new JSONArray(p.getString("waHints", "[]")); }
        boolean[] used = new boolean[hints.length()];
        long newSince = since; int sent = 0;
        for (MF f : files) {
            if (now - f.modified < 20_000L) break;                       // אולי עוד יורד
            newSince = Math.max(newSince, f.modified);
            if (f.size > MEDIA_MAX || sent >= 6) { if (sent >= 6) { newSince = f.modified - 1; break; } continue; }
            // ההתראה הקרובה ביותר בזמן, מאותו סוג (תמונה ומסמך לפעמים מתחלפים)
            int best = -1; long bd = Long.MAX_VALUE;
            for (int i = 0; i < hints.length(); i++) {
                if (used[i]) continue;
                JSONObject h = hints.getJSONObject(i);
                String hk = h.optString("kind");
                boolean ok = hk.equals(f.kind) || (f.kind.equals("audio") && hk.equals("voice")) || (f.kind.equals("doc") && hk.equals("image"));
                long d = Math.abs(f.modified - h.optLong("ts"));
                if (ok && d < 5 * 60_000L && d < bd) { bd = d; best = i; }
            }
            if (best < 0) continue;                                     // לא ידוע ממי – לא שולחים
            used[best] = true;
            JSONObject h = hints.getJSONObject(best);
            JSONObject meta = new JSONObject();
            meta.put("name", h.optString("name")); meta.put("ts", h.optLong("ts")); meta.put("kind", f.kind); meta.put("file", f.name);
            JSONArray args = new JSONArray(); args.put(meta); args.put(Base64.encodeToString(read(c, t, f.id), Base64.NO_WRAP));
            JSONObject req = new JSONObject(); req.put("k", key); req.put("fn", "appWaMedia"); req.put("args", args);
            JSONObject res = post(url, req.toString());
            if (!res.optBoolean("ok", false)) { newSince = f.modified - 1; break; }
            sent++;
            p.edit().putInt("waMediaCount", p.getInt("waMediaCount", 0) + 1).apply();
        }
        // התראות שכבר הותאמו יוצאות מהרשימה
        synchronized (LOCK) {
            JSONArray cur = new JSONArray(p.getString("waHints", "[]")), rest = new JSONArray();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject h = cur.getJSONObject(i);
                boolean drop = now - h.optLong("ts") > 3 * 3600_000L;
                for (int j = 0; j < hints.length(); j++) if (used[j] && hints.getJSONObject(j).toString().equals(h.toString())) drop = true;
                if (!drop) rest.put(h);
            }
            p.edit().putString("waHints", rest.toString()).putLong("waMediaSince", newSince).apply();
        }
    }

    /** ערוץ התראות עם הצליל של האפליקציה (res/raw/bizmind_chime). ערוץ שנוצר כבר לא משנה צליל, לכן שמות חדשים. */
    static void channel(Context c, NotificationManager nm, String id, String name) {
        if (Build.VERSION.SDK_INT < 26) return;
        try { nm.deleteNotificationChannel("calls"); nm.deleteNotificationChannel("missed"); } catch (Exception ignored) { }
        NotificationChannel ch = new NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT);
        int res = c.getResources().getIdentifier("bizmind_chime", "raw", c.getPackageName());
        if (res != 0) {
            android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
            ch.setSound(Uri.parse("android.resource://" + c.getPackageName() + "/" + res), aa);
        }
        nm.createNotificationChannel(ch);
    }

    static int bird(Context c, int fallback) { int r = c.getResources().getIdentifier("ic_stat_bird", "drawable", c.getPackageName()); return r != 0 ? r : fallback; }

    static String tail(String n) { String d = n == null ? "" : n.replaceAll("\\D", ""); return d.length() > 9 ? d.substring(d.length() - 9) : d; }

    /** שיחות שלא נענו ושלא חזרת אליהן תוך חצי שעה: משימה "לחזור ל..." בשרת + התראה עם כפתור "התקשר" */
    /** טאבלט או טלפון – לפי רוחב המסך הקטן (600dp ומעלה = טאבלט) */
    static String device(Context c) {
        try { return c.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? "tablet" : "phone"; } catch (Exception e) { return ""; }
    }

    static void missed(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null);
        if (url == null || key == null || !p.getBoolean("missed", true)) return;
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return;
        long now = System.currentTimeMillis(), until = now - 30 * 60_000L;
        long since = p.getLong("missedSince", 0);
        if (since == 0) { p.edit().putLong("missedSince", until).apply(); return; }   // מתחילים מעכשיו, בלי ההיסטוריה
        if (until <= since) return;
        String[] cols = { CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION };
        List<Object[]> all = new ArrayList<>();
        try (Cursor cur = c.getContentResolver().query(CallLog.Calls.CONTENT_URI, cols, CallLog.Calls.DATE + " > ?",
                new String[]{ String.valueOf(since) }, CallLog.Calls.DATE + " ASC")) {
            if (cur == null) return;
            while (cur.moveToNext()) all.add(new Object[]{ cur.getString(0), cur.getString(1), cur.getInt(2), cur.getLong(3), cur.getLong(4) });
        }
        JSONArray out = new JSONArray(); java.util.Set<String> seen = new java.util.HashSet<>();
        // שיחות שחזרת אליהן (יוצאות, או נכנסות שנענו) – נשלחות לשרת, כדי שיסגור "לחזור ל..." גם כשחזרת מהמכשיר השני
        JSONArray backs = new JSONArray();
        for (Object[] y : all) {
            int ty = (Integer) y[2];
            if (ty == CallLog.Calls.OUTGOING_TYPE || (ty == CallLog.Calls.INCOMING_TYPE && (Long) y[4] > 0)) {
                String n = (String) y[0]; if (n == null || tail(n).length() < 7) continue;
                JSONObject b = new JSONObject(); b.put("num", n); b.put("t", (Long) y[3]); backs.put(b);
            }
        }
        for (int i = 0; i < all.size(); i++) {
            Object[] x = all.get(i);
            int type = (Integer) x[2]; long t = (Long) x[3]; String num = tail((String) x[0]);
            if (t > until || num.length() < 7) continue;
            if (type != CallLog.Calls.MISSED_TYPE && type != 5 /* REJECTED */) continue;
            boolean back = false;
            for (int j = i + 1; j < all.size(); j++) {
                Object[] y = all.get(j);
                if (!num.equals(tail((String) y[0]))) continue;
                int ty = (Integer) y[2];
                if (ty == CallLog.Calls.OUTGOING_TYPE || (ty == CallLog.Calls.INCOMING_TYPE && (Long) y[4] > 0)) { back = true; break; }
            }
            if (back || !seen.add(num)) continue;   // כמה שיחות מאותו מספר = משימה אחת
            JSONObject o = new JSONObject();
            o.put("num", x[0] == null ? "" : x[0]); o.put("name", x[1] == null ? "" : x[1]); o.put("t", t);
            out.put(o);
        }
        if (out.length() > 0 || backs.length() > 0) {
            JSONArray args = new JSONArray(); args.put(out); args.put(device(c)); args.put(backs);
            JSONObject req = new JSONObject(); req.put("k", key); req.put("fn", "appMissedCalls"); req.put("args", args);
            JSONObject res = post(url, req.toString());
            if (!res.optBoolean("ok", false)) return;
            boolean can = Build.VERSION.SDK_INT < 33 || c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
            if (can) {
                NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
                channel(c, nm, "missed2", "שיחות שלא חזרת אליהן");
                Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
                PendingIntent pi = open == null ? null : PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                for (int i = 0; i < out.length(); i++) {
                    JSONObject o = out.getJSONObject(i);
                    String who = o.optString("name", ""); if (who.isEmpty()) who = o.optString("num", "");
                    Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + o.optString("num", "")));
                    PendingIntent dp = PendingIntent.getActivity(c, 1000 + i, dial, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    NotificationCompat.Builder b = new NotificationCompat.Builder(c, "missed2").setSilent(Quiet.now(c))
                            .setSmallIcon(bird(c, android.R.drawable.sym_call_missed))
                            .setContentTitle("עוד לא חזרת ל" + who)
                            .setContentText("שיחה שלא נענתה. נוספה משימה \"לחזור\" לאישור.")
                            .addAction(android.R.drawable.sym_action_call, "התקשר", dp)
                            .setAutoCancel(true);
                    if (pi != null) b.setContentIntent(pi);
                    nm.notify((int) (o.optLong("t", i) % 100000) + 200000, b.build());
                }
            }
        }
        p.edit().putLong("missedSince", until).apply();
    }

    /** פעם ביום: כל אנשי הקשר במכשיר (מכל חשבונות הגוגל שבו) – שם, מספר ומייל – כדי שכל שיחה, הודעה ומייל יזוהו.
        נשלח בחלקים של 3,000, בלי מגבלה על הכמות. */
    static void phoneContacts(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", null), key = p.getString("key", null);
        if (url == null || key == null) return;
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return;
        long now = System.currentTimeMillis();
        boolean first = p.getInt("contactsVer", 0) < 2;   // גרסה חדשה: שולחים מיד את כל הרשימה
        if (!first && now - p.getLong("contactsAt", 0) < 23 * 3600_000L) return;
        java.util.Map<Long, String> mail = new java.util.HashMap<>(), mailName = new java.util.HashMap<>();
        String[] ec = { android.provider.ContactsContract.CommonDataKinds.Email.CONTACT_ID, android.provider.ContactsContract.CommonDataKinds.Email.ADDRESS,
                android.provider.ContactsContract.CommonDataKinds.Email.DISPLAY_NAME };
        try (Cursor cur = c.getContentResolver().query(android.provider.ContactsContract.CommonDataKinds.Email.CONTENT_URI, ec, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) { long id = cur.getLong(0); String a = cur.getString(1);
                if (a != null && !mail.containsKey(id)) { mail.put(id, a); mailName.put(id, cur.getString(2)); } }
        } catch (Exception ignored) { }
        JSONArray list = new JSONArray(); java.util.Set<String> seen = new java.util.HashSet<>(); java.util.Set<Long> withPhone = new java.util.HashSet<>();
        String[] cols = { android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTACT_ID };
        try (Cursor cur = c.getContentResolver().query(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                String n = cur.getString(0), num = cur.getString(1); long id = cur.getLong(2);
                if (n == null || num == null) continue;
                if (!seen.add(n + "|" + tail(num))) continue;   // אותו אדם שמור בכמה חשבונות = פעם אחת
                withPhone.add(id);
                JSONArray r = new JSONArray(); r.put(n); r.put(num); r.put(mail.containsKey(id) ? mail.get(id) : ""); list.put(r);
            }
        }
        for (java.util.Map.Entry<Long, String> e : mail.entrySet()) {   // אנשי קשר עם מייל בלבד
            if (withPhone.contains(e.getKey())) continue;
            String n = mailName.get(e.getKey()); if (n == null) n = "";
            if (!seen.add(n + "|" + e.getValue())) continue;
            JSONArray r = new JSONArray(); r.put(n); r.put(""); r.put(e.getValue()); list.put(r);
        }
        if (list.length() == 0) return;
        int size = 3000, parts = (list.length() + size - 1) / size;
        for (int i = 0; i < parts; i++) {
            JSONArray chunk = new JSONArray();
            for (int j = i * size; j < Math.min(list.length(), (i + 1) * size); j++) chunk.put(list.get(j));
            JSONArray args = new JSONArray(); args.put(chunk); args.put(device(c)); args.put(i); args.put(parts);
            JSONObject req = new JSONObject(); req.put("k", key); req.put("fn", "appPhoneContacts"); req.put("args", args);
            JSONObject res = post(url, req.toString());
            if (!res.optBoolean("ok", false)) return;   // ננסה שוב בבדיקה הבאה
        }
        p.edit().putLong("contactsAt", now).putInt("contactsCount", list.length()).putInt("contactsVer", 2).apply();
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
            channel(c, nm, "calls2", "סיכומי שיחות");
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
                NotificationCompat.Builder b = new NotificationCompat.Builder(c, "calls2").setSilent(Quiet.now(c))
                        .setSmallIcon(bird(c, android.R.drawable.sym_action_call))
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
            // קבצים ישנים שכבר היו בתיקייה כשהתחלנו – לא מעלים. קובץ שנכנס לתיקייה אחר כך (גם אם התאריך שלו ישן,
            // למשל הקלטה שהעתקת) – כן מעלים. בפעם הראשונה רושמים את כל הישנים שכבר שם.
            boolean seed = !p.contains("seenOld");
            Set<String> seenOld = new HashSet<>(p.getStringSet("seenOld", new HashSet<>()));
            if (seed) for (F f : files) if (f.modified < since) seenOld.add(f.name + "|" + f.size);
            for (F f : files) {
                String sig = f.name + "|" + f.size;
                if (done.contains(sig) || (f.modified < since && seenOld.contains(sig))) continue;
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
            p.edit().putStringSet("done", new HashSet<>(done)).putStringSet("seenOld", seenOld).apply();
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
