package il.family.hub.sched

import il.family.hub.data.Activity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BriefTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "נועה" to "child")
    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "רחוב הרצל 5", defDrop = "אבא")

    @Test fun factsHaveThePlanButNoAddress() {
        val b = buildDay(tuesday, listOf(football), emptyList(), members)
        val drop = b.rides.first { !it.pickup }
        val f = briefFacts(b, "☁️ \u202A12°-21°\u202C", emptyList(), mapOf(drop.key to Leave(937, 18, 0, 955)), 2, 1, emptyList())
        assertTrue(f.contains("נועה: כדורגל 16:00-17:30"))
        assertTrue(f.contains("לצאת מהבית ב-15:37"))
        assertTrue(f.contains("עוד אין מי שלוקח")) // the pickup
        assertFalse(f.contains("הרצל"))
        assertFalse(f.contains("\u202A"))
    }

    @Test fun summaryWithATimeThatIsNotInTheFactsIsRejected() {
        val facts = "הסעה 16:00: הבאה של נועה לכדורגל"
        assertTrue(briefOk("נועה בכדורגל ב-16:00, אבא לוקח.", facts))
        assertFalse(briefOk("נועה בכדורגל ב-16:30, אבא לוקח.", facts))
        assertFalse(briefOk("", facts))
    }
}
