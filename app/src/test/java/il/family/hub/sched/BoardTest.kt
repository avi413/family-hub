package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BoardTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "אמא" to "parent", "נהוראי" to "child", "נועה" to "child")

    private val lessons = listOf(
        Activity(key = "l1", name = "מתמטיקה", who = "נהוראי", kind = SCHOOL, weekday = 2, startMin = 495, endMin = 540),
        Activity(key = "l2", name = "אנגלית", who = "נהוראי", kind = SCHOOL, weekday = 2, startMin = 765, endMin = 810)
    )
    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "מגרש", defDrop = "אבא")
    private val gym = Activity(key = "g", name = "חדר כושר", who = "אבא", kind = FIXED, weekday = 2, startMin = 1020, endMin = 1080, place = "מכון")

    @Test fun schoolIsOneBlockAndChildrenComeFirst() {
        val b = buildDay(tuesday, lessons + football, emptyList(), members)
        assertEquals(listOf("נהוראי", "נועה", "אבא", "אמא"), b.people)
        val s = b.slots.getValue("נהוראי").single()
        assertTrue(s.school)
        assertEquals(495, s.start)
        assertEquals(810, s.end)
    }

    @Test fun ridesShowWhoDrivesAndWhatIsOpen() {
        val b = buildDay(tuesday, lessons + football, emptyList(), members)
        assertEquals(2, b.rides.size)
        assertEquals("אבא", b.rides[0].driver)
        assertTrue(b.rides[1].pickup)
        assertTrue(b.rides[1].open)
    }

    @Test fun parentsActivityHasNoRideButShowsAsClash() {
        val day = tuesday
        val s = Session(key = sessionKey("f", day), activityKey = "f", date = day, startMin = 960, endMin = 1050, dropoff = "אבא", pickup = "אבא")
        val b = buildDay(day, lessons + football + gym, listOf(s), members)
        assertEquals(2, b.rides.size)
        assertTrue(b.clashes.any { it.contains("חדר כושר") })
    }

    @Test fun statusNowAndNext() {
        val b = buildDay(tuesday, lessons + football, emptyList(), members)
        val (a, n) = statusText(b.slots.getValue("נועה"), 600, today = true)
        assertEquals("פנוי עכשיו", a)
        assertEquals("אחר כך: כדורגל ב-16:00", n)
        assertEquals("בית ספר עד 13:30", statusText(b.slots.getValue("נהוראי"), 600, true).first)
    }

    @Test fun onlineLessonNeedsNoRide() {
        val zoom = Activity(key = "z", name = "זום", who = "נועה", kind = FIXED, weekday = 2, startMin = 990, endMin = 1020)
        val home = Activity(key = "h", name = "שיעור פרטי", who = "נהוראי", kind = FIXED, weekday = 2, startMin = 1000, endMin = 1060, place = "בבית")
        val b = buildDay(tuesday, listOf(zoom, home), emptyList(), members)
        assertTrue(b.rides.isEmpty())
        assertEquals(1, b.slots.getValue("נועה").size)
    }

    @Test fun holidayRemovesSchoolAndOptionallyClasses() {
        val vac = Activity(key = "vac-1", name = "חנוכה", who = "", kind = VACATION, startMin = tuesday.toInt() - 1, endMin = tuesday.toInt() + 2, note = "frames")
        val b = buildDay(tuesday, lessons + football + vac, emptyList(), members)
        assertTrue(b.slots.getValue("נהוראי").isEmpty())
        assertEquals(1, b.slots.getValue("נועה").size)
        assertEquals(listOf("חנוכה"), b.holidays)
        val b2 = buildDay(tuesday, lessons + football + vac.copy(note = "frames,activities"), emptyList(), members)
        assertTrue(b2.rides.isEmpty())
    }
}
