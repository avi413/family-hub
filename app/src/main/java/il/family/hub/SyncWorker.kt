package il.family.hub

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Every ~15 minutes pulls what the rest of the family added and notifies about new items. */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Sync.pullOnce(applicationContext, notifyNew = true)
        FamilyChat.checkNew(applicationContext)
        FamilyChat.refreshTasks(applicationContext)
        return Result.success()
    }
}
