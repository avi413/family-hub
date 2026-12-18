package il.family.hub

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.NONE
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.hm
import il.family.hub.sched.occurrences
import il.family.hub.sched.weekdayOf
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Runs about every 15 minutes: reminders shortly before activities (the offsets chosen in settings, each one a
 * notification) and the evening note about tomorrow's school equipment. Only what concerns the person using this phone.
 */
class ActivityReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val db = AppDb.get(c)
        val me = Alerts.me(c)
        val prefs = c.getSharedPreferences("hub", Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone).toEpochDay()
        val acts = db.activities().everything()
        val sess = db.sessions().everything()

        val offsets = Alerts.offsets(c)
        if (Alerts.activityOn(c) && offsets.isNotEmpty()) {
            for (o in occurrences(acts, sess, today, today + 1)) {
                if (o.cancelled || !involves(o, me?.name, me?.role)) continue
                val startMs = LocalDate.ofEpochDay(o.date).atStartOfDay(zone).toInstant().toEpochMilli() + o.startMin * 60_000L
                if (now > startMs + 5 * 60_000L) continue
                val due = offsets.filter { now >= startMs - it * 60_000L && !prefs.getBoolean("rm_${o.key}_$it", false) }
                if (due.isEmpty()) continue
                val ed = prefs.edit()
                due.forEach { ed.putBoolean("rm_${o.key}_$it", true) }
                ed.apply()

                val mins = ((startMs - now) / 60_000L).toInt()
                val whenText = when {
                    mins <= 1 -> "מתחיל עכשיו"
                    mins < 60 -> "בעוד $mins דקות"
                    mins % 60 == 0 -> if (mins == 60) "בעוד שעה" else "בעוד ${mins / 60} שעות"
                    else -> "בעוד ${mins / 60} ש' ו-${mins % 60} ד'"
                }
                val parts = buildList {
                    when (o.dropoff) {
                        "", NONE -> {}
                        ALONE -> add("מגיע/ה לבד")
                        else -> add("מביא: ${o.dropoff}")
                    }
                    when (o.pickup) {
                        "" -> add("⚠ אין מי שאוסף")
                        NONE -> {}
                        ALONE -> add("חוזר/ת לבד")
                        else -> add("אוסף: ${o.pickup} ב-${hm(o.endMin)}")
                    }
                    if (o.activity.place.isNotBlank()) add(o.activity.place)
                }
                Notifier.show(
                    c, 40_000 + (o.key.hashCode() and 0xFFFF),
                    "${o.activity.name} · ${o.activity.who} $whenText",
                    parts.joinToString(" · ").ifBlank { "${hm(o.startMin)}–${hm(o.endMin)}" }
                )
            }
        }

        if (Alerts.equipOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val k = "eq_$today"
            if (nowMin >= Alerts.equipMin(c) && !prefs.getBoolean(k, false)) {
                prefs.edit().putBoolean(k, true).apply()
                val tomorrow = weekdayOf(today + 1)
                val lines = acts
                    .filter { it.kind == SCHOOL && it.weekday == tomorrow && it.note.isNotBlank() }
                    .filter { me == null || me.role == "parent" || it.who.trim().equals(me.name.trim(), true) }
                    .groupBy { it.who }
                    .map { (who, l) -> "$who: " + l.sortedBy { it.startMin }.joinToString(", ") { "${it.name} - ${it.note}" } }
                if (lines.isNotEmpty()) Notifier.show(c, 50_000, "ציוד לבית הספר מחר", lines.joinToString("\n"))
            }
        }
        return Result.success()
    }
}
