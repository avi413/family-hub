package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session

/** Something a person is busy with on a day: the school day as one block, or an activity. */
data class Slot(
    val who: String,
    val title: String,
    val place: String,
    val start: Int,
    val end: Int,
    val school: Boolean,
    val occ: Occ? = null
)

/** One leg of transport: bringing someone to an activity or collecting them from it. */
data class Ride(
    val occ: Occ,
    val pickup: Boolean,
    val time: Int,
    val who: String,
    val title: String,
    val place: String,
    /** "" = nobody yet, [ALONE], or a person's name */
    val driver: String,
    /** On foot with the escort named in [driver]: no car, no drive time */
    val walk: Boolean = false
) {
    val key: String get() = occ.key + if (pickup) "#p" else "#d"
    val open: Boolean get() = driver.isBlank()
}

/** Everything the family needs to know about one day. */
data class DayBoard(
    val day: Long,
    val people: List<String>,
    val slots: Map<String, List<Slot>>,
    val rides: List<Ride>,
    /** Warnings such as a driver needed in two places at once (Hebrew, ready to show). */
    val clashes: List<String>,
    /** Holidays on this day. */
    val holidays: List<String> = emptyList(),
    /** Day items without hours (tests, parties) on this day. */
    val events: List<DayNote> = emptyList()
)

const val EVERYONE = "כל המשפחה"

/** The people of an activity's "who": the whole family, one name, or several names separated by commas. */
fun whoList(who: String): List<String> = who.split(',').map { it.trim() }.filter { it.isNotBlank() }

fun Activity.isEveryone() = who.trim() == EVERYONE

/** True when [person] takes part in this activity (named in it, or the whole family). */
fun Activity.includes(person: String) = person.isNotBlank() && (isEveryone() || whoList(who).any { it.equals(person.trim(), true) })

private val remoteWords = listOf("זום", "zoom", "אונליין", "online", "וירטואל", "מקוון", "טימס", "teams", "meet", "מהבית")

/** A lesson or activity done from home or online (Zoom, for example): nobody needs to drive. */
fun Activity.remote(): Boolean {
    val t = "$name $place".lowercase()
    return remoteWords.any { t.contains(it) } || place.trim() in setOf("בית", "בבית", "הבית")
}

/** A leg with a named person (not "not decided", "alone" or "no ride"): somebody was asked to drive or escort. */
fun wantsRide(v: String) = v.isNotBlank() && v != NONE && v != ALONE

private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

/**
 * Builds the day of the family. [members] are (name, role) pairs with role "parent" or "child";
 * children come first. Rides are only for children (a parent drives themselves).
 */
