package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import il.family.hub.data.AppDb

/** Runs every few hours: nags about coupons that are about to expire and deliveries nobody collected. */
class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val db = AppDb.get(applicationContext)
        val now = System.currentTimeMillis()

        for (c in db.coupons().active()) {
            val exp = c.expiry ?: continue
            if (exp < now) continue
            if (exp - now <= 7 * DAY_MS && now - c.lastNotified > DAY_MS) {
                val left = ((exp - now) / DAY_MS).toInt()
                val bal = c.remaining?.let { " יתרה ${fmtMoney(it)}." } ?: ""
                Notifier.show(
                    applicationContext, 10_000 + c.id.toInt(),
                    "הקופון של ${c.store} עומד לפוג",
                    "נשארו $left ימים (עד ${fmtDate(exp)}).$bal"
                )
                db.coupons().update(c.copy(lastNotified = now))
            }
        }

        for (d in db.deliveries().waiting()) {
            val dl = d.deadline
            val urgent = dl != null && dl - now <= 2 * DAY_MS
            val stale = now - d.createdAt > 2 * DAY_MS
            if ((urgent || stale) && now - d.lastNotified > DAY_MS) {
                val where = d.pickupPoint?.let { " ב$it" } ?: ""
                val until = dl?.let { " לאסוף עד ${fmtDate(it)}." } ?: ""
                Notifier.show(
                    applicationContext, 20_000 + d.id.toInt(),
                    "חבילה מחכה לאיסוף: ${d.carrier}",
                    "עדיין לא נאסף$where.$until"
                )
                db.deliveries().update(d.copy(lastNotified = now))
            }
        }

        FamilyWidget().updateAll(applicationContext)
        return Result.success()
    }
}
