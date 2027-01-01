package __PKG__;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import java.util.Locale;
import com.getcapacitor.JSArray;
import java.util.ArrayList;

import androidx.activity.result.ActivityResult;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

@CapacitorPlugin(name = "RecSync", permissions = {
    @Permission(alias = "calllog", strings = { Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE }),
    @Permission(alias = "contacts", strings = { Manifest.permission.READ_CONTACTS }),
    @Permission(alias = "mic", strings = { Manifest.permission.RECORD_AUDIO }),
    @Permission(alias = "notif", strings = { "android.permission.POST_NOTIFICATIONS" })
})
public class RecSyncPlugin extends Plugin {

    @Override public void load() {
        // בכל פתיחה של האפליקציה: אם ההעלאה פעילה – בדיקה מיידית
        try {
            android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
            takeRow(getActivity().getIntent());
            Remind.ring(getContext());
            // גם בלי העלאת הקלטות: תזכורות שנקבעו במכשיר אחר מגיעות ברקע
            if (p.getString("url", null) != null || p.getBoolean("enabled", false) || p.getBoolean("notify", false) || p.getBoolean("wa", false)) { schedule(getContext()); now(getContext()); }
        } catch (Throwable t) { android.util.Log.e("RecSync", "load", t); }
    }

    static Constraints net() { return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(); }
    static void schedule(Context c) {
        PeriodicWorkRequest r = new PeriodicWorkRequest.Builder(RecSyncWorker.class, 15, TimeUnit.MINUTES).setConstraints(net()).build();
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("recsync", ExistingPeriodicWorkPolicy.KEEP, r);
    }
    static void now(Context c) {
        OneTimeWorkRequest r = new OneTimeWorkRequest.Builder(RecSyncWorker.class).setConstraints(net()).build();
        WorkManager.getInstance(c).enqueueUniqueWork("recsync-now", ExistingWorkPolicy.REPLACE, r);
    }

    private void resolveStatus(PluginCall call) {
        try { call.resolve(JSObject.fromJSONObject(RecSyncCore.status(getContext()))); }
        catch (Exception e) { call.reject(e.getMessage()); }
    }

    @PluginMethod public void status(PluginCall call) { resolveStatus(call); }

    @PluginMethod public void setConn(PluginCall call) {
        String u = call.getString("u"), k = call.getString("k");
        RecSyncCore.prefs(getContext()).edit().putString("url", u).putString("key", k).apply();
        resolveStatus(call);
    }

    @PluginMethod public void pickFolder(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(call, i, "folderPicked");
    }