fun buildDay(
    day: Long, activities: List<Activity>, sessions: List<Session>, members: List<Pair<String, String>>,
    /** How each child gets to school (rides to and from the school day); none by default. */
    school: Map<String, SchoolWay> = emptyMap()
): DayBoard {
    val wd = weekdayOf(day)
    val parents = members.filter { it.second == "parent" }.map { it.first }
    val ordered = members.sortedBy { if (it.second == "child") 0 else 1 }.map { it.first }
    val occs = occurrences(activities, sessions, day, day).filter { !it.cancelled }
    val extra = (occs.flatMap { whoList(it.activity.who) } + activities.filter { it.kind == SCHOOL && it.weekday == wd }.map { it.who })
        .map { it.trim() }.filter { it.isNotBlank() && it != EVERYONE && ordered.none { m -> same(m, it) } }.distinct()
    val people = ordered + extra

    val slots = people.associateWith { p ->
        val out = mutableListOf<Slot>()
        val lessons = if (offOn(day, p, "school", activities) != null) emptyList()
        else activities.filter { it.kind == SCHOOL && it.weekday == wd && same(it.who, p) && it.startMin >= 0 && it.endMin > it.startMin }
        val way = school.entries.firstOrNull { same(it.key, p) }?.value
        if (lessons.isNotEmpty()) out += Slot(p, "בית ספר", way?.place.orEmpty(), lessons.minOf { it.startMin }, lessons.maxOf { it.endMin }, school = true)
        for (o in occs) {
            if (o.activity.includes(p)) out += Slot(p, o.activity.name, o.activity.place, o.startMin, o.endMin, school = o.activity.key.startsWith("frame-"), occ = o)
        }
        out.sortedBy { it.start }
    }

    val rides = mutableListOf<Ride>()
    for (o in occs) {
        if (o.activity.isEveryone() || o.activity.remote()) continue
        // Children who go together share one ride ("דנה, מיה"); parents need none, unless a parent asked for one
        // by naming who drives (a parent-only activity has no ride by default).
        val names = whoList(o.activity.who)
        val kids = names.filter { k -> parents.none { same(it, k) } }
        val parentsOnly = kids.isEmpty()
        if (parentsOnly && !wantsRide(o.dropoff) && !wantsRide(o.pickup)) continue
        val w = (if (parentsOnly) names else kids).joinToString(", ")
        val walk = o.activity.walk
        if (o.dropoff != NONE && (!parentsOnly || wantsRide(o.dropoff))) rides += Ride(o, false, o.startMin, w, o.activity.name, o.activity.place, o.dropoff, walk)
        if (o.pickup != NONE && (!parentsOnly || wantsRide(o.pickup))) rides += Ride(o, true, o.endMin, w, o.activity.name, o.activity.place, o.pickup, walk)
    }
    // School: rides to the first lesson and from the last one, as set for the child (a day can be changed alone).
    for (p in people) {
        if (parents.any { same(it, p) }) continue
        val day0 = slots[p]?.firstOrNull { it.school && it.occ == null } ?: continue
        val way = school.entries.firstOrNull { same(it.key, p) }?.value ?: continue
        if (way.drop == NONE && way.pickup == NONE) continue
        val act = Activity(key = schoolKey(p), name = "בית הספר", who = p, kind = SCHOOL, place = way.place, defDrop = way.drop, defPickup = way.pickup)
        val k = sessionKey(act.key, day)
        val ses = sessions.firstOrNull { it.key == k }
        val o = Occ(k, act, ses, day, day0.start, day0.end, ses?.dropoff ?: way.drop, ses?.pickup ?: way.pickup, false, "")
        if (o.dropoff != NONE) rides += Ride(o, false, day0.start, p, "בית הספר", way.place, o.dropoff)
        if (o.pickup != NONE) rides += Ride(o, true, day0.end, p, "בית הספר", way.place, o.pickup)
    }
    rides.sortBy { it.time }

    val clashes = mutableListOf<String>()
    val driven = rides.filter { it.driver.isNotBlank() && it.driver != ALONE }
    for ((driver, list) in driven.groupBy { it.driver.trim() }) {
        for (i in list.indices) for (j in i + 1 until list.size) {
            val a = list[i]; val b = list[j]
            if (a.occ.key != b.occ.key && kotlin.math.abs(a.time - b.time) < 20 && !same(a.place, b.place)) {
                clashes += "$driver צריך להיות בשני מקומות ב-${hm(minOf(a.time, b.time))}"
            }
        }
        // The driver has an activity of their own at that time.
        val own = slots.entries.firstOrNull { same(it.key, driver) }?.value.orEmpty().filter { !it.school }
        for (r in list) own.firstOrNull { r.time in it.start..it.end && it.occ?.key != r.occ.key }?.let {
            clashes += "$driver ב${it.title} בזמן ש${if (r.pickup) "צריך לאסוף" else "צריך להביא"} את ${r.who} (${hm(r.time)})"
        }
    }
    return DayBoard(day, people, slots, rides, clashes.distinct(), holidaysOn(day, activities), dayEventsOn(day, activities))
}

/** What a person is doing now and what comes next on that day. */
fun nowAndNext(slots: List<Slot>, nowMin: Int): Pair<Slot?, Slot?> {
    val now = slots.firstOrNull { nowMin >= it.start && nowMin < it.end }
    val next = slots.firstOrNull { it.start > nowMin && it !== now }
    return now to next
}

/** Short Hebrew status of a person at [nowMin], for cards and the widget. */
fun statusText(slots: List<Slot>, nowMin: Int, today: Boolean): Pair<String, String> {
    if (!today) {
        if (slots.isEmpty()) return "אין לוז" to ""
        return slots.joinToString(" · ") { (if (it.school) "בית ספר" else it.title) + " " + hm(it.start) } to ""
    }
    val (now, next) = nowAndNext(slots, nowMin)
    val first = when {
        now != null -> "${now.title} עד ${hm(now.end)}"
        slots.isEmpty() -> "אין לוז היום"
        next == null -> "סיים להיום"
        else -> "פנוי עכשיו"
    }
    val second = next?.let { "אחר כך: ${it.title} ב-${hm(it.start)}" } ?: ""
    return first to second
}
