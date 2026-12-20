package il.family.hub.sched

import java.security.MessageDigest

/*
 * Two-way sync with Google Calendar: the rules, without Android or the network (tested in CalSyncTest).
 *
 * Into the app: a timed event of a calendar a parent chose becomes a one-time activity (FLEX + one session) whose key
 * is made from the calendar and the event (calKey), so the same shared calendar read by two parents is one activity.
 * Out of the app: every phone that chose a calendar to write to gets the occurrences that concern its person: a
 * parent gets their own and the children's, a child only their own. Each written event has an id made from the
 * occurrence (exportId), so writing again updates it instead of adding a copy, and a private mark so the app finds
 * its own events and never reads them back as new ones.
 */

/** Days ahead that are kept in sync both ways. */
const val CAL_DAYS = 30

private fun sha(s: String): ByteArray = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())

private fun hex(s: String, n: Int) = sha(s).joinToString("") { "%02x".format(it) }.take(n)

/** The short mark of a calendar inside activity keys. */
fun calTag(calendarId: String) = hex(calendarId, 8)

/** The activity key of an event that came from a calendar. */
fun calKey(calendarId: String, eventId: String) = "g_${calTag(calendarId)}_${hex(eventId, 12)}"

/** The calendar mark inside an activity key, or null when it did not come from a calendar. */
fun calTagOf(activityKey: String): String? =
    if (activityKey.startsWith("g_")) activityKey.removePrefix("g_").substringBefore('_').takeIf { it.length == 8 } else null

/** Google event ids allow the letters a-v and digits (base32hex), 5 to 1024 characters. */
fun exportId(occKey: String): String {
    val alphabet = "0123456789abcdefghijklmnopqrstuv"
    val bytes = sha("fh:$occKey")
    val sb = StringBuilder("fh")
    var buf = 0; var bits = 0
    for (b in bytes) {
        buf = (buf shl 8) or (b.toInt() and 0xff); bits += 8
        while (bits >= 5) { sb.append(alphabet[(buf shr (bits - 5)) and 31]); bits -= 5 }
    }
    return sb.toString()
}

/** Who an event is for: family names written in its title, else [fallback] (the calendar's person). */
fun whoFromTitle(title: String, names: Collection<String>, fallback: String): String {
    val t = " " + title.replace(Regex("[,.:;()\\-–!?/]"), " ") + " "
    val found = names.filter { n ->
        val name = n.trim()
        // A name, or a name after a Hebrew prefix letter (לדנה, ודנה, שדנה, הדנה, בדנה, מדנה).
        name.isNotBlank() && Regex("\\s[ולשהבמ]?${Regex.escape(name)}\\s").containsMatchIn(t)
    }
    return if (found.isEmpty()) fallback else found.joinToString(", ")
}

/**
 * Whether an occurrence goes to the calendar of [me]: their own, or for a parent also every child's. Holidays, school
 * lessons, kindergarten frames and cancelled ones never go (they are many and are not events of the day).
 */
fun calRelevant(o: Occ, me: String, parent: Boolean, children: Collection<String>): Boolean {
    val a = o.activity
    if (o.cancelled || a.kind == SCHOOL || a.kind == VACATION || a.key.startsWith("frame-")) return false
    if (a.includes(me)) return true
    if (!parent) return false
    if (a.isEveryone()) return true
    if (o.dropoff.trim().equals(me.trim(), true) || o.pickup.trim().equals(me.trim(), true)) return true
    return whoList(a.who).any { w -> children.any { it.trim().equals(w, true) } }
}

private fun legText(v: String) = when (v.trim()) { "" -> "עוד לא נקבע"; ALONE -> "לבד"; NONE -> "אין צורך"; else -> v.trim() }

/** One event as the app writes it. */
data class CalOut(val id: String, val title: String, val day: Long, val startMin: Int, val endMin: Int, val place: String, val text: String) {
    /** Changes when anything shown in the calendar changes (kept on the event to skip writing it again). */
    val hash: String get() = hex("$title|$day|$startMin|$endMin|$place|$text", 12)
}

fun calOut(o: Occ): CalOut {
    val a = o.activity
    val who = if (a.isEveryone()) EVERYONE else whoList(a.who).joinToString(", ")
    val ride = if (a.remote() || (o.dropoff == NONE && o.pickup == NONE)) ""
    else "\nמביא/ה: ${legText(o.dropoff)} · אוסף/ת: ${legText(o.pickup)}"
    val title = if (who.isBlank() || a.name.contains(who)) a.name else "${a.name} · $who"
    val note = o.note.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
    return CalOut(exportId(o.key), title, o.date, o.startMin, maxOf(o.endMin, o.startMin + 15), a.place, "מי: $who$ride$note\n\nמהאפליקציה משפחה")
}

/** An event read from a calendar (times already in Israel time). */
data class CalIn(val calendarId: String, val eventId: String, val title: String, val day: Long, val startMin: Int, val endMin: Int, val place: String, val updated: Long)

/** The chat document id of a task that came from Google Tasks. */
fun taskDocId(listId: String, taskId: String) = "gt_" + hex("$listId/$taskId", 16)

// "17:30", "ב-17:30", "בשעה 9:00" (a colon), or a bare hour only after ב/בשעה: "ב-17", "ב17", "בשעה 5", "ב-16.30".
// A date like "20.12" has no ב before it, so it is not read as a time.
private val TASK_TIME = Regex("""(?<=^|\s)(?:(?:בשעה\s*|ב-?\s?)?(\d{1,2}):(\d{2})|(?:בשעה\s*|ב-?\s?)(\d{1,2})(?:\.(\d{2}))?)(?=$|\s|[,.!?])""")

/**
 * A time written in a task's title (Google Tasks gives other apps the date only, never the time), as minutes, and the
 * title without it. Hours 1-7 mean the afternoon (a child's "ב-5" is 17:00). Null when the title has no time.
 */
fun taskTime(title: String): Pair<Int, String>? {
    val m = TASK_TIME.find(title) ?: return null
    var h = m.groupValues[1].ifEmpty { m.groupValues[3] }.toIntOrNull() ?: return null
    val mi = m.groupValues[2].ifEmpty { m.groupValues[4] }.ifEmpty { "0" }.toInt()
    if (h !in 0..23 || mi !in 0..59) return null
    if (h in 1..7) h += 12
    val rest = title.removeRange(m.range).replace(Regex("\\s+"), " ").trim().trimEnd('-', ',', ' ')
    return h * 60 + mi to rest.ifBlank { title.trim() }
}
