package il.family.hub.sched

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class ChoresTest {
    private fun day(s: String) = LocalDate.parse(s).toEpochDay()

    @Test fun oneNameIsAlwaysThatPerson() {
        assertEquals("נועה", turnOf(" נועה ", 0x7F, day("2026-12-20")))
    }

    @Test fun everyDayRotaTakesTurns() {
        val who = (0..5).map { turnOf("א,ב,ג", 0x7F, day("2026-12-20") + it) }
        assertEquals(listOf(who[0], who[1], who[2], who[0], who[1], who[2]), who)
        assertEquals(3, who.take(3).toSet().size)
    }

    @Test fun weeklyRotaMovesEachWeek() {
        // Sunday only (bit 0), two people: alternate week by week, also with 7 names (no fixed person per weekday).
        val sun = day("2026-12-20")
        assertEquals(weekdayOf(sun), 0)
        val two = (0..3).map { turnOf("א,ב", 1, sun + 7L * it) }
        assertEquals(listOf(two[0], two[1], two[0], two[1]), two)
        val seven = (0..6).map { turnOf("1,2,3,4,5,6,7", 1, sun + 7L * it) }
        assertEquals(7, seven.toSet().size)
    }

    @Test fun twoDaysAWeekCountsEachTime() {
        // Sunday and Wednesday, three people: א ב ג א ...
        val sun = day("2026-12-20")
        val seq = listOf(sun, sun + 3, sun + 7, sun + 10).map { turnOf("א,ב,ג", 1 or (1 shl 3), it) }
        assertEquals(seq[0], turnOf("א,ב,ג", 9, sun + 21 + 3 - 3 * 7 + 7 * 3 - 21)) // same day, same answer
        assertEquals(3, seq.take(3).toSet().size)
        assertEquals(seq[0], seq[3])
    }
}
