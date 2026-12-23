package il.family.hub.sched

import il.family.hub.data.ChoreItem

/** What a task is about: gives it an icon and a colour, and lets the list be filtered. [words] are used to guess it. */
enum class TaskCat(val id: String, val label: String, val color: Long, val words: Set<String>, val phrases: List<String> = emptyList()) {
    HEALTH("health", "בריאות", 0xFFEF5350, setOf("רופא", "רופאה", "תרופה", "תרופות", "מרפאה", "חיסון", "שיניים", "אורתודונט"), listOf("בית מרקחת", "קופת חולים")),
    SCHOOL("school", "לימודים", 0xFF3B82F6, setOf("שיעור", "שיעורים", "מבחן", "למבחן", "ציונים", "מורה", "תיק", "טיול", "חוברת", "כיתה", "גן", "ילקוט", "עבודה"), listOf("בית ספר", "בית הספר", "שיעורי בית")),
    SHOP("shop", "קניות", 0xFFF59E0B, setOf("לקנות", "קניות", "סופר", "חלב", "לחם", "ביצים", "להזמין", "מכולת")),
    HOME("home", "בית", 0xFF14B8A6, setOf("כלים", "כביסה", "זבל", "לנקות", "כלב", "לסדר", "לתקן", "לשטוף", "מדיח", "חדר", "ארונות")),
    ERRAND("errand", "סידורים", 0xFF8B5CF6, setOf("טופס", "טפסים", "לשלם", "תשלום", "דרכון", "ביטוח", "בנק", "עירייה", "לחדש", "חשבון", "דואר", "להתקשר")),
    OTHER("other", "כללי", 0xFF7C8798, emptySet());

    companion object {
        fun of(id: String): TaskCat? = entries.firstOrNull { it.id == id }
    }
}

private const val PREFIX_LETTERS = "ובלמהשכ"

/** The word itself and the word without one or two Hebrew prefix letters ("ולסופר" → "לסופר", "סופר"). */
private fun forms(w: String): List<String> = buildList {
    add(w)
    if (w.length > 3 && w[0] in PREFIX_LETTERS) {
        add(w.drop(1))
        if (w.length > 4 && w[1] in PREFIX_LETTERS) add(w.drop(2))
    }
}

/** The category a person picked, else a guess from the words (older tasks have none). Never blocks anything: only a look. */
fun taskCat(picked: String, text: String): TaskCat {
    TaskCat.of(picked)?.let { return it }
    val cats = TaskCat.entries
    cats.firstOrNull { c -> c.phrases.any { text.contains(it) } }?.let { return it }
    val words = text.split(Regex("[^\\p{L}\\p{N}\"']+")).filter { it.isNotEmpty() }
    for (w in words) for (f in forms(w)) cats.firstOrNull { f in it.words }?.let { return it }
    return TaskCat.OTHER
}

/** When a task is for, as the list groups them. */
enum class TaskGroup(val title: String) { LATE("באיחור"), TODAY("היום"), SOON("בהמשך"), NO_DATE("בלי תאריך") }

fun taskGroup(dueAt: Long, now: Long, endOfToday: Long): TaskGroup = when {
    dueAt <= 0L -> TaskGroup.NO_DATE
    dueAt < now -> TaskGroup.LATE
    dueAt <= endOfToday -> TaskGroup.TODAY
    else -> TaskGroup.SOON
}

/** "When arriving" / "when leaving" a saved place. */
const val NEAR_IN = "in"
const val NEAR_OUT = "out"

/** A geofence id for a task, and back: (task id, arriving or leaving). */
fun nearId(taskId: String, near: String) = "tk:$near:$taskId"
fun nearTask(fenceId: String): Pair<String, String>? {
    val p = fenceId.split(':', limit = 3)
    return if (p.size == 3 && p[0] == "tk" && p[1] in listOf(NEAR_IN, NEAR_OUT) && p[2].isNotBlank()) p[2] to p[1] else null
}

/** A daily habit: who does it ("" = everyone), how many, in what unit, and on which weekdays (bit 0 = Sunday). */
data class Habit(
    val id: String, val name: String, val who: String = "", val target: Int = 1, val unit: String = "",
    val step: Int = 1, val days: Int = 0x7F, val icon: String = "star"
) {
    fun on(day: Long) = days and (1 shl weekdayOf(day)) != 0
    fun people(all: List<String>): List<String> {
        val names = who.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return names.ifEmpty { all }.distinctBy { it.trim().lowercase() }
    }
}

/**
 * A habit's day is kept as a chore item (the rules let a child write exactly that): [ChoreItem.doneBy] holds the
 * count. Its choreKey belongs to no chore, so lists of chores (and older versions of the app) skip it.
 */
const val HABIT_PREFIX = "habit:"
fun habitKey(id: String, day: Long, person: String) = "h_${id}_${day}_" + Integer.toHexString(person.trim().lowercase().hashCode())
fun habitCount(item: ChoreItem?): Int = item?.doneBy?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

/** The next count after a tap on + or -: a one-time habit is just on or off. */
fun habitNext(h: Habit, count: Int, up: Boolean): Int = (count + if (up) h.step else -h.step).coerceIn(0, h.target)

/** How much of someone's day is done. */
data class DayProgress(val done: Int, val total: Int) {
    val part: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    val all: Boolean get() = total > 0 && done >= total
}

/**
 * My progress today: my repeating tasks, my habits, my tasks that are due by tonight, and tasks I finished today on this
 * phone (a task without a date counts only once it is done, so the ring never starts with a debt).
 */
fun dayProgress(chores: List<Boolean>, habits: List<Boolean>, openDue: Int, doneTasks: Int): DayProgress {
    val done = chores.count { it } + habits.count { it } + doneTasks
    return DayProgress(done, chores.size + habits.size + openDue + doneTasks)
}
