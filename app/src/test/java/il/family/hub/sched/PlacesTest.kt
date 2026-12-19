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

    private fun spot(id: String, name: String, lat: Double = 32.0, lon: Double = 34.8) = Spot(id, name, "כתובת $name", lat, lon)
    private val schoolA = spot("1", "בית הספר של דנה", 32.0100, 34.8100)
    private val schoolB = spot("2", "בית הספר של רון", 32.0100, 34.8100)
    private val schoolC = spot("3", "בית הספר של מיה", 32.0100, 34.8100)
    private val otherSchool = spot("4", "בית הספר של יואב", 32.0500, 34.8500)
    private val gymSpot = spot("5", "קליסטניקס אבא", 32.0300, 34.7800)

    @Test fun baseNameDropsTheChild() {
        assertEquals("בית הספר", baseName("בית הספר של דנה"))
        assertEquals("מתמטיקה", baseName("מתמטיקה"))
        assertEquals("קליסטניקס אבא", baseName("קליסטניקס אבא"))
    }

    @Test fun siblingsSchoolsAreOneDuplicateGroup() {
        val groups = duplicateGroups(listOf(schoolA, schoolB, schoolC, otherSchool, gymSpot))
        assertEquals(1, groups.size)
        assertEquals(4, groups[0].size)
        // only the three on the same spot are pre-selected: the other school has another address
        assertEquals(setOf("1", "2", "3"), mergeCandidates(groups[0]).map { it.id }.toSet())
        assertEquals("בית הספר", mergedName(mergeCandidates(groups[0])))
    }

    @Test fun differentNamesOnTheSameSpotAreOneGroup() {
        val a = spot("a", "גן", 32.0, 34.8)
        val b = spot("b", "הגן של אלה", 32.00001, 34.80001)
        assertEquals(1, duplicateGroups(listOf(a, b, gymSpot)).size)
        assertTrue(duplicateGroups(listOf(a, gymSpot)).isEmpty())
    }

    @Test fun schoolsStayOutOfTheEverydayList() {
        val book = PlaceBook(
            listOf(schoolA, gymSpot, spot("6", "חוג ציור")),
            mapOf("דנה" to SchoolWay("בית הספר של דנה", "אבא", "אמא"))
        )
        val everyday = rankSpots(book, emptyMap(), "", "", schools = false).map { it.id }
        assertTrue("1" !in everyday && "5" in everyday)
        // typing finds a school; the way to school lists schools first; the chosen one stays visible
        assertTrue(rankSpots(book, emptyMap(), "", "ספר", schools = false).any { it.id == "1" })
        assertEquals("1", rankSpots(book, emptyMap(), "", "", schools = true).first().id)
        assertTrue(rankSpots(book, emptyMap(), "", "", schools = false, selected = "בית הספר של דנה").any { it.id == "1" })
    }

    @Test fun mostUsedAndClosestNamesComeFirst() {
        val book = PlaceBook(listOf(spot("a", "אולם"), spot("b", "בריכה"), spot("c", "גן")), emptyMap())
        assertEquals("b", rankSpots(book, mapOf("בריכה" to 5, "אולם" to 1), "", "", false).first().id)
        assertEquals("c", rankSpots(book, mapOf("בריכה" to 5), "גן", "", false).first().id)
    }
}
