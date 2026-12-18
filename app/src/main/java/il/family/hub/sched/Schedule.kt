package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import java.time.LocalDate
import java.util.Locale

const val FIXED = 0
const val FLEX = 1
/** A weekly school lesson (timetable); never shows up as an activity needing a ride. */
const val SCHOOL = 2
const val ALONE = "alone"
/** No ride involved (private lesson at home, for example): the activity is only a reminder. */
const val NONE = "none"

/** One concrete happening of an activity on a given day. */
data class Occ(
    val key: String,
    val activity: Activity,
    val session: Session?,
    val date: Long,
    val startMin: Int,
    val endMin: Int,
    val dropoff: String,
    val pickup: String,
    val cancelled: Boolean,
    val note: String
)

/** Sunday = 0 ... Saturday = 6 */
fun weekdayOf(epochDay: Long): Int = LocalDate.ofEpochDay(epochDay).dayOfWeek.value % 7

fun sessionKey(activityKey: String, date: Long) = "${activityKey}_$date"

fun hm(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

val DAY_NAMES = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")

fun dayLabel(epochDay: Long): String {
    val d = LocalDate.ofEpochDay(epochDay)
    return "יום ${DAY_NAMES[weekdayOf(epochDay)]} ${d.dayOfMonth}/${d.monthValue}"
}

/**
 * Fixed activities repeat every week on their weekday unless a session with the deterministic key
 * (activity + date) overrides that day. Flexible activities exist only through their sessions.
 */
fun occurrences(activities: List<Activity>, sessions: List<Session>, from: Long, to: Long): List<Occ> {
    val byKey = sessions.associateBy { it.key }
    val actByKey = activities.associateBy { it.key }
    val out = mutableListOf<Occ>()
    for (a in activities) {
        if (a.kind != FIXED) continue
        for (d in from..to) {
            if (weekdayOf(d) != a.weekday) continue
            val k = sessionKey(a.key, d)
            val s = byKey[k]
            out += if (s != null) {
                Occ(k, a, s, d, s.startMin, s.endMin, s.dropoff, s.pickup, s.cancelled, s.note)
            } else {
                Occ(k, a, null, d, a.startMin, a.endMin, a.defDrop, a.defPickup, false, "")
            }
        }
    }
    for (s in sessions) {
        val a = actByKey[s.activityKey] ?: continue
        if (a.kind == FLEX && s.date in from..to) {
            out += Occ(s.key, a, s, s.date, s.startMin, s.endMin, s.dropoff, s.pickup, s.cancelled, s.note)
        }
    }
    return out.sortedWith(compareBy({ it.date }, { it.startMin }))
}

/** True when nobody has been assigned to pick up (and it was not marked as "no pickup"). */
fun Occ.needsPickup(): Boolean = !cancelled && pickup.isBlank()
