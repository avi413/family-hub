package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import java.time.LocalDate
import java.util.Locale

const val FIXED = 0
const val FLEX = 1
/** A weekly school lesson (timetable); never shows up as an activity needing a ride. */
const val SCHOOL = 2
/** A holiday: startMin..endMin hold the first and last day (epoch days); who = "" for all children or names
 *  separated by commas; note holds "frames" (kindergarten closed) and/or "activities" (classes don't meet). */
const val VACATION = 3
/** A day item with no hours (a test, a party, report cards): startMin = endMin = the epoch day, who as usual.
 *  Shown on that day only; never an occurrence, so no rides, reminders or clashes. Made from dated Google Tasks. */
const val DAY = 4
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
fun Activity.isVacation() = kind == VACATION

/** Is [person] off [what] ("school", "frames" or "activities") on [day] because of a holiday? Returns the holiday's name. */
fun offOn(day: Long, person: String, what: String, activities: List<Activity>): String? =
    activities.firstOrNull { v ->
        v.isVacation() && day >= v.startMin && day <= v.endMin &&
            (v.who.isBlank() || v.who.split(',').any { it.trim().equals(person.trim(), true) }) &&
            (what == "school" || v.note.contains(what))
    }?.name

/** Holidays on a day (names). */
fun holidaysOn(day: Long, activities: List<Activity>): List<String> =
    activities.filter { it.isVacation() && day >= it.startMin && day <= it.endMin }.map { it.name }

/** A day item as shown: "who: title", or the title alone when it already names them. */
data class DayNote(val who: String, val title: String, val key: String) {
    fun label(): String =
        if (isEveryoneName(who) || who.isBlank() || whoList(who).any { title.contains(it.trim(), ignoreCase = true) }) title else "$who: $title"
}

private fun isEveryoneName(w: String) = w.trim() == "כל המשפחה"

fun dayEventsOn(day: Long, activities: List<Activity>): List<DayNote> =
    activities.filter { it.kind == DAY && day >= it.startMin && day <= it.endMin }.map { DayNote(it.who, it.name, it.key) }

fun occurrences(activities: List<Activity>, sessions: List<Session>, from: Long, to: Long): List<Occ> =
    rawOccurrences(activities, sessions, from, to).filter { o ->
        val what = if (o.activity.key.startsWith("frame-")) "frames" else "activities"
        // With several people, the activity is off only when all of them are on holiday.
        val people = whoList(o.activity.who)
        if (people.size <= 1) offOn(o.date, o.activity.who, what, activities) == null
        else people.any { offOn(o.date, it, what, activities) == null }
    }

private fun rawOccurrences(activities: List<Activity>, sessions: List<Session>, from: Long, to: Long): List<Occ> {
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