    @ActivityCallback private void folderPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
            resolveStatus(call); return;
        }
        Uri tree = result.getData().getData();
        try {
            getContext().getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) { call.reject("לא התקבלה הרשאה לתיקייה: " + e.getMessage()); return; }
        String id = DocumentsContract.getTreeDocumentId(tree);
        String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        RecSyncCore.prefs(getContext()).edit().putString("tree", tree.toString()).putString("folderName", name.isEmpty() ? "זיכרון פנימי" : name).apply();
        resolveStatus(call);
    }

    /** העלאה ידנית של הקלטה אחת (למשל הקלטה ישנה): בוחרים קובץ, והוא נשלח לתמלול */
    @PluginMethod public void pickUpload(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("audio/*");
        startActivityForResult(call, i, "uploadPicked");
    }

    @ActivityCallback private void uploadPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) { call.reject("לא נבחר קובץ"); return; }
        final Uri u = result.getData().getData();
        final Context ctx = getContext();
        new Thread(() -> {
            try {
                String name = "recording.m4a"; long modified = System.currentTimeMillis(), size = 0;
                try (android.database.Cursor cur = ctx.getContentResolver().query(u, new String[]{ android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE }, null, null, null)) {
                    if (cur != null && cur.moveToFirst()) { if (cur.getString(0) != null) name = cur.getString(0); size = cur.getLong(1); }
                }
                try (android.database.Cursor cur = ctx.getContentResolver().query(u, new String[]{ DocumentsContract.Document.COLUMN_LAST_MODIFIED }, null, null, null)) {
                    if (cur != null && cur.moveToFirst() && cur.getLong(0) > 0) modified = cur.getLong(0);
                } catch (Exception ignored) { }
                if (size > RecSyncCore.MAX_BYTES) { call.reject("הקובץ גדול מדי (מעל 25MB)"); return; }
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = ctx.getContentResolver().openInputStream(u)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) bo.write(b, 0, n); }
                android.content.SharedPreferences p = RecSyncCore.prefs(ctx);
                String url = p.getString("url", null), key = p.getString("key", null);
                if (url == null || key == null) { call.reject("האפליקציה לא מחוברת לשרת"); return; }
                org.json.JSONObject meta = RecSyncCore.callMeta(ctx, modified);
                meta.put("modified", modified); meta.put("size", bo.size()); meta.put("manual", true);
                org.json.JSONArray args = new org.json.JSONArray();
                args.put(name); args.put(android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)); args.put(meta);
                org.json.JSONObject req = new org.json.JSONObject();
                req.put("k", key); req.put("fn", "appUploadRecording"); req.put("args", args);
                org.json.JSONObject res = RecSyncCore.post(url, req.toString());
                if (!res.optBoolean("ok", false)) { call.reject("שגיאה מהשרת: " + res.optString("err", "לא ידוע")); return; }
                JSObject o = new JSObject(); o.put("ok", true); o.put("name", name); call.resolve(o);
            } catch (Exception e) { call.reject("ההעלאה נכשלה: " + e.getMessage()); }
        }).start();
    }

    /** תיקיית המדיה של וואטסאפ: פותח את הבורר ישר על Android/media */
    @PluginMethod public void pickWaFolder(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Android/media")); } catch (Exception ignored) { }
        startActivityForResult(call, i, "waFolderPicked");
    }

    @ActivityCallback private void waFolderPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) { resolveStatus(call); return; }
        Uri tree = result.getData().getData();
        try { getContext().getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (Exception e) { call.reject("לא התקבלה הרשאה לתיקייה: " + e.getMessage()); return; }
        String id = DocumentsContract.getTreeDocumentId(tree);
        String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        RecSyncCore.prefs(getContext()).edit().putString("waTree", tree.toString()).putString("waFolderName", name).putLong("waMediaSince", System.currentTimeMillis()).apply();
        schedule(getContext());
        resolveStatus(call);
    }

    @PluginMethod public void askCallLog(PluginCall call) {
        if (getPermissionState("calllog") == PermissionState.GRANTED && getPermissionState("contacts") == PermissionState.GRANTED) { resolveStatus(call); return; }
        requestPermissionForAliases(new String[]{ "calllog", "contacts" }, call, "callLogDone");
    }

    @PermissionCallback private void callLogDone(PluginCall call) {
        if (getPermissionState("contacts") == PermissionState.GRANTED) RecSyncCore.prefs(getContext()).edit().putLong("contactsAt", 0).apply();
        else {
            // אנדרואיד כבר לא מציג את חלון הבקשה (נדחה בעבר): פותחים ישר את דף ההרשאות של האפליקציה בהגדרות
            try {
                android.content.Intent i = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", getContext().getPackageName(), null));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) { }
        }
        schedule(getContext()); now(getContext());
        resolveStatus(call);
    }

    /** שיחות שלא נענו: הפעלה/כיבוי */
    @PluginMethod public void setMissed(PluginCall call) {
        RecSyncCore.prefs(getContext()).edit().putBoolean("missed", Boolean.TRUE.equals(call.getBoolean("on", true))).apply();
        resolveStatus(call);
    }

    @PluginMethod public void enable(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
        android.content.SharedPreferences.Editor ed = p.edit().putBoolean("enabled", on);
        // בהפעלה הראשונה: רק הקלטות מהיממה האחרונה (לא כל הארכיון)
        if (on && p.getLong("since", 0) == 0) {
            Integer days = call.getInt("days", 1);
            ed.putLong("since", System.currentTimeMillis() - (days == null ? 1 : days) * 86400_000L);
        }
        ed.apply();
        if (on) { schedule(getContext()); now(getContext()); }
        else if (!p.getBoolean("notify", false) && p.getString("url", null) == null) { WorkManager.getInstance(getContext()).cancelUniqueWork("recsync"); }
        resolveStatus(call);
    }

    /** התראות בסיום שיחה: הפעלה (כולל בקשת הרשאת התראות באנדרואיד 13+) או כיבוי */
    @PluginMethod public void setNotify(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
        p.edit().putBoolean("notify", on).apply();
        if (on) {
            schedule(getContext());
            if (android.os.Build.VERSION.SDK_INT >= 33 && getPermissionState("notif") != PermissionState.GRANTED) {
                requestPermissionForAlias("notif", call, "notifDone"); return;
            }
        } else if (!p.getBoolean("enabled", false) && p.getString("url", null) == null) WorkManager.getInstance(getContext()).cancelUniqueWork("recsync");
        resolveStatus(call);
    }

    @PermissionCallback private void notifDone(PluginCall call) { resolveStatus(call); }

    /** וואטסאפ דרך ההתראות: הפעלה/כיבוי */
    @PluginMethod public void setWa(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        RecSyncCore.prefs(getContext()).edit().putBoolean("wa", on).apply();
        if (on) schedule(getContext());
        resolveStatus(call);
    }

    /** פותח את מסך "גישה להתראות" בהגדרות הטלפון */
    @PluginMethod public void openWaAccess(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) { call.reject("לא הצלחתי לפתוח את ההגדרות: " + e.getMessage()); return; }
        resolveStatus(call);
    }

    /** הכתבה קולית: חלון הדיבור של גוגל, עברית. מחזיר את הטקסט. */

    /* ===== דיבור בעברית מהקול של הטלפון (חינם, בלי מכסה): מהירות, גובה ובחירת קול ===== */
    private TextToSpeech tts; private boolean ttsReady = false; private final java.util.List<Runnable> ttsWait = new ArrayList<>();
    private void withTts(Runnable r) {
        if (ttsReady) { r.run(); return; }
        ttsWait.add(r);
        if (tts == null) tts = new TextToSpeech(getContext(), st -> {
            ttsReady = st == TextToSpeech.SUCCESS;
            if (ttsReady) { try { tts.setLanguage(new Locale("he", "IL")); } catch (Exception ignored) {} }
            for (Runnable x : new ArrayList<>(ttsWait)) x.run(); ttsWait.clear();
        });
    }
    private boolean heVoice(Voice v) { String l = v.getLocale().getLanguage(); return "he".equals(l) || "iw".equals(l); }
    @PluginMethod public void voices(PluginCall call) {
        withTts(() -> {
            JSObject o = new JSObject(); JSArray a = new JSArray();
            if (ttsReady && tts.getVoices() != null) for (Voice v : tts.getVoices()) {
                if (!heVoice(v)) continue;
                JSObject j = new JSObject(); j.put("name", v.getName()); j.put("net", v.isNetworkConnectionRequired()); a.put(j);
            }
            o.put("ok", ttsReady); o.put("voices", a); call.resolve(o);
        });
    }
    @PluginMethod public void speak(PluginCall call) {
        final String text = call.getString("text", ""), voice = call.getString("voice", "");
        final float rate = call.getFloat("rate", 1f), pitch = call.getFloat("pitch", 1f);
        withTts(() -> {
            if (!ttsReady) { call.reject("אין בטלפון מנוע דיבור"); return; }
            try {
                tts.setLanguage(new Locale("he", "IL"));
                if (voice != null && !voice.isEmpty() && tts.getVoices() != null)
                    for (Voice v : tts.getVoices()) if (v.getName().equals(voice)) { tts.setVoice(v); break; }
                tts.setSpeechRate(Math.max(0.5f, Math.min(2f, rate)));
                tts.setPitch(Math.max(0.5f, Math.min(2f, pitch)));
                int r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bm" + System.currentTimeMillis());
                if (r != TextToSpeech.SUCCESS) { call.reject("הדיבור נכשל"); return; }
                call.resolve();
            } catch (Exception e) { call.reject(String.valueOf(e.getMessage())); }
        });
    }

    @PluginMethod public void listen(PluginCall call) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, call.getString("lang", "he-IL"));
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "מדברים…");
        try { startActivityForResult(call, i, "heard"); }
        catch (Exception e) { call.reject("אין במכשיר שירות זיהוי דיבור של גוגל"); }
    }

    @ActivityCallback private void heard(PluginCall call, ActivityResult result) {
        if (call == null) return;
        JSObject o = new JSObject();
        String text = "";
        if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
            ArrayList<String> r = result.getData().getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) text = r.get(0);
        }
        o.put("text", text);
        call.resolve(o);
    }

    /** הורדת גרסה חדשה (APK) והפעלת מסך ההתקנה של אנדרואיד – בלי דפדפן */
    @PluginMethod public void downloadApk(PluginCall call) {
        String url = call.getString("url", "");
        if (url == null || !url.startsWith("https://github.com/")) { call.reject("כתובת לא תקינה"); return; }
        final Context ctx = getContext();
        android.app.DownloadManager dm = (android.app.DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        android.app.DownloadManager.Request rq = new android.app.DownloadManager.Request(Uri.parse(url))
                .setTitle("עדכון לאפליקציה").setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(ctx, android.os.Environment.DIRECTORY_DOWNLOADS, "update-" + System.currentTimeMillis() + ".apk");
        final long id = dm.enqueue(rq);
        android.content.BroadcastReceiver br = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent in) {
                if (in.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                try { c.unregisterReceiver(this); } catch (Exception ignored) { }
                Uri u = dm.getUriForDownloadedFile(id);
                if (u == null) return;
                Intent inst = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                try { c.startActivity(inst); } catch (Exception ignored) { }
            }
        };
        android.content.IntentFilter f = new android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (android.os.Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(br, f, Context.RECEIVER_EXPORTED); else ctx.registerReceiver(br, f);
        call.resolve();
    }

    @PluginMethod public void syncNow(PluginCall call) {
        now(getContext());
        resolveStatus(call);
    }

    /** רטט קצר ועדין לאישור או לדחייה. לא דורש הרשאה, ומכבד את הגדרת הרטט של המכשיר. */
    @PluginMethod public void haptic(PluginCall call) {
        final boolean no = "no".equals(call.getString("kind", "ok"));
        getActivity().runOnUiThread(() -> {
            try {
                int k = android.os.Build.VERSION.SDK_INT >= 30
                    ? (no ? android.view.HapticFeedbackConstants.REJECT : android.view.HapticFeedbackConstants.CONFIRM)
                    : android.view.HapticFeedbackConstants.VIRTUAL_KEY;
                getBridge().getWebView().performHapticFeedback(k);
            } catch (Exception ignored) { }
        });
        call.resolve();
    }

    /* ===== תזכורות למשימות לפי שעה (Remind) ===== */
    private String remRow = "", meetId = "";
    private void takeRow(Intent i) {
        String r = i == null ? null : i.getStringExtra("remRow");
        if (r != null && !r.isEmpty()) { remRow = r; i.removeExtra("remRow"); }
        String m = i == null ? null : i.getStringExtra("meet");
        if (m != null && !m.isEmpty()) { meetId = m; i.removeExtra("meet"); }
    }
    @Override protected void handleOnNewIntent(Intent i) { super.handleOnNewIntent(i); takeRow(i); }

    private JSObject remState() {
        JSObject o = new JSObject();
        o.put("notif", androidx.core.app.NotificationManagerCompat.from(getContext()).areNotificationsEnabled());
        o.put("exact", Remind.exact(getContext()));
        return o;
    }
    /** כל התזכורות הפתוחות, מהמסך. hold = משימות עם שינוי שעוד לא נשלח לשרת */
    @PluginMethod public void remSet(PluginCall call) {
        try {
            org.json.JSONArray l = call.getArray("list"), h = call.getArray("hold");
            Remind.set(getContext(), l == null ? new org.json.JSONArray() : l, h == null ? new org.json.JSONArray() : h);
            call.resolve(remState());
        } catch (Exception e) { call.reject(e.getMessage()); }
    }
    /** הרשאות: בקשה של אנדרואיד, או (open) מסך ההגדרות המתאים */
    @PluginMethod public void remAsk(PluginCall call) {
        boolean open = Boolean.TRUE.equals(call.getBoolean("open", false)), notif = Boolean.TRUE.equals(remState().getBool("notif"));
        if (!notif && !open && android.os.Build.VERSION.SDK_INT >= 33) { requestPermissionForAlias("notif", call, "remDone"); return; }
        if (open) try {
            Intent i = !notif && android.os.Build.VERSION.SDK_INT >= 26
                ? new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getContext().getPackageName())
                : !Remind.exact(getContext()) ? new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getContext().getPackageName()))
                : new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
            getContext().startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
        call.resolve(remState());
    }
    @PermissionCallback private void remDone(PluginCall call) { Remind.ring(getContext()); call.resolve(remState()); }
    /** האם נפתחנו מלחיצה על תזכורת (row), והאם "בוצע" בהתראה שינה משהו בשרת (dirty) */
    @PluginMethod public void remOpened(PluginCall call) {
        android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
        JSObject o = new JSObject(); o.put("row", remRow); o.put("meet", meetId); o.put("dirty", p.getBoolean("remDirty", false));
        remRow = ""; meetId = ""; p.edit().putBoolean("remDirty", false).apply();
        call.resolve(o);
    }

    /* ===== צלצול: מצב הטלפון, והגדרות "צלצול והקראה" ===== */
    @PluginMethod public void ringer(PluginCall call) { JSObject o = new JSObject(); o.put("mode", Quiet.ringer(getContext())); o.put("meet", Meet.live != null); call.resolve(o); }
    @PluginMethod public void sound(PluginCall call) {
        JSObject o = call.getObject("set");
        RecSyncCore.prefs(getContext()).edit().putString("sound", o == null ? "{}" : o.toString()).apply(); call.resolve();
    }

    /* ===== פגישה (Meet.java) ===== */
    private void meetBack(PluginCall call, String mid) {
        try { JSObject o = JSObject.fromJSONObject(Meet.state(getContext())); if (mid != null) o.put("mid", mid); call.resolve(o); } catch (Exception e) { call.reject(e.getMessage()); }
    }
    @PluginMethod public void meetState(PluginCall call) { meetBack(call, null); }
    /** מתחיל להקליט מיד. בפעם הראשונה אנדרואיד מבקש אישור למיקרופון */
    @PluginMethod public void meetStart(PluginCall call) {
        if (!Meet.allowed(getContext())) { requestPermissionForAlias("mic", call, "meetMic"); return; }
        meetGo(call);
    }
    @PermissionCallback private void meetMic(PluginCall call) {
        if (Meet.allowed(getContext())) meetGo(call); else call.reject("NOMIC");
    }
    private void meetGo(PluginCall call) {
        try {
            Context c = getContext();
            if (Meet.live != null) { meetBack(call, Meet.live.mid); return; }
            if (android.os.Build.VERSION.SDK_INT >= 33 && !Boolean.TRUE.equals(remState().getBool("notif")) && !RecSyncCore.prefs(c).getBoolean("meetAsk", false)) {
                RecSyncCore.prefs(c).edit().putBoolean("meetAsk", true).apply(); requestPermissionForAlias("notif", call, "meetMic"); return;   // כדי שאפשר יהיה לסיים גם משורת ההתראות
            }
            String mid = call.getString("mid", ""); boolean again = mid != null && !mid.isEmpty();
            if (!again) mid = Meet.create(c, call.getData());
            Meet.command(c, again ? Meet.RESUME : Meet.START, mid);
            final String id = mid; new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> meetBack(call, id), 700);
        } catch (Exception e) { call.reject(e.getMessage()); }
    }
    @PluginMethod public void meetPause(PluginCall call) {
        if (Meet.live != null) Meet.command(getContext(), Meet.PAUSE, Meet.live.mid);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> meetBack(call, null), 400);
    }
    /** שיחות בזמן פגישה: v = quiet (הטלפון לא מצלצל) או in (נכנסות כרגיל). ask = לפתוח את מסך האישור של אנדרואיד אם חסר */
    @PluginMethod public void meetCalls(PluginCall call) {
        Context c = getContext(); String v = call.getString("v", "");
        if ("quiet".equals(v) || "in".equals(v)) RecSyncCore.prefs(c).edit().putString("meetCalls", v).apply();
        if (Boolean.TRUE.equals(call.getBoolean("ask", false)) && !Meet.mayQuiet(c))
            try { getActivity().startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); } catch (Exception e) { call.reject("BLOCKED"); return; }
        meetBack(call, null);
    }
    /** סיום: אפשר גם לפגישה מושהית או כזאת שנקטעה */
    @PluginMethod public void meetStop(PluginCall call) {
        String mid = call.getString("mid", "");
        try {
            if (Meet.live != null && Meet.live.mid.equals(mid)) Meet.command(getContext(), Meet.STOP, mid); else Meet.finish(getContext(), mid);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> meetBack(call, null), 700);
        } catch (Exception e) { call.reject(e.getMessage()); }
    }
    /** שם, משתתפים ופרויקט. אפשר למלא תוך כדי ההקלטה */
    @PluginMethod public void meetMeta(PluginCall call) {
        try {
            JSObject d = call.getData();
            Meet.edit(getContext(), call.getString("mid", ""), m -> { for (String k : new String[] { "title", "people", "proj" }) if (d.has(k)) m.put(k, d.get(k)); });
            meetBack(call, null);
        } catch (Exception e) { call.reject(e.getMessage()); }
    }
    @PluginMethod public void meetDelete(PluginCall call) {
        String mid = call.getString("mid", "");
        if (Meet.live != null && Meet.live.mid.equals(mid)) { call.reject("קודם מסיימים את ההקלטה"); return; }
        try { Meet.drop(getContext(), mid); meetBack(call, null); } catch (Exception e) { call.reject(e.getMessage()); }
    }
    @PluginMethod public void meetSend(PluginCall call) { now(getContext()); call.resolve(); }
}
