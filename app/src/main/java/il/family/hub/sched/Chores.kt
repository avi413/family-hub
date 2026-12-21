package il.family.hub.sched

import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import java.time.LocalDate
import java.time.YearMonth

/** One chore on one day. Fixed chores repeat on the weekdays in [Chore.days]; variable chores exist only as items. */
data class ChoreOcc(
    val key: String,
    val chore: Chore,
    val item: ChoreItem?,
    val date: Long,
    val assignee: String,
    val done: Boolean
)

/**
 * Whose turn it is. A repeating task may name several people ("a,b,c" = a rota): they take turns, one per time the
 * task comes up (a task on Sunday and Wednesday: a, b, c, a, ...), counted from a fixed start so every phone agrees.
 */
fun turnOf(assignee: String, days: Int, date: Long): String {
    val names = assignee.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (names.size <= 1) return assignee.trim()
    val perWeek = Integer.bitCount(days and 0x7F).coerceAtLeast(1)
    val wd = weekdayOf(date)
    val week = Math.floorDiv(date - wd, 7L)
    val idx = week * perWeek + Integer.bitCount(days and ((1 shl wd) - 1))
    return names[Math.floorMod(idx, names.size.toLong()).toInt()]
}

fun choreOccurrences(chores: List<Chore>, items: List<ChoreItem>, from: Long, to: Long): List<ChoreOcc> {
    val byKey = items.associateBy { it.key }
    val out = mutableListOf<ChoreOcc>()
    for (c in chores) {
        if (c.days == 0) continue
        for (d in from..to) {
            if ((c.days and (1 shl weekdayOf(d))) == 0) continue
            val k = sessionKey(c.key, d)
            val ci = byKey[k]
            out += ChoreOcc(k, c, ci, d, ci?.assignee ?: turnOf(c.assignee, c.days, d), ci?.done ?: false)
        }
    }
    val byChore = chores.associateBy { it.key }
    for (ci in items) {
        val c = byChore[ci.choreKey] ?: continue
        if (c.days == 0 && ci.date in from..to) out += ChoreOcc(ci.key, c, ci, ci.date, ci.assignee, ci.done)
    }
    return out.sortedWith(compareBy({ it.date }, { it.chore.timeMin }))
}

/** Epoch day of the next birthday on or after [today]. Feb 29 falls on Feb 28 in other years. */
fun nextBirthday(month: Int, day: Int, today: Long): Long {
    val t = LocalDate.ofEpochDay(today)
    fun inYear(y: Int): LocalDate {
        val m = YearMonth.of(y, month)
        return m.atDay(minOf(day, m.lengthOfMonth()))
    }
    var d = inYear(t.year)
    if (d.isBefore(t)) d = inYear(t.year + 1)
    return d.toEpochDay()
}

/** Age reached on the birthday at [next], or null when the birth year is unknown. */
fun turning(year: Int, next: Long): Int? = if (year > 0) LocalDate.ofEpochDay(next).year - year else null
