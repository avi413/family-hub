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
