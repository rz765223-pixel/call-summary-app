package __PKG__;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public class RecSyncWorker extends Worker {
    public RecSyncWorker(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }
    @NonNull @Override public Result doWork() {
        try { RecSyncCore.runAll(getApplicationContext()); } catch (Exception ignored) { }
        return Result.success();
    }
}
