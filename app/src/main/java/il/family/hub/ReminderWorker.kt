package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import il.family.hub.data.AppDb
import il.family.hub.sched.hm
import il.family.hub.sched.needsPickup
import il.family.hub.sched.occurrences

/** Runs every few hours: nags about coupons that are about to expire and deliveries nobody collected. */
class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val db = AppDb.get(applicationContext)
        val now = System.currentTimeMillis()

        val latest = Updater.latestBuild()
        val up = applicationContext.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE)
        if (latest != null) up.edit().putInt("latest_build", latest).apply()
        if (latest != null && latest > Updater.current && up.getInt("upd_notified", 0) < latest) {
            up.edit().putInt("upd_notified", latest).apply()
            Notifier.show(applicationContext, 99_000, "🎁 יש גרסה חדשה של אפליקציית המשפחה", "פתחו את האפליקציה ולחצו עדכון עכשיו.")
        }

        for (c in Sync.visibleCoupons(applicationContext, db.coupons().active())) {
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

        // Today's and tomorrow's activities that nobody is assigned to pick up: nag once per occurrence.
        val prefs = applicationContext.getSharedPreferences("hub", Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toEpochDay()
        val occs = occurrences(db.activities().everything(), db.sessions().everything(), today, today + 1)
        val me = Alerts.me(applicationContext)
        val wantsPickupAlerts = Alerts.pickupOn(applicationContext) && (me == null || me.role == "parent")
        for (o in occs) {
            if (!wantsPickupAlerts || !o.needsPickup()) continue
            val k = "np_${o.key}"
            if (prefs.getBoolean(k, false)) continue
            val whenText = if (o.date == today) "היום" else "מחר"
            Notifier.show(
                applicationContext, 30_000 + (o.key.hashCode() and 0xFFFF),
                "אין מי שאוסף את ${o.activity.who}",
                "${o.activity.name} $whenText, מסתיים ב-${hm(o.endMin)}"
            )
            prefs.edit().putBoolean(k, true).apply()
        }

        updateWidgets(applicationContext)
        return Result.success()
    }
}
