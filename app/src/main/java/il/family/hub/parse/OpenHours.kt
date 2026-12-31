package il.family.hub.parse

import java.time.LocalDateTime

/** Opening times of a pickup point: [day] is Sunday = 0 .. Saturday = 6, the times are minutes after midnight. */
data class OpenSpan(val day: Int, val from: Int, val to: Int)

/** Is the place open now, and what the person at the door needs to know ("פתוח עכשיו · עד 19:00"). */
data class OpenNow(val open: Boolean, val closingSoon: Boolean, val text: String)

private val dayNames = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")
private val dayToken = Regex("""ראשון|שני|שלישי|רביעי|חמישי|שישי|שבת|(?<![א-ת])[א-וש](?![א-ת])""")
private val rangeBetween = Regex("""\s*['׳]?\s*(?:-|עד)\s*(?:יום\s+)?""")
private val timeRange = Regex("""(\d{1,2}):(\d{2})\s*(?:-|עד)\s*(\d{1,2}):(\d{2})""")

private fun dayOf(token: String): Int =
    if (token.length > 1) dayNames.indexOf(token) else if (token == "ש") 6 else token[0] - 'א'

/**
 * Reads "ראשון 14:00-19:00 שני-חמישי 11:00-19:00" or "א'-ה' 9:00-13:00, 16:00-19:00". Empty when the days are not
 * written: a guess would send someone to a closed door.
 */
fun parseHours(hours: String): List<OpenSpan> {
    val out = mutableListOf<OpenSpan>()
    var days = emptyList<Int>()
    var end = 0
    for (m in timeRange.findAll(hours)) {
        val before = hours.substring(end, m.range.first)
        end = m.range.last + 1
        val tokens = dayToken.findAll(before).toList()
        if (tokens.isNotEmpty()) {
            val set = sortedSetOf<Int>()
            tokens.forEachIndexed { i, t ->
                val d = dayOf(t.value)
                val prev = tokens.getOrNull(i - 1)
                if (prev != null && rangeBetween.matches(before.substring(prev.range.last + 1, t.range.first))) {
                    var x = dayOf(prev.value)
                    while (x != d) { set += x; x = (x + 1) % 7 }
                }
                set += d
            }
            days = set.toList()
        }
        if (days.isEmpty()) return emptyList()
        val (h1, m1, h2, m2) = m.destructured
        val from = h1.toInt() * 60 + m1.toInt()
        val to = (h2.toInt() * 60 + m2.toInt()).let { if (it == 0) 24 * 60 else it }
        if (to > from) days.forEach { out += OpenSpan(it, from, to) }
    }
    return out.sortedWith(compareBy({ it.day }, { it.from }))
}

private fun clock(min: Int) = "%02d:%02d".format(java.util.Locale.US, min / 60 % 24, min % 60)

/** Null when the message has no opening hours that can be read. */
fun openNow(hours: String, now: LocalDateTime): OpenNow? {
    val spans = parseHours(hours)
    if (spans.isEmpty()) return null
    val today = now.dayOfWeek.value % 7
    val min = now.hour * 60 + now.minute
    spans.firstOrNull { it.day == today && min >= it.from && min < it.to }?.let {
        val left = it.to - min
        return if (left <= 60) OpenNow(true, true, "פתוח עכשיו · נסגר בעוד $left דקות (${clock(it.to)})")
        else OpenNow(true, false, "פתוח עכשיו · עד ${clock(it.to)}")
    }
    for (ahead in 0..7) {
        val day = (today + ahead) % 7
        val next = spans.firstOrNull { it.day == day && (ahead > 0 || it.from > min) } ?: continue
        val whenText = when (ahead) { 0 -> "היום"; 1 -> "מחר"; else -> if (day == 6) "בשבת" else "ביום ${dayNames[day]}" }
        return OpenNow(false, false, "סגור עכשיו · נפתח $whenText ב-${clock(next.from)}")
    }
    return null
}

/** True when the pickup point has a street and a number; a shop's name alone can only be searched for. */
fun hasStreet(point: String): Boolean = Regex("""[א-תA-Za-z]\s+\d{1,4}(?:\s|,|$)""").containsMatchIn(point)

/** The street part of a pickup point for the map: "צ'יטה שופס חולון, כיכר וויצמן 8 חולון" is found by its address. */
fun pickupAddress(point: String): String =
    point.replace("(בית עסק)", ",").split(',').map { it.trim() }.lastOrNull { Regex("""[א-תA-Za-z]\s+\d{1,4}(?:\s|$)""").containsMatchIn(it) } ?: point.trim()
