package il.family.hub.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AiParseTest {
    private val msg = "איזה כיף שרכשת הטבה בלאומי בונוס.\nהקודים למימוש ההטבה תו קנייה בשווי 200 ש\"ח - DREAM CARD הינם:\n\u200E8765780036963848\n8765800381456439\nתוקף למימוש ההטבה: 08-11-2031"

    @Test
    fun keeps_values_that_are_in_the_message() {
        val r = parseAiRead(
            """{"kind":"voucher","store":"DREAM CARD","codes":["8765780036963848","8765800381456439"],"amount":200,"validUntil":"08/11/2031"}""",
            msg
        )
        assertEquals("voucher", r.kind)
        assertEquals("DREAM CARD", r.store)
        assertEquals(listOf("8765780036963848", "8765800381456439"), r.codes)
        assertEquals(200.0, r.amount!!, 0.01)
        assertNotNull(r.expiry)
    }

    @Test
    fun drops_invented_values() {
        val r = parseAiRead(
            """```json
{"kind":"voucher","store":"X","codes":["1111222233334444","8765780036963848"],"amount":350,"validUntil":"01/01/2040"}
```""",
            msg
        )
        assertEquals(listOf("8765780036963848"), r.codes)
        assertNull(r.amount)
        assertNull(r.expiry)
    }
}
