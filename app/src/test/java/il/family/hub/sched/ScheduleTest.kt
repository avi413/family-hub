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

class ChoreBirthdayTest {
    private val sunday = LocalDate.of(2026, 12, 20).toEpochDay()

    @Test fun fixedChoreFollowsDayMask() {
        // Sunday and Tuesday
        val dog = il.family.hub.data.Chore(key = "dog", name = "הכלב", assignee = "יואב", days = (1 shl 0) or (1 shl 2))
        val r = choreOccurrences(listOf(dog), emptyList(), sunday, sunday + 6)
        assertEquals(listOf(sunday, sunday + 2), r.map { it.date })
        assertEquals("יואב", r[0].assignee)
    }

    @Test fun itemOverridesAssigneeAndDone() {
        val dog = il.family.hub.data.Chore(key = "dog", name = "הכלב", assignee = "יואב", days = 1)
        val item = il.family.hub.data.ChoreItem(key = sessionKey("dog", sunday), choreKey = "dog", date = sunday, assignee = "נועה", done = true)
        val r = choreOccurrences(listOf(dog), listOf(item), sunday, sunday)
        assertEquals("נועה", r[0].assignee)
        assertTrue(r[0].done)
    }

    @Test fun variableChoreOnlyThroughItems() {
        val dishes = il.family.hub.data.Chore(key = "d", name = "כלים", days = 0)
        val item = il.family.hub.data.ChoreItem(key = "i", choreKey = "d", date = sunday + 1, assignee = "דנה")
        assertEquals(1, choreOccurrences(listOf(dishes), listOf(item), sunday, sunday + 6).size)
        assertTrue(choreOccurrences(listOf(dishes), listOf(item), sunday + 2, sunday + 6).isEmpty())
    }

    @Test fun nextBirthdayRollsToNextYear() {
        assertEquals(LocalDate.of(2027, 3, 5).toEpochDay(), nextBirthday(3, 5, sunday))
        assertEquals(sunday, nextBirthday(12, 20, sunday))
        assertEquals(LocalDate.of(2027, 2, 28).toEpochDay(), nextBirthday(2, 29, sunday))
    }

    @Test fun ageOnlyWithBirthYear() {
        val next = LocalDate.of(2027, 3, 5).toEpochDay()
        assertEquals(10, turning(2017, next))
        assertEquals(null, turning(0, next))
    }
}

class ScanParseTest {
    @Test fun timetableJson() {
        val r = parseScan(
            """{"kind":"timetable","childName":"נועה","lessons":[
              {"day":0,"subject":"מתמטיקה","start":"8:00","end":"08:45","equipment":"מחברת"},
              {"day":9,"subject":"לא תקין","start":"09:00"},
              {"day":1,"subject":"","start":"09:00"},
              {"day":2,"subject":"אנגלית","start":"10.15"}]}"""
        )
        assertEquals("timetable", r.kind)
        assertEquals("נועה", r.child)
        assertEquals(2, r.lessons.size)
        assertEquals(480, r.lessons[0].start)
        assertEquals("מחברת", r.lessons[0].note)
        assertEquals(10 * 60 + 15 + 45, r.lessons[1].end)
    }

    @Test fun partyJsonInsideCodeFence() {
        val r = parseScan("```json\n{\"kind\":\"party\",\"celebrant\":\"דני\",\"partyDay\":14,\"partyMonth\":3,\"partyTime\":\"16:30\",\"place\":\"גן המשחקים\"}\n```")
        assertEquals(14, r.party!!.day)
        assertEquals(16 * 60 + 30, r.party!!.startMin)
        assertEquals(0, r.party!!.year)
    }

    @Test fun otherHasNoParty() {
        assertEquals(null, parseScan("""{"kind":"other"}""").party)
    }

    @Test fun badTimesRejected() {
        assertEquals(null, parseHm("25:00"))
        assertEquals(null, parseHm("abc"))
        assertEquals(null, parseHm(null))
    }

    @Test fun periodOnlyTimetableKeepsLessons() {
        val r = parseScan("""{"kind":"timetable","childName":"ח'3","lessons":[
            {"day":0,"subject":"מדעים","period":4,"room":"ליאת גבור"},
            {"day":1,"subject":"מתמטיקה","period":3},
            {"day":2,"subject":"ללא שעה ובלי מספר"}]}""")
        assertEquals(2, r.lessons.size)
        assertEquals(-1, r.lessons[0].start)
        assertEquals(4, r.lessons[0].period)
    }

    @Test fun eventTypeIsRead() {
        val r = parseScan("""{"kind":"party","eventType":"בר מצווה","celebrant":"יואב","partyDay":5,"partyMonth":6}""")
        assertEquals("בר מצווה", r.party!!.eventType)
    }

    @Test fun voucherJsonIsRead() {
        val r = parseScan("""{"kind":"voucher","store":"שובר לסרט","title":"Promo 99 - 1","code":"501184108450","validUntil":"07/01/2027","notes":"למימוש עד 30 יום"}""")
        assertEquals("501184108450", r.voucher!!.code)
        assertEquals("Promo 99 - 1", r.voucher!!.title)
        assertTrue(r.voucher!!.expiry != null)
        assertEquals(null, r.voucher!!.amount)
    }

    @Test fun dayFirstDates() {
        assertTrue(parseDmy("07/01/2027") != null)
        assertEquals(null, parseDmy("31/02/2027"))
        assertEquals(null, parseDmy("abc"))
    }
}
