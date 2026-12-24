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
    @Permission(alias = "calllog", strings = { Manifest.permission.READ_CALL_LOG }),
    @Permission(alias = "contacts", strings = { Manifest.permission.READ_CONTACTS }),
    @Permission(alias = "notif", strings = { "android.permission.POST_NOTIFICATIONS" })
})
public class RecSyncPlugin extends Plugin {

    @Override public void load() {
        // בכל פתיחה של האפליקציה: אם ההעלאה פעילה – בדיקה מיידית
        try {
            android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
            if (p.getBoolean("enabled", false) || p.getBoolean("notify", false) || p.getBoolean("wa", false)) { schedule(getContext()); now(getContext()); }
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
        else if (!p.getBoolean("notify", false)) { WorkManager.getInstance(getContext()).cancelUniqueWork("recsync"); }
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
        } else if (!p.getBoolean("enabled", false)) WorkManager.getInstance(getContext()).cancelUniqueWork("recsync");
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
}
