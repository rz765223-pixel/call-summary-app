package __PKG__;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import java.util.concurrent.TimeUnit;

/** כששיחה מסתיימת: מעלים את ההקלטה תוך כ-דקה וחצי, במקום לחכות לבדיקה של כל רבע שעה.
    ניסיון נוסף אחרי 4 דקות, למקרה שתוכנת ההקלטה סוגרת את הקובץ לאט. */
public class CallEndReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try {
            if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(i.getAction())) return;
            String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
            if (!TelephonyManager.EXTRA_STATE_IDLE.equals(st)) return;
            if (!RecSyncCore.prefs(c).getBoolean("enabled", false)) return;
            WorkManager wm = WorkManager.getInstance(c);
            wm.enqueueUniqueWork("recsync-call1", ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(RecSyncWorker.class).setInitialDelay(80, TimeUnit.SECONDS).setConstraints(RecSyncPlugin.net()).build());
            wm.enqueueUniqueWork("recsync-call2", ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(RecSyncWorker.class).setInitialDelay(4, TimeUnit.MINUTES).setConstraints(RecSyncPlugin.net()).build());
        } catch (Exception ignored) { }
    }
}
