package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlacesTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "נועה" to "child", "תום" to "child")
    private val parents = listOf("אבא")
    private val gym = Spot("1", "אולם ספורט", "הרצל 1", 32.0, 34.8)
    private val school = Spot("2", "בית ספר אלון", "הגפן 3", 32.01, 34.79)
    private val book = PlaceBook(listOf(gym, school))

    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "אולם ספורט", defDrop = "אבא")
    private val piano = Activity(key = "p", name = "פסנתר", who = "תום", kind = FIXED, weekday = 2, startMin = 900, endMin = 945, place = "רונית")
    private val walk = Activity(key = "w", name = "צופים", who = "תום", kind = FIXED, weekday = 2, startMin = 1000, endMin = 1100, place = "שבט", defDrop = ALONE, defPickup = ALONE)
    private val zoom = Activity(key = "z", name = "אנגלית בזום", who = "נועה", kind = FIXED, weekday = 2, startMin = 1100, endMin = 1130)
    private val noPlace = Activity(key = "n", name = "שחייה", who = "נועה", kind = FIXED, weekday = 3, startMin = 1000, endMin = 1060)
    private val lesson = Activity(key = "l", name = "חשבון", who = "נועה", kind = SCHOOL, weekday = 2, startMin = 480, endMin = 525, place = "המורה דנה")

    @Test fun onlyDrivenActivitiesWithoutAnAddressAreListed() {
        val need = needsAddress(listOf(football, piano, walk, zoom, noPlace, lesson), book, parents)
        assertEquals(listOf("", "רונית"), need.map { it.place })
        assertEquals("שחייה", need[0].activities.single().name)
        assertNotNull(book.find(" אולם ספורט "))
    }

    @Test fun schoolRidesFollowTheChildsWay() {
        val ways = mapOf("נועה" to SchoolWay("בית ספר אלון", drop = "אבא", pickup = NONE))
        val b = buildDay(tuesday, listOf(lesson.copy(endMin = 780)), emptyList(), members, ways)
        val r = b.rides.single()
        assertEquals(480, r.time)
        assertEquals("אבא", r.driver)
        assertEquals("בית ספר אלון", r.place)
        assertEquals(schoolKey("נועה"), r.occ.activity.key)
        assertTrue(departures(b).first().ride.contains("אבא"))
    }

    @Test fun aDayChangeOfASchoolRideIsKept() {
        val ways = mapOf("נועה" to SchoolWay("בית ספר אלון", drop = "", pickup = ""))
        val k = sessionKey(schoolKey("נועה"), tuesday)
        val s = Session(key = k, activityKey = schoolKey("נועה"), date = tuesday, startMin = 480, endMin = 525, dropoff = "אבא", pickup = "")
        val b = buildDay(tuesday, listOf(lesson), listOf(s), members, ways)
        assertEquals("אבא", b.rides.first { !it.pickup }.driver)
        assertTrue(b.rides.first { it.pickup }.open)
    }

    @Test fun noWayNoSchoolRides() {
        assertTrue(buildDay(tuesday, listOf(lesson), emptyList(), members).rides.isEmpty())
    }
}
