package __PKG__;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;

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
    @Permission(alias = "notif", strings = { "android.permission.POST_NOTIFICATIONS" })
})
public class RecSyncPlugin extends Plugin {

    @Override public void load() {
        // בכל פתיחה של האפליקציה: אם ההעלאה פעילה – בדיקה מיידית
        android.content.SharedPreferences p = RecSyncCore.prefs(getContext());
        if (p.getBoolean("enabled", false) || p.getBoolean("notify", false)) { schedule(getContext()); now(getContext()); }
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

    @PluginMethod public void askCallLog(PluginCall call) {
        if (getPermissionState("calllog") == PermissionState.GRANTED) { resolveStatus(call); return; }
        requestPermissionForAlias("calllog", call, "callLogDone");
    }

    @PermissionCallback private void callLogDone(PluginCall call) { resolveStatus(call); }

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

    @PluginMethod public void syncNow(PluginCall call) {
        now(getContext());
        resolveStatus(call);
    }
}
