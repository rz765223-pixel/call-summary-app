package __PKG__;

import android.app.Notification;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.content.Context;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * קורא התראות של וואטסאפ (רגיל ועסקי) – רק כשהמשתמש אישר "גישה להתראות" והפעיל את זה באפליקציה.
 * שומר שם שולח, טקסט ושעה בתור מקומי; העבודה ברקע שולחת אותם לשרת. קבוצות לא נקראות.
 */
public class WaListener extends NotificationListenerService {
    static final String[] PKGS = { "com.whatsapp", "com.whatsapp.w4b" };

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            String pkg = sbn.getPackageName();
            boolean wa = false; for (String p : PKGS) if (p.equals(pkg)) wa = true;
            if (!wa) return;
            SharedPreferences p = RecSyncCore.prefs(this);
            if (!p.getBoolean("wa", false)) return;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            Bundle ex = n.extras;
            if (ex == null || ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return;
            JSONArray q = new JSONArray(p.getString("waQueue", "[]"));
            JSONArray seen = new JSONArray(p.getString("waSeen", "[]"));
            String title = String.valueOf(ex.getCharSequence(Notification.EXTRA_TITLE, ""));
            Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
            int added = 0;
            if (msgs != null && msgs.length > 0) {
                for (Parcelable m : msgs) {
                    if (!(m instanceof Bundle)) continue;
                    Bundle b = (Bundle) m;
                    CharSequence text = b.getCharSequence("text");
                    long ts = b.getLong("time", sbn.getPostTime());
                    CharSequence sender = b.getCharSequence("sender");
                    String name = sender != null ? sender.toString() : title;
                    added += add(this, q, seen, name, text == null ? "" : text.toString(), ts, pkg);
                }
            } else {
                CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
                added += add(this, q, seen, title, text == null ? "" : text.toString(), sbn.getPostTime(), pkg);
            }
            if (added == 0) return;
            while (seen.length() > 300) seen.remove(0);
            while (q.length() > 300) q.remove(0);
            p.edit().putString("waQueue", q.toString()).putString("waSeen", seen.toString()).apply();
            RecSyncPlugin.now(getApplicationContext());
        } catch (Exception ignored) { }
    }

    /** סוג הודעת מדיה לפי הטקסט של ההתראה (עברית ואנגלית) */
    static String kindOf(String t) {
        if (t.startsWith("🎤") || t.contains("הודעה קולית") || t.contains("Voice message")) return "voice";
        if (t.startsWith("🎵") || t.startsWith("🎧")) return "audio";
        if (t.startsWith("📷") || t.startsWith("🖼")) return "image";
        if (t.startsWith("🎥") || t.startsWith("📹")) return "video";
        if (t.startsWith("📄") || t.startsWith("📎")) return "doc";
        return null;
    }

    /** מספר הטלפון של השולח לפי השם שלו באנשי הקשר בטלפון (אם יש הרשאה לאנשי קשר) */
    static String numberOf(Context c, String name) {
        try {
            if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return "";
            try (Cursor cur = c.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ ContactsContract.CommonDataKinds.Phone.NUMBER },
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " = ?", new String[]{ name }, null)) {
                if (cur != null && cur.moveToFirst()) return cur.getString(0);
            }
        } catch (Exception ignored) { }
        return "";
    }

    static int add(Context c, JSONArray q, JSONArray seen, String name, String text, long ts, String pkg) throws Exception {
        name = name == null ? "" : name.trim();
        text = text == null ? "" : text.trim();
        if (name.isEmpty() || text.isEmpty() || name.equalsIgnoreCase("WhatsApp")) return 0;
        if (text.matches("^\\d+ (new messages|הודעות חדשות).*") || text.matches("^\\d+ הודעות.*")) return 0;
        String id = Integer.toHexString((name + "|" + text + "|" + (ts / 1000)).hashCode());
        for (int i = 0; i < seen.length(); i++) if (id.equals(seen.getString(i))) return 0;
        seen.put(id);
        JSONObject o = new JSONObject();
        o.put("id", id + Long.toHexString(ts)); o.put("name", name); o.put("text", text); o.put("ts", ts);
        o.put("app", "com.whatsapp.w4b".equals(pkg) ? "wab" : "wa");   // וואטסאפ עסקי או רגיל
        String num = numberOf(c, name); if (!num.isEmpty()) o.put("num", num);
        q.put(o);
        String kind = kindOf(text);
        if (kind != null) RecSyncCore.hint(name, ts, kind);   // הודעת מדיה: הקובץ עצמו יגיע לתיקיית וואטסאפ
        return 1;
    }
}
