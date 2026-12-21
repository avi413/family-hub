package il.family.hub.sched

/** A child's classes over the days counted: how many and how long in all (minutes). */
data class ClassLoad(val count: Int, val minutes: Int)

/** Family numbers for the admin's dashboard, from the boards of the coming days. */
data class WeekStats(
    val classes: Map<String, ClassLoad>,
    /** Rides each person drives. */
    val drives: Map<String, Int>,
    /** Rides nobody has taken yet (in the future only). */
    val noDriver: Int,
    val clashes: Int
)

/**
 * Counts classes per child (school and kindergarten frames are not classes) and rides per driver. A ride with no
 * driver counts only when it is still ahead ([nowDay], [nowMin]), since a past one can no longer be fixed.
 */
fun weekStats(boards: List<DayBoard>, children: List<String>, nowDay: Long = Long.MIN_VALUE, nowMin: Int = 0): WeekStats {
    val classes = children.associateWith { c ->
        val s = boards.flatMap { it.slots[c].orEmpty() }.filter { !it.school }
        ClassLoad(s.size, s.sumOf { (it.end - it.start).coerceAtLeast(0) })
    }
    val drives = mutableMapOf<String, Int>()
    var none = 0
    for (b in boards) for (r in b.rides) {
        val d = r.driver.trim()
        when {
            d.isEmpty() -> if (b.day > nowDay || (b.day == nowDay && r.time >= nowMin)) none++
            d == ALONE || d == NONE -> {}
            else -> drives[d] = (drives[d] ?: 0) + 1
        }
    }
    return WeekStats(classes, drives, none, boards.sumOf { it.clashes.size })
}
