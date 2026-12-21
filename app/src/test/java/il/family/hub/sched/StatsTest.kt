package il.family.hub.sched

import il.family.hub.data.Activity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class StatsTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "אמא" to "parent", "יואב" to "child", "נועה" to "child")
    private val lesson = Activity(key = "l1", name = "מתמטיקה", who = "יואב", kind = SCHOOL, weekday = 2, startMin = 495, endMin = 540)
    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "מגרש", defDrop = "אבא")

    @Test fun classesAreCountedButNotSchool() {
        val b = listOf(buildDay(tuesday, listOf(lesson, football), emptyList(), members))
        val s = weekStats(b, listOf("יואב", "נועה"))
        assertEquals(ClassLoad(0, 0), s.classes["יואב"])
        assertEquals(ClassLoad(1, 90), s.classes["נועה"])
    }

    @Test fun drivesAndOpenRides() {
        val b = listOf(buildDay(tuesday, listOf(football), emptyList(), members))
        val s = weekStats(b, listOf("נועה"))
        assertEquals(mapOf("אבא" to 1), s.drives)
        assertEquals(1, s.noDriver)
        // once the pickup time has passed, the open ride no longer counts
        assertEquals(0, weekStats(b, listOf("נועה"), tuesday, 1100).noDriver)
    }
}
