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

/** Where each web link stands in [text] and what it opens (a trailing dot or bracket is not part of it). */
fun linkSpans(text: String): List<Pair<IntRange, String>> {
    val out = mutableListOf<Pair<IntRange, String>>()
    for (m in (urlRe.findAll(text) + bareRe.findAll(text)).sortedBy { it.range.first }) {
        val u = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '\'')
        if (u.length < 8 || out.any { m.range.first <= it.first.last }) continue
        out += (m.range.first until m.range.first + u.length) to if (u.startsWith("http", ignoreCase = true)) u else "https://$u"
    }
    return out
}

/** Every web link in the given texts, in order, without repeats (a trailing dot or bracket is not part of it). */
fun taskLinks(vararg texts: String): List<TaskLink> {
    val seen = LinkedHashMap<String, TaskLink>()
    for (t in texts) {
        for ((_, u) in linkSpans(t)) {
            val key = u.lowercase().trimEnd('/')
            if (key !in seen) seen[key] = TaskLink(u, linkLabel(u))
        }
    }
    return seen.values.toList()
}
