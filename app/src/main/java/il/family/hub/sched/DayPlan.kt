package il.family.hub.sched

import il.family.hub.data.Activity

enum class StepKind { EVENT, DROP, PICKUP, TASK }

/** A task of mine with an hour, for the plan of one day. */
data class PlanTask(val id: String, val text: String, val place: String, val dueMin: Int, val notes: String = "")

/** One thing in a person's day: what, when, where, whether they must go there (and from where), and what to take. */
data class PlanStep(
    val key: String,
    val kind: StepKind,
    val start: Int,
    val end: Int,
    val title: String,
    val place: String,
    /** This person has to get there by car. */
    val goes: Boolean,
    /** When to be there (minutes after midnight). */
    val arrive: Int,
    /** The saved place they come from, "" = home. */
    val from: String = "",
    /** What to take. */
    val bring: String = "",
    /** Who brings or collects them, when it is not this person. */
    val escort: String = "",
    val ride: Ride? = null,
    val occ: Occ? = null,
    val taskId: String = ""
) {
    fun past(nowMin: Int) = when (kind) {
        StepKind.EVENT -> nowMin >= end
        StepKind.TASK -> nowMin > start
        else -> nowMin > start + 10
    }
    fun now(nowMin: Int) = kind == StepKind.EVENT && nowMin in start until end
}

/** With less time than this between two places, one drives straight from the first and not through home. */
const val STRAIGHT_GAP = 60

private fun sameText(a: String, b: String) = a.trim().equals(b.trim(), true)
private fun atHome(place: String) = place.trim() in setOf("בית", "בבית", "הבית")

/** School equipment for a day, by child. */
fun schoolGear(day: Long, activities: List<Activity>): Map<String, String> =
    activities.filter { it.kind == SCHOOL && it.weekday == weekdayOf(day) && it.note.isNotBlank() && offOn(day, it.who, "school", activities) == null }
        .sortedBy { it.startMin }.groupBy { it.who.trim() }
        .mapValues { (_, l) -> l.map { it.note.trim() }.distinct().joinToString(", ") }

private fun bringOf(o: Occ): String = listOf(o.activity.note, o.note).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")

private fun escortText(drop: Ride?, pick: Ride?, me: String): String = listOfNotNull(
    drop?.let {
        when {
            it.open -> "עוד לא נקבע מי מביא"
            it.driver == ALONE -> "הולכים לבד"
            sameText(it.driver, me) -> null
            else -> "${it.driver} מביא/ה"
        }
    },
    pick?.let {
        when {
            it.open -> "עוד לא נקבע מי אוסף"
            it.driver == ALONE -> "חוזרים לבד"
            sameText(it.driver, me) -> null
            else -> "${it.driver} אוסף/ת ב-${hm(it.time)}"
        }
    }
).joinToString(" · ")

/**
 * One person's day as a list in time order: their own activities, the children they bring or collect, and their tasks
 * with an hour. [known] tells which places have an address: only those can be a starting point.
 */
fun dayPlan(
    board: DayBoard, me: String, parent: Boolean, tasks: List<PlanTask> = emptyList(),
    gear: Map<String, String> = emptyMap(), known: (String) -> Boolean = { true }
): List<PlanStep> {
    fun gearOf(who: String) = gear.entries.firstOrNull { sameText(it.key, who) }?.value.orEmpty()
    val out = mutableListOf<PlanStep>()
    val mine = board.slots.entries.firstOrNull { sameText(it.key, me) }?.value.orEmpty()
    val own = mine.mapNotNull { it.occ?.key }.toSet()
    for (s in mine) {
        val o = s.occ
        val legs = board.rides.filter { r -> if (o != null) r.occ.key == o.key else r.occ.activity.key == schoolKey(me) }
        val drop = legs.firstOrNull { !it.pickup }
        val other = drop != null && wantsRide(drop.driver) && !sameText(drop.driver, me)
        val away = s.place.isNotBlank() && !atHome(s.place) && o?.activity?.remote() != true
        out += PlanStep(
            key = o?.key ?: ("school-day-" + s.start), kind = StepKind.EVENT, start = s.start, end = s.end, title = s.title, place = s.place,
            goes = parent && away && !other && o?.activity?.walk != true, arrive = s.start - DROP_EARLY,
            bring = o?.let { bringOf(it) } ?: gearOf(me), escort = escortText(drop, legs.firstOrNull { it.pickup }, me), occ = o
        )
    }
    // The children I bring or collect. When I take part myself, my own line already says it.
    for (r in board.rides) {
        if (!sameText(r.driver, me) || r.occ.key in own) continue
        val verb = if (r.walk) "ללוות" else "להסיע"
        out += PlanStep(
            key = r.key, kind = if (r.pickup) StepKind.PICKUP else StepKind.DROP, start = r.time, end = r.time,
            title = if (r.pickup) "לאסוף את ${r.who} מ${r.title}" else "$verb את ${r.who} ל${r.title}",
            place = r.place, goes = needsDrive(r), arrive = arriveTarget(r),
            bring = if (r.pickup) "" else if (r.occ.activity.key.startsWith("school-")) gearOf(r.who) else bringOf(r.occ),
            escort = if (r.walk) "ברגל" else "", ride = r, occ = r.occ
        )
    }
    for (t in tasks) out += PlanStep(
        key = "task-" + t.id, kind = StepKind.TASK, start = t.dueMin, end = t.dueMin, title = t.text, place = t.place,
        goes = parent && t.place.isNotBlank() && !atHome(t.place), arrive = t.dueMin, bring = t.notes.trim(), taskId = t.id
    )
    out.sortWith(compareBy({ it.start }, { it.arrive }))

    // Where each drive starts: straight from the place before when there is no time to pass at home.
    var at = ""
    var free = Int.MIN_VALUE / 2
    return out.map { s ->
        val near = at.isNotEmpty() && s.arrive - free < STRAIGHT_GAP
        val step = when {
            !s.goes || !near -> s
            sameText(at, s.place) -> s.copy(goes = false) // already there
            else -> s.copy(from = at)
        }
        val here = if (s.place.isNotBlank() && !atHome(s.place) && known(s.place) && s.occ?.activity?.remote() != true && (s.goes || s.ride != null)) s.place else ""
        // A task with an hour but no place (a phone call) does not move anyone.
        if (!(s.kind == StepKind.TASK && s.place.isBlank())) { at = here; free = s.end }
        step
    }
}
