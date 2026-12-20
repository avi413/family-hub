package il.family.hub.sched

/**
 * The facts of a day, as plain Hebrew lines, for the AI-written morning summary. Only what the family's own data says;
 * no addresses, codes or phone numbers.
 */
fun briefFacts(
    board: DayBoard,
    weather: String?,
    tips: List<Tip>,
    leaves: Map<String, Leave>,
    openTasks: Int,
    waitingDeliveries: Int,
    birthdays: List<String>
): String {
    val out = mutableListOf<String>()
    out += "היום: ${dayLabel(board.day)}"
    if (board.holidays.isNotEmpty()) out += "חג/חופש: " + board.holidays.joinToString(", ")
    if (board.events.isNotEmpty()) out += "היום (בלי שעה): " + board.events.joinToString(", ") { it.label() }
    weather?.let { out += "מזג אוויר: " + plain(it) }
    for (p in board.people) {
        val slots = board.slots[p].orEmpty()
        if (slots.isEmpty()) continue
        out += "$p: " + slots.joinToString("; ") { s -> (if (s.school) "בית ספר/גן" else s.title) + " ${hm(s.start)}-${hm(s.end)}" }
    }
    for (r in board.rides) {
        val drive = when {
            r.driver.isBlank() -> "עוד אין מי שלוקח"
            r.driver == ALONE -> "לבד"
            else -> "לוקח/ת: ${r.driver}"
        }
        val lv = leaves[r.key]?.let { ", לצאת מהבית ב-${hm(it.leaveMin)}" }.orEmpty()
        out += "הסעה ${hm(r.time)}: " + (if (r.pickup) "איסוף ${r.who} מ${r.title}" else "הבאה של ${r.who} ל${r.title}") + " ($drive$lv)"
    }
    for (t in tips) out += "המלצה: " + plain(t.text) + " (" + plain(t.why) + ")"
    if (openTasks > 0) out += "משימות פתוחות בצ'אט: $openTasks"
    if (waitingDeliveries > 0) out += "משלוחים שמחכים לאיסוף: $waitingDeliveries"
    if (birthdays.isNotEmpty()) out += "יום הולדת היום: " + birthdays.joinToString(", ")
    return out.joinToString("\n")
}

/** Without the direction marks used for display. */
fun plain(s: String) = s.replace("\u202A", "").replace("\u202C", "")

private val TIME = Regex("""\b\d{1,2}:\d{2}\b""")

/**
 * Checks an AI summary against its facts: not empty, short, and every clock time in it appears in the facts
 * (a wrong time on the family screen is worse than no summary).
 */
fun briefOk(text: String, facts: String): Boolean {
    val t = text.trim()
    if (t.length < 10 || t.length > 420) return false
    val known = TIME.findAll(facts).map { it.value.padStart(5, '0') }.toSet()
    return TIME.findAll(t).all { it.value.padStart(5, '0') in known }
}
