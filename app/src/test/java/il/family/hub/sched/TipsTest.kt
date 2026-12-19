package il.family.hub.sched

import il.family.hub.data.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TipsTest {
    private val tuesday = LocalDate.of(2026, 12, 22).toEpochDay()
    private val members = listOf("אמא" to "parent", "נועה" to "child")
    private val skating = Activity(key = "k", name = "גלגיליות", who = "נועה", kind = FIXED, weekday = 2, startMin = 990, endMin = 1140)

    private fun hour(minute: Int, rain: Int = 0, code: Int = 0, feels: Double = 20.0, wind: Double = 10.0) =
        WxHour(tuesday, minute, feels, feels, rain, code, 3.0, wind)

    private fun wx(hours: List<WxHour>, day: WxDay = WxDay(tuesday, 22.0, 12.0, 22.0, 20, 4.0, 2)) =
        Wx("עיר", 0, 20.0, 2, hours, listOf(day))

    @Test fun rainAtPickupTime() {
        val b = buildDay(tuesday, listOf(skating), emptyList(), members)
        val t = tips(b, wx((0 until 24).map { hour(it * 60, rain = if (it == 19) 80 else 0) }), -1)
        val rain = t.single { it.icon == "☔" }
        assertTrue(rain.text.contains("19:00"))
        assertTrue(rain.text.contains("באיסוף"))
        assertEquals("סיכוי לגשם 80% באותה שעה", rain.why)
    }

    @Test fun nothingToSayOnANiceDay() {
        val b = buildDay(tuesday, listOf(skating), emptyList(), members)
        assertTrue(tips(b, wx((0 until 24).map { hour(it * 60) }), -1).isEmpty())
    }

    @Test fun onlineActivityNeedsNoUmbrella() {
        val zoom = skating.copy(place = "זום")
        val b = buildDay(tuesday, listOf(zoom), emptyList(), members)
        assertTrue(tips(b, wx((0 until 24).map { hour(it * 60, rain = 90, code = 63) }), -1).none { it.key.startsWith("rain") })
    }

    @Test fun heatAndPastHoursAreIgnoredLater() {
        val b = buildDay(tuesday, listOf(skating), emptyList(), members)
        val hot = WxDay(tuesday, 33.0, 24.0, 36.0, 0, 9.0, 0)
        val t = tips(b, wx((0 until 24).map { hour(it * 60, rain = if (it == 16) 90 else 0) }, hot), nowMin = 17 * 60 - 1)
        assertTrue(t.any { it.icon == "🥵" })
        assertTrue(t.none { it.icon == "☔" }) // the rain was at 16:00, already past
        assertTrue(t.none { it.icon == "🧴" }) // strong sun matters only until the afternoon
    }
}
