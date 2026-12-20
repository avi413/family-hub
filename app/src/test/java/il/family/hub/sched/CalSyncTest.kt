package il.family.hub.sched

import il.family.hub.data.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalSyncTest {
    private fun act(who: String, kind: Int = FLEX, key: String = "k1", name: String = "רופא שיניים") =
        Activity(key = key, name = name, who = who, kind = kind)
    private fun occ(a: Activity, drop: String = "", pick: String = "", cancelled: Boolean = false) =
        Occ("${a.key}_100", a, null, 100, 600, 660, drop, pick, cancelled, "")

    private val kids = listOf("דנה", "רון", "נועה")

    @Test fun parentGetsOwnAndChildren() {
        assertTrue(calRelevant(occ(act("דנה")), "יוסי", true, kids))
        assertTrue(calRelevant(occ(act("יוסי")), "יוסי", true, kids))
        assertTrue(calRelevant(occ(act(EVERYONE)), "יוסי", true, kids))
    }
    @Test fun parentDoesNotGetTheOtherParentsOwn() = assertFalse(calRelevant(occ(act("מיכל")), "יוסי", true, kids))
    @Test fun parentGetsWhatTheyDrive() = assertTrue(calRelevant(occ(act("מיכל"), drop = "יוסי"), "יוסי", true, kids))
    @Test fun childGetsOnlyOwn() {
        assertTrue(calRelevant(occ(act("דנה, רון")), "רון", false, kids))
        assertFalse(calRelevant(occ(act("דנה")), "רון", false, kids))
    }
    @Test fun noisyKindsNeverGo() {
        assertFalse(calRelevant(occ(act("דנה", kind = SCHOOL)), "יוסי", true, kids))
        assertFalse(calRelevant(occ(act("נועה", kind = FIXED, key = "frame-gan-1")), "יוסי", true, kids))
        assertFalse(calRelevant(occ(act("דנה"), cancelled = true), "יוסי", true, kids))
    }

    @Test fun namesInTitle() {
        val names = kids + listOf("יוסי", "מיכל")
        assertEquals("דנה", whoFromTitle("דנה רופא שיניים", names, "מיכל"))
        assertEquals("דנה", whoFromTitle("לקחת את דנה לחוג", names, "מיכל"))
        assertEquals("נועה", whoFromTitle("יום הולדת לנועה", names, "מיכל"))
        assertEquals("מיכל", whoFromTitle("פגישה בעבודה", names, "מיכל"))
        assertEquals("דנה, רון", whoFromTitle("דנה ורון - שחייה", names, "מיכל"))
    }

    @Test fun keysAreStableAndTagged() {
        val k = calKey("family@group.calendar.google.com", "abc123")
        assertEquals(k, calKey("family@group.calendar.google.com", "abc123"))
        assertEquals(calTag("family@group.calendar.google.com"), calTagOf(k))
        assertNull(calTagOf("some-activity"))
    }

    @Test fun exportIdIsValidForGoogle() {
        val id = exportId("k1_100")
        assertEquals(id, exportId("k1_100"))
        assertTrue(id.length in 5..1024)
        assertTrue(id.all { it in '0'..'9' || it in 'a'..'v' })
    }

    @Test fun eventTextShowsWhoAndRide() {
        val o = calOut(occ(act("דנה"), drop = "יוסי"))
        assertEquals("רופא שיניים · דנה", o.title)
        assertTrue(o.text.contains("מביא/ה: יוסי"))
        assertTrue(o.text.contains("אוסף/ת: עוד לא נקבע"))
    }
}

class TaskTimeTest {
    @Test fun hourAfterBet() = assertEquals(17 * 60 to "זום לרון", taskTime("זום לרון ב-17"))
    @Test fun hourWithoutDash() = assertEquals(17 * 60 to "זום לרון", taskTime("זום לרון ב17"))
    @Test fun colonTime() = assertEquals(16 * 60 + 30 to "חוג דנה", taskTime("חוג דנה 16:30"))
    @Test fun dotTimeAfterBet() = assertEquals(16 * 60 + 30 to "שחייה", taskTime("שחייה ב-16.30"))
    @Test fun smallHourIsAfternoon() = assertEquals(17 * 60 to "טלפון לסבתא", taskTime("טלפון לסבתא בשעה 5"))
    @Test fun morningWithColon() = assertEquals(9 * 60 to "רופא", taskTime("רופא 09:00"))
    @Test fun dateIsNotATime() = assertNull(taskTime("יום הולדת 20.12"))
    @Test fun numberIsNotATime() = assertNull(taskTime("לקנות 3 מתנות"))
    @Test fun noTime() = assertNull(taskTime("לקנות מתנה"))
    @Test fun docIdStable() = assertEquals(taskDocId("l1", "t1"), taskDocId("l1", "t1"))

    @Test fun dayItems() {
        val a = il.family.hub.data.Activity(key = "g_x_1", name = "רון מבחן מדעים", who = "רון", kind = DAY, startMin = 100, endMin = 100)
        val b = il.family.hub.data.Activity(key = "g_x_2", name = "בת מצווה", who = "נועה", kind = DAY, startMin = 101, endMin = 101)
        assertEquals(listOf("רון מבחן מדעים"), dayEventsOn(100, listOf(a, b)).map { it.label() })
        assertEquals(listOf("נועה: בת מצווה"), dayEventsOn(101, listOf(a, b)).map { it.label() })
        // A day item is never an occurrence: no rides, reminders or clashes.
        assertTrue(occurrences(listOf(a, b), emptyList(), 90, 110).isEmpty())
    }
}
