package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScheduleTest {
    // 2026-12-20 is a Sunday
    private val sunday = LocalDate.of(2026, 12, 20).toEpochDay()

    private val fixed = Activity(key = "a", name = "שחייה", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1020, defPickup = "אבא")
    private val flex = Activity(key = "b", name = "כדורגל", who = "יואב", kind = FLEX)

    @Test fun weekdayIsSundayBased() {
        assertEquals(0, weekdayOf(sunday))
        assertEquals(6, weekdayOf(sunday + 6))
    }

    @Test fun fixedRepeatsEveryWeek() {
        val r = occurrences(listOf(fixed), emptyList(), sunday, sunday + 13)
        assertEquals(2, r.size)
        assertEquals(sunday + 2, r[0].date)
        assertEquals(sunday + 9, r[1].date)
        assertEquals("אבא", r[0].pickup)
    }

    @Test fun overrideChangesOneDay() {
        val day = sunday + 2
        val s = Session(key = sessionKey("a", day), activityKey = "a", date = day, startMin = 1000, endMin = 1050, pickup = ALONE)
        val r = occurrences(listOf(fixed), listOf(s), sunday, sunday + 13)
        assertEquals(1000, r[0].startMin)
        assertEquals(ALONE, r[0].pickup)
        assertEquals(960, r[1].startMin)
    }

    @Test fun flexibleOnlyThroughSessions() {
        val s = Session(key = "s1", activityKey = "b", date = sunday + 4, startMin = 1080, endMin = 1140)
        val r = occurrences(listOf(flex), listOf(s), sunday, sunday + 6)
        assertEquals(1, r.size)
        assertTrue(r[0].needsPickup())
        assertTrue(occurrences(listOf(flex), listOf(s), sunday + 7, sunday + 13).isEmpty())
    }

    @Test fun cancelledNeverNeedsPickup() {
        val s = Session(key = "s1", activityKey = "b", date = sunday, startMin = 1, endMin = 2, cancelled = true)
        assertFalse(occurrences(listOf(flex), listOf(s), sunday, sunday)[0].needsPickup())
    }
}

class RoutingTest {
    private val act = Activity(key = "a", name = "שחייה", who = "נועה", kind = FIXED, weekday = 0, startMin = 1, endMin = 2)
    private fun occ(drop: String = "", pickup: String = "") =
        Occ("k", act, null, 0, 1, 2, drop, pickup, false, "")

    @Test fun unknownUserGetsEverything() {
        assertTrue(il.family.hub.involves(occ(pickup = "דנה"), null, null))
    }

    @Test fun assignedParentOnly() {
        val o = occ(drop = "אבי", pickup = "דנה")
        assertTrue(il.family.hub.involves(o, "דנה", "parent"))
        assertTrue(il.family.hub.involves(o, " אבי ", "parent"))
        assertFalse(il.family.hub.involves(o, "יוסי", "parent"))
    }

    @Test fun unassignedPickupGoesToParentsNotChildren() {
        val o = occ()
        assertTrue(il.family.hub.involves(o, "דנה", "parent"))
        assertFalse(il.family.hub.involves(o, "יוסי", "child"))
        assertTrue(il.family.hub.involves(o, "נועה", "child"))
    }
}

class NoRideTest {
    private val act = Activity(key = "a", name = "שיעור פרטי", who = "נועה", kind = FLEX)
    private val o = Occ("k", act, null, 0, 1, 2, "", NONE, false, "")

    @Test fun reminderOnlyNeverNeedsPickup() {
        assertFalse(o.needsPickup())
    }

    @Test fun parentsStillGetTheReminder() {
        assertTrue(il.family.hub.involves(o, "דנה", "parent"))
        assertFalse(il.family.hub.involves(o, "יוסי", "child"))
    }
}
