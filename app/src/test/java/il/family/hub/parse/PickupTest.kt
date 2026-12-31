package il.family.hub.parse

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickupTest {
    private val hours = "ראשון 14:00-19:00\nשני-חמישי 11:00-19:00\nשישי 10:00-13:00\nהמקום סגור במהלך החגים"
    /** 27/12/2026 is a Sunday. */
    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m)

    @Test fun openAndClosed() {
        assertEquals("פתוח עכשיו · עד 19:00", openNow(hours, at(27, 15, 6))!!.text)
        assertEquals("סגור עכשיו · נפתח היום ב-14:00", openNow(hours, at(27, 9, 0))!!.text)
        assertEquals("סגור עכשיו · נפתח מחר ב-11:00", openNow(hours, at(27, 19, 0))!!.text)
        val soon = openNow(hours, at(28, 18, 20))!!
        assertTrue(soon.open && soon.closingSoon)
        assertEquals("פתוח עכשיו · נסגר בעוד 40 דקות (19:00)", soon.text)
    }

    @Test fun weekendWaitsForSunday() {
        val s = openNow(hours, LocalDateTime.of(2027, 1, 1, 14, 0))!!
        assertFalse(s.open)
        assertEquals("סגור עכשיו · נפתח ביום ראשון ב-14:00", s.text)
    }

    @Test fun lettersAndSplitHours() {
        val s = parseHours("ימים א'-ה' 9:00-13:00, 16:00-19:00, ו' 9:00-12:00")
        assertEquals(11, s.size)
        assertEquals(OpenSpan(0, 540, 780), s.first())
        assertEquals(OpenSpan(5, 540, 720), s.last())
    }

    @Test fun noDaysNoGuess() {
        assertNull(openNow("", at(27, 12, 0)))
        assertNull(openNow("9:00-17:00", at(27, 12, 0)))
    }

    private val cheetah = "שלום ישראל ישראלי, איזה כיף :), משלוח CN100000001 (חבילה 90000001) ממתין  במדף 7001 בנקודת המסירה  " +
        "צ'יטה שופס חולון,*כיכר וויצמן* 8 חולון. לשעות פתיחה ,פרטים ואישור איסוף לחץ  https://u.example.com/abc " +
        "מומלץ לאסוף תוך 3 ימי עסקים *אין להשיב להודעה זו*"

    @Test fun cheetahMessage() {
        assertEquals("delivery", SmsParser.classify(cheetah))
        val now = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.DECEMBER, 27, 15, 0, 0) }
        val p = SmsParser.parseDelivery("ידני", cheetah, now.timeInMillis)
        assertEquals("צ'יטה", p.carrier)
        assertEquals("צ'יטה שופס חולון, כיכר וויצמן 8 חולון", p.pickupPoint)
        assertEquals("כיכר וויצמן 8 חולון", pickupAddress(p.pickupPoint!!))
        now.set(2026, java.util.Calendar.DECEMBER, 30, 23, 59, 59)
        assertEquals(now.timeInMillis, p.deadline)
        val d = SmsParser.pickupDetails(cheetah)
        assertEquals(listOf("מדף" to "7001", "חבילה" to "90000001", "משלוח" to "CN100000001"), d.numbers)
        assertEquals("", d.hours)
        assertEquals("https://u.example.com/abc", d.link)
    }

    @Test fun addressOfAPlainPoint() = assertEquals("כיכר ויצמן 3 חולון", pickupAddress("כיכר ויצמן 3 חולון"))

    private val sim = "שלום ישראל ,\nבבקשה גש/י לחנות: סלולר1 א-ה 10:00-18:30 ו' 10:00-13:00\nבכתובת: הדוגמה  16\nב: חולון\n" +
        "וקבל/י 1 כרטיסי סים. \nלאחר הקבלה נא ליצור קשר בטלפון 1-800-000-000 \nבברכה,\nמערכת 019 Mobile"

    @Test fun simCardAtAShop() {
        for (text in listOf(sim, sim.replace("\n", " "))) {
            assertEquals("delivery", SmsParser.classify(text))
            val p = SmsParser.parseDelivery("ידני", text, 1_798_400_000_000L)
            assertEquals("019 Mobile", p.carrier)
            assertEquals("סלולר1, הדוגמה 16 חולון", p.pickupPoint)
            assertEquals("הדוגמה 16 חולון", pickupAddress(p.pickupPoint!!))
            assertNull(p.code)
            assertNull(p.deadline)
            val d = SmsParser.pickupDetails(text)
            assertEquals("א-ה 10:00-18:30\nו' 10:00-13:00", d.hours)
            assertEquals("1 כרטיסי סים", d.item)
            assertEquals("1-800-000-000", d.phone)
            assertTrue(d.callAfter)
            assertEquals("סגור עכשיו · נפתח היום ב-10:00", openNow(d.hours, at(28, 8, 3))!!.text)
        }
    }

    @Test fun shopAdvertisementIsNotADelivery() {
        assertNull(SmsParser.classify("גשו לסניף הקרוב וקבלו 20% הנחה על כל החנות"))
    }

    private val post = "שלום Israel Israeli,\nמשלוח RS1000000001Y\nג 6021\nשנשלח מחו\"ל ממתין בדוגמה אחזקות (בית עסק) הדוגמה 5 חולון.\n\n" +
        "למידע נוסף:  https://sop1.example/t/AAA/ \n לתשומת לבך , ליחידות הדואר נדרש לזמן תור מראש\n" +
        "לאחר קבלת המשלוח יש ללחוץ:  https://sop1.example/t/BBB/ \nתודה, דואר ישראל"

    @Test fun israelPostAtABusiness() {
        for (text in listOf(post, post.replace("\n", " "))) {
            assertEquals("delivery", SmsParser.classify(text))
            val p = SmsParser.parseDelivery("", text, 1_798_400_000_000L)
            assertEquals("דואר ישראל", p.carrier)
            assertEquals("דוגמה אחזקות, הדוגמה 5 חולון", p.pickupPoint)
            assertEquals("הדוגמה 5 חולון", pickupAddress(p.pickupPoint!!))
            val d = SmsParser.pickupDetails(text)
            assertEquals(listOf(POST_NO to "ג 6021", "משלוח" to "RS1000000001Y"), d.numbers)
            assertEquals("מספר לאיסוף ג 6021", d.spot)
            assertEquals("https://sop1.example/t/AAA/", d.link)
            assertEquals("https://sop1.example/t/BBB/", d.receivedLink)
            assertTrue(d.bookFirst)
        }
    }

    @Test fun addressOfAPointSavedByAnOlderVersion() =
        assertEquals("הדוגמה 5 חולון", pickupAddress("דוגמה אחזקות (בית עסק) הדוגמה 5 חולון"))

    @Test fun postReminderWithAnAddressTitle() {
        val text = "להזכירך - משלוח LX100000001NL עדיין ממתין לך ביחידת הדואר הדוגמה (מרכז) (בית עסק) כתובת: הדוגמה 33 תל אביב-יפו. למידע נוסף: https://sop1.example/t/A"
        assertEquals("יחידת הדואר הדוגמה (מרכז), הדוגמה 33 תל אביב-יפו", SmsParser.parseDelivery("", text, 0L).pickupPoint)
        assertNull(SmsParser.pickupDetails(text).receivedLink)
    }

    private val epost = "שלום Israel Israeli, משלוח Epost מספר Hfd010000001 ECSA0000002 100000003 מ- אנגליה ממתין לאיסופך מנקודת החלוקה חנות: מינימרקט הדוגמה . " +
        "קוד לקבלת החבילה: 123456 לקבלת פרטי הנקודה ושעות הפעילות : http://example.com/4abcEE .  יש לשים לב להגיע בשעות הפעילות המצוינות בלינק. " +
        "מומלץ לאסוף מנקודה מנקודת חלוקה תוך 3 ימי עסקים או מלוקר תוך 72 שעות טרם המשלוח יוחזר לספק.  תודה, Epost"

    @Test fun epostAtAShop() {
        assertEquals("delivery", SmsParser.classify(epost))
        val p = SmsParser.parseDelivery("", epost, 1_798_400_000_000L)
        assertEquals("Epost", p.carrier)
        assertEquals("מינימרקט הדוגמה", p.pickupPoint)
        assertFalse(hasStreet(p.pickupPoint!!))
        assertTrue(hasStreet("דוגמה אחזקות, הדוגמה 5 חולון"))
        assertEquals("123456", p.code)
        assertTrue(p.deadline != null)
        val d = SmsParser.pickupDetails(epost)
        assertEquals(listOf("משלוח" to "Hfd010000001"), d.numbers)
        assertEquals("http://example.com/4abcEE", d.link)
        assertTrue(d.linkHasHours)
        assertEquals("", d.hours)
    }
}
