package il.family.hub.sched

import il.family.hub.data.Activity

/**
 * A saved place whose address a parent chose from search results (or the phone's location there). Activities are
 * linked to it by their place text: an activity whose place is [name] goes to this address.
 */
data class Spot(val id: String, val name: String, val address: String, val lat: Double, val lon: Double)

/** How a child gets to school: the school (a saved place's name) and who brings and collects. NONE = no ride. */
data class SchoolWay(val place: String = "", val drop: String = NONE, val pickup: String = NONE)

/** The family's saved places and the way to school of each child. */
data class PlaceBook(val spots: List<Spot> = emptyList(), val school: Map<String, SchoolWay> = emptyMap()) {
    fun find(text: String): Spot? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return spots.firstOrNull { it.name.trim().equals(t, true) }
    }
    fun schoolOf(child: String): SchoolWay? = school.entries.firstOrNull { it.key.trim().equals(child.trim(), true) }?.value
}

private fun isParent(name: String, parents: List<String>) = parents.any { it.trim().equals(name.trim(), true) }

/**
 * True when someone drives to this activity on a usual week: there are children in it, it is not at home or online,
 * and at least one leg is not "alone" or "no ride".
 */
fun Activity.drives(parents: List<String>): Boolean {
    if (kind != FIXED && kind != FLEX) return false
    if (isEveryone() || remote() || walk) return false
    if (whoList(who).all { isParent(it, parents) }) return false
    return listOf(defDrop, defPickup).any { it != ALONE && it != NONE }
}

/** Driven activities without a checked address, by their place text ("" = no place at all). */
data class NeedsAddress(val place: String, val activities: List<Activity>)

fun needsAddress(activities: List<Activity>, book: PlaceBook, parents: List<String>): List<NeedsAddress> =
    activities.filter { it.drives(parents) && book.find(it.place) == null }
        .groupBy { it.place.trim() }
        .map { (p, list) -> NeedsAddress(p, list.distinctBy { it.name.trim() + "|" + it.who.trim() }) }
        .sortedWith(compareBy({ it.place.isNotEmpty() }, { it.place }))

/** The key of the made-up activity behind a child's school rides. */
fun schoolKey(child: String) = "school-" + child.trim()

/** "בית הספר של דנה" and "בית הספר של רון" are the same kind of place: the name without "של <name>". */
fun baseName(name: String): String =
    OF_CHILD.replace(name.trim().lowercase(), "").trim()

/** The saved places that are some child's school (kept out of the everyday place list). */
fun PlaceBook.schoolSpots(): List<Spot> {
    val names = school.values.map { it.place.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    return spots.filter { it.name.trim().lowercase() in names }
}

private fun sameSpot(a: Spot, b: Spot) = kotlin.math.abs(a.lat - b.lat) < 0.0005 && kotlin.math.abs(a.lon - b.lon) < 0.0005

/**
 * Places that look like one place saved more than once: the same name apart from "של <child>", or the same spot on
 * the map. Each group has at least two places.
 */
fun duplicateGroups(spots: List<Spot>): List<List<Spot>> {
    val groups = mutableListOf<MutableList<Spot>>()
    for (s in spots) {
        val g = groups.firstOrNull { gr -> gr.any { o -> (baseName(o.name).isNotEmpty() && baseName(o.name) == baseName(s.name)) || sameSpot(o, s) } }
        if (g != null) g += s else groups += mutableListOf(s)
    }
    return groups.filter { it.size >= 2 }
}

/** Which places of a duplicate group to pre-select for merging: those on the most common spot, else all of them. */
fun mergeCandidates(group: List<Spot>): List<Spot> {
    val best = group.map { s -> group.filter { sameSpot(it, s) } }.maxByOrNull { it.size } ?: return group
    return if (best.size >= 2) best else group
}

private val OF_CHILD = Regex("\\s+של\\s+\\S+(\\s+\\S+)?$")

/** The name for a merged place: the shared name without "של <child>" when the group has one ("בית הספר"), else the first name. */
fun mergedName(group: List<Spot>): String {
    val first = group.first().name.trim()
    val bases = group.map { baseName(it.name) }.distinct()
    return if (bases.size == 1 && bases[0].isNotEmpty()) OF_CHILD.replace(first, "").trim().ifEmpty { first } else first
}

/**
 * The places to offer when choosing one: those typed in [query] first filtered, then the ones used most, then those
 * whose name is close to [hint] (the activity's name). Schools are left out unless [schools] or typed for.
 */
fun rankSpots(book: PlaceBook, usage: Map<String, Int>, hint: String, query: String, schools: Boolean, selected: String = ""): List<Spot> {
    val q = query.trim().lowercase()
    val school = book.schoolSpots().map { it.id }.toSet()
    val h = hint.trim().lowercase()
    return book.spots
        .filter { s -> q.isEmpty() || s.name.lowercase().contains(q) || s.address.lowercase().contains(q) }
        .filter { s -> schools || q.isNotEmpty() || s.id !in school || s.name.trim().equals(selected.trim(), true) }
        .sortedWith(
            compareBy<Spot>(
                { if (schools && it.id in school) 0 else 1 },
                { if (h.isNotEmpty() && (it.name.lowercase().contains(h) || h.contains(it.name.lowercase()))) 0 else 1 },
                { -(usage[it.name.trim().lowercase()] ?: 0) },
                { it.name }
            )
        )
}
