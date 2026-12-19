package il.family.hub.sched

import il.family.hub.data.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LeaveTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אבא" to "parent", "נועה" to "child")
    private val football = Activity(key = "f", name = "כדורגל", who = "נועה", kind = FIXED, weekday = 2, startMin = 960, endMin = 1050, place = "מגרש", defDrop = "אבא")

    @Test fun dropArrivesEarlyPickupOnTime() {
        val b = buildDay(tuesday, listOf(football), emptyList(), members)
        val drop = b.rides.first { !it.pickup }
        val pick = b.rides.first { it.pickup }
        val l = leaveOf(drop, 17 * 60 + 10, 6 * 60)
        assertEquals(18, l.travelMin) // rounded up
        assertEquals(960 - DROP_EARLY - 18, l.leaveMin)
        assertEquals(6, l.delayMin)
        assertEquals(1050 - 12, leaveOf(pick, 12 * 60, 0).leaveMin)
        assertTrue(leaveText(l).contains("כולל 6 עומס"))
    }

    @Test fun noDriveForOnlineOrWalking() {
        val zoom = football.copy(place = "זום")
        val alone = football.copy(defDrop = ALONE)
        assertTrue(buildDay(tuesday, listOf(zoom), emptyList(), members).rides.none { needsDrive(it) })
        assertFalse(needsDrive(buildDay(tuesday, listOf(alone), emptyList(), members).rides.first { !it.pickup }))
    }

    @Test fun readsTomTomAnswer() {
        val json = """{"formatVersion":"0.0.12","routes":[{"summary":{"lengthInMeters":9000,"travelTimeInSeconds":1100,"trafficDelayInSeconds":240,"departureTime":"2026-12-22T15:36:40+02:00","arrivalTime":"2026-12-22T15:55:00+02:00"}}]}"""
        assertEquals(1100 to 240, parseTomTom(json))
        assertEquals(null, parseTomTom("""{"error":"x"}"""))
    }
}
