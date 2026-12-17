package il.family.hub.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsParserTest {
    private val now = 1_800_000_000_000L // fixed point in time

    @Test
    fun coupon_is_classified_and_parsed() {
        val text = "שופרסל: קיבלת שובר דיגיטלי בסך 200 ₪. קוד שובר: AB12-CD34-EF56. בתוקף עד 31/03/2027"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("Shufersal", text, now)
        assertEquals("שופרסל", p.store)
        assertEquals(200.0, p.amount!!, 0.001)
        assertEquals("AB12-CD34-EF56", p.code)
        assertNotNull(p.expiry)
    }

    @Test
    fun delivery_is_classified_and_parsed() {
        val text = "החבילה שלך מ-AliExpress ממתינה לאיסוף בנקודת איסוף: סופר דוד, הרצל 5. קוד איסוף 482913. יש לאסוף תוך 5 ימים"
        assertEquals("delivery", SmsParser.classify(text))
        val p = SmsParser.parseDelivery("0501234567", text, now)
        assertEquals("482913", p.code)
        assertTrue(p.pickupPoint!!.contains("סופר דוד"))
        assertEquals(now + 5 * 86_400_000L, p.deadline)
    }

    @Test
    fun unrelated_text_is_ignored() {
        assertNull(SmsParser.classify("היי, מה נשמע? נתראה בערב"))
    }

    @Test
    fun hash_ignores_whitespace_differences() {
        assertEquals(SmsParser.hash("a  b\n c"), SmsParser.hash(" a b c "))
    }
}
