package il.family.hub.sched

/** One line of the family's "departures board": an activity (with who brings the child) or a pickup. */
data class DepRow(
    val time: Int,
    val end: Int,
    val who: String,
    val what: String,
    val sub: String,
    val where: String,
    val ride: String,
    val warn: Boolean,
    val pickup: Boolean,
    /** The ride on this line ([Ride.key]), if any. */
    val rideKey: String = ""
) {
    /** The minute after which the line is over. */
    val doneAt: Int get() = if (pickup) time + 10 else end
}

/** The whole family's day as one list in time order: activities, who brings each child, and the pickups. */
fun departures(board: DayBoard): List<DepRow> {
    val out = mutableListOf<DepRow>()
    val shared = mutableSetOf<String>()
    for (p in board.people) for (s in board.slots[p].orEmpty()) {
        val o = s.occ
        // An activity of the whole family is one line, not one per person.
        if (o != null && o.activity.isEveryone()) {
            if (!shared.add(o.key)) continue
            out += DepRow(s.start, s.end, EVERYONE, s.title, "עד ${hm(s.end)}", s.place, "", false, false)
            continue
        }
        // Several people in one activity: one line with all their names.
        val names = o?.let { whoList(it.activity.who) }.orEmpty()
        if (o != null && names.size > 1 && !shared.add(o.key)) continue
        val who = if (names.size > 1) names.joinToString(", ") else p
        val drop = o?.let { occ -> board.rides.firstOrNull { !it.pickup && it.occ.key == occ.key } }
            ?: if (o == null && s.school) board.rides.firstOrNull { !it.pickup && it.occ.activity.key == schoolKey(p) } else null
        val (ride, warn) = when {
            o != null && o.activity.remote() -> "בלי הסעות" to false
            drop == null -> "" to false
            drop.driver.isBlank() -> "אין מי שמביא" to true
            drop.driver == ALONE -> "הולך/ת לבד" to false
            else -> "מביא/ה: ${drop.driver}" + (if (drop.time != s.start) " · ${hm(drop.time)}" else "") to false
        }
        out += DepRow(s.start, s.end, who, s.title, "עד ${hm(s.end)}", s.place, ride, warn, false, drop?.key.orEmpty())
    }
    for (r in board.rides.filter { it.pickup }) {
        val (ride, warn) = when {
            r.driver.isBlank() -> "אין מי שלוקח" to true
            r.driver == ALONE -> "חוזר/ת לבד" to false
            else -> "אוסף/ת: ${r.driver}" to false
        }
        out += DepRow(r.time, r.time, r.who, "איסוף מ" + r.title, "", r.place, ride, warn, true, r.key)
    }
    return out.sortedWith(compareBy<DepRow>({ it.time }, { it.pickup }, { it.who }))
}
