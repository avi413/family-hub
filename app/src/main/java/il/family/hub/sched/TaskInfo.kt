package il.family.hub.sched

/** A link found in a task's text or notes, with a short label for its button. */
data class TaskLink(val url: String, val label: String)

private val urlRe = Regex("""(?:https?://|www\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""", RegexOption.IGNORE_CASE)
private val bareRe = Regex("""(?<![A-Za-z0-9./@-])(?:[a-z0-9-]+\.)?(?:zoom\.us|meet\.google\.com|teams\.microsoft\.com)/[A-Za-z0-9\-._~:/?#@!$&'()*+,;=%]+""", RegexOption.IGNORE_CASE)

/** The button text for a link: a video call, a map, or just the site. */
fun linkLabel(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').lowercase().removePrefix("www.")
    return when {
        host.endsWith("zoom.us") || host.endsWith("zoom.com") -> "🎥 הצטרפות לזום"
        host.endsWith("meet.google.com") -> "🎥 הצטרפות ל-Meet"
        host.endsWith("teams.microsoft.com") || host.endsWith("teams.live.com") -> "🎥 הצטרפות ל-Teams"
        host == "maps.google.com" || host == "maps.app.goo.gl" || host == "waze.com" || host == "ul.waze.com" ||
            (host.endsWith("google.com") && url.contains("/maps")) -> "📍 פתיחה במפה"
        else -> "🔗 $host"
    }
}

/** Every web link in the given texts, in order, without repeats (a trailing dot or bracket is not part of it). */
fun taskLinks(vararg texts: String): List<TaskLink> {
    val seen = LinkedHashMap<String, TaskLink>()
    for (t in texts) {
        val found = (urlRe.findAll(t) + bareRe.findAll(t)).sortedBy { it.range.first }
        for (m in found) {
            var u = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '\'')
            if (u.length < 8) continue
            if (!u.startsWith("http", ignoreCase = true)) u = "https://$u"
            val key = u.lowercase().trimEnd('/')
            if (key !in seen) seen[key] = TaskLink(u, linkLabel(u))
        }
    }
    return seen.values.toList()
}

/** True when a task carries more than its title: a place, notes or a link. */
fun hasMore(text: String, place: String, notes: String): Boolean =
    place.isNotBlank() || notes.isNotBlank() || taskLinks(text).isNotEmpty()
