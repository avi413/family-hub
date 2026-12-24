package il.family.hub.sched

import il.family.hub.data.Activity
import il.family.hub.data.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DayPlanTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "אמא" to "parent", "נועה" to "child")
    private val gym = Activity(key = "g", name = "אימון", who = "אבא", kind = FIXED, weekday = 2, startMin = 1080, endMin = 1140, place = "סטודיו", defDrop = NONE, defPickup = NONE, note = "מגבת")
    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "מגרש", defDrop = "אבא", defPickup = "אבא")

    private fun plan(me: String, vararg a: Activity, sessions: List<Session> = emptyList(), tasks: List<PlanTask> = emptyList(), known: (String) -> Boolean = { true }) =
        dayPlan(buildDay(tuesday, a.toList(), sessions, members), me, me != "נועה", tasks, known = known)

    @Test fun myOwnActivityWithAPlaceIsADrive() {
        val s = plan("אבא", gym).single()
        assertTrue(s.goes)
        assertEquals(1080 - DROP_EARLY, s.arrive)
        assertEquals("", s.from)
        assertEquals("מגבת", s.bring)
    }

    @Test fun straightFromOnePlaceToTheNext() {
        val p = plan("אבא", gym, football)
        assertEquals(listOf(StepKind.DROP, StepKind.PICKUP, StepKind.EVENT), p.map { it.kind })
        assertEquals("", p[0].from)
        assertEquals("", p[1].from) // 90 minutes between: home first
        assertTrue(p[1].goes)
        assertEquals("מגרש", p[2].from) // 25 minutes between: straight there
        assertEquals("", plan("אבא", gym, football) { it != "מגרש" }[2].from) // no address: from home
    }

    @Test fun stayingInTheSamePlaceIsNotADrive() {
        val p = plan("אבא", football.copy(endMin = 990))
        assertTrue(p[0].goes)
        assertFalse(p[1].goes)
    }

    @Test fun homeOnlineOrDrivenBySomeoneElse() {
        assertFalse(plan("אבא", gym.copy(place = "בבית")).single().goes)
        assertFalse(plan("אבא", gym.copy(place = "זום")).single().goes)
        val s = plan("אבא", gym.copy(defDrop = "אמא")).single()
        assertFalse(s.goes)
        assertEquals("אמא מביא/ה", s.escort)
        assertTrue(plan("אמא", football).isEmpty())
    }

    @Test fun takingPartMyselfIsOneLine() {
        assertEquals(1, plan("אבא", football.copy(who = "אבא, נועה")).size)
    }

    @Test fun childSeesWhoBringsAndCollects() {
        val s = plan("נועה", football.copy(defPickup = "")).single()
        assertFalse(s.goes)
        assertEquals("אבא מביא/ה · עוד לא נקבע מי אוסף", s.escort)
    }

    @Test fun tasksWithAnHour() {
        val p = plan("אבא", football, tasks = listOf(PlanTask("1", "להחזיר ספר", "ספרייה", 1000, "כרטיס"), PlanTask("2", "להתקשר", "", 970)))
        val t = p.first { it.taskId == "1" }
        assertTrue(t.goes)
        assertEquals("מגרש", t.from) // the phone call in between moves nobody
        assertEquals("כרטיס", t.bring)
        assertFalse(p.first { it.taskId == "2" }.goes)
    }

    @Test fun whatIsOver() {
        val s = plan("אבא", gym).single()
        assertTrue(s.now(1100)); assertFalse(s.past(1100)); assertTrue(s.past(1140))
    }

    @Test fun schoolEquipmentOfTheDay() {
        val l = Activity(key = "l", name = "ספורט", who = "נועה", kind = SCHOOL, weekday = 2, startMin = 480, endMin = 525, note = "נעלי ספורט")
        assertEquals(mapOf("נועה" to "נעלי ספורט"), schoolGear(tuesday, listOf(l)))
        assertEquals("נעלי ספורט", dayPlan(buildDay(tuesday, listOf(l), emptyList(), members), "נועה", false, gear = schoolGear(tuesday, listOf(l))).single().bring)
    }
}
