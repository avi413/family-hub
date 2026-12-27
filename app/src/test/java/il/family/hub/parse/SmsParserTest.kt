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

    /** Made-up codes; the layout is a real Parcel Home message. */
    private val parcelHome = "שלום, ישראל ישראלי \nבתאריך 27/12/2026,החבילה שלך הגיעה ל-Parcel Home, נא לאסוף את החבילה תוך 2 ימי עסקים \n" +
        "קוד איסוף:5-3-1234-56 \n\u200B\n*מספר ארונית:5*\nמספר מדף:3\n מספר חבילה:1234\n קוד אימות:56\n כתובת: כיכר ויצמן 3 חולון\n" +
        " שעות פתיחה:ראשון 14:00-19:00 שני-חמישי 11:00-19:00 שישי 10:00-13:00 המקום סגור במהלך החגים\n משלוח מספר:DSVPH000000001\n" +
        " תודה על התמיכה,Parcel Home\n אין להשיב להודעה זו."

    private fun at(d: Int, h: Int, min: Int, s: Int) = java.util.Calendar.getInstance().apply {
        clear(); set(2026, java.util.Calendar.DECEMBER, d, h, min, s)
    }.timeInMillis

    @Test
    fun parcel_home_address_code_and_business_days() {
        for (text in listOf(parcelHome, parcelHome.replace("\n", " "))) {
            assertEquals("delivery", SmsParser.classify(text))
            val p = SmsParser.parseDelivery("ידני", text, at(27, 14, 0, 0))
            assertEquals("Parcel Home", p.carrier)
            assertEquals("כיכר ויצמן 3 חולון", p.pickupPoint)
            assertEquals("5-3-1234-56", p.code)
            assertEquals(at(29, 23, 59, 59), p.deadline)
        }
    }

    @Test
    fun parcel_home_locker_shelf_and_hours() {
        for (text in listOf(parcelHome, parcelHome.replace("\n", " "))) {
            val d = SmsParser.pickupDetails(text, "5-3-1234-56")
            assertEquals(
                listOf("ארונית" to "5", "מדף" to "3", "חבילה" to "1234", "קוד אימות" to "56", "משלוח" to "DSVPH000000001"), d.numbers
            )
            assertEquals("ארונית 5, מדף 3", d.spot)
            assertEquals("ראשון 14:00-19:00\nשני-חמישי 11:00-19:00\nשישי 10:00-13:00\nהמקום סגור במהלך החגים", d.hours)
        }
    }

    @Test
    fun a_message_without_details_has_none() {
        val d = SmsParser.pickupDetails("החבילה שלך ממתינה לאיסוף בסופר דוד. קוד איסוף 482913. יש לאסוף תוך 5 ימים", "482913")
        assertTrue(d.numbers.isEmpty())
        assertEquals("", d.hours)
    }

    @Test
    fun business_days_skip_the_weekend() {
        val p = SmsParser.parseDelivery("ידני", parcelHome, at(24, 14, 0, 0))
        assertEquals(at(28, 23, 59, 59), p.deadline)
    }

    @Test
    fun unrelated_text_is_ignored() {
        assertNull(SmsParser.classify("היי, מה נשמע? נתראה בערב"))
    }

    @Test
    fun hash_ignores_whitespace_differences() {
        assertEquals(SmsParser.hash("a  b\n c"), SmsParser.hash(" a b c "))
    }

    @Test
    fun paisplus_sms_is_parsed() {
        val text = "תודה על רכישתך באתר ההטבות פיס פלוס. הקוד למימוש ההטבה תו קנייה בשווי 300 ₪ לרשת חנויות מיננה MINENE הינו:\n1667979096237\nעל מנת לממש את ההטבה יש להציג את הקוד בבית העסק.תוקף למימוש ההטבה: 17-12-2031 בכפוף לתנאי הרכישה"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("Paisplus", text, now)
        assertEquals("מיננה MINENE", p.store)
        assertEquals(300.0, p.amount!!, 0.001)
        assertEquals("1667979096237", p.code)
        assertNotNull(p.expiry)
    }

    @Test
    fun paisplus_email_confirmation_is_ignored() {
        val text = "תודה על רכישתך במועדון ההטבות Pais Plus מספר קבלה: 84700310 תו קנייה בשווי 300 ₪ לרשת חנויות מיננה MINENE בסיום הרכישה יתקבל קוד בטלפון הנייד"
        assertNull(SmsParser.classify(text))
    }

    @Test
    fun israel_post_email_is_a_delivery() {
        val text = "Israel Post\nהודעה על משלוח שמספרו LS253495635CH\nשלום AVI DALAL, משלוח LS253495635CH שנשלח מ-Nextm ממתין בביט אחזקות (בית עסק) ראש פינה 5 חולון. למידע נוסף: לחץ כאן"
        assertEquals("delivery", SmsParser.classify(text))
        val p = SmsParser.parseDelivery("Israel Post", text, now)
        assertEquals("דואר ישראל".lowercase(), "דואר ישראל")
        assertEquals("LS253495635CH", p.code)
        assertTrue(p.pickupPoint!!.contains("ביט אחזקות"))
    }

    @Test
    fun next_notice_without_details_is_ignored() {
        assertNull(SmsParser.classify("Your order is ready for pickup. Your items arrived at your local post office. Israel Post will notify you of the collection details."))
    }

    @Test
    fun whatsapp_export_is_split_into_messages() {
        val chat = "17/12/2026, 14:59 - אבי: קופון שופרסל 200 ₪ קוד: AB12-CD34\nבתוקף עד 31/03/2027\n17/12/2026, 15:01 - רחל: תודה"
        val msgs = il.family.hub.parse.ChatImport.parse(chat)
        assertEquals(2, msgs.size)
        assertEquals("אבי", msgs[0].sender)
        assertTrue(msgs[0].text.contains("בתוקף עד"))
    }

    @Test
    fun brand_after_beit_prefix() {
        val text = "הקוד למימוש ההטבה תו קנייה בשווי 200 ₪ לרכישת צעצועים ברשת חנויות מיננה MINENE הינו: 1667963098343 תוקף למימוש ההטבה: 17-12-2031"
        val p = SmsParser.parseCoupon("Paisplus", text, now)
        assertEquals("מיננה MINENE", p.store)
        assertEquals("1667963098343", p.code)
        assertEquals(200.0, p.amount!!, 0.001)
    }

    @Test
    fun voucher_mentioning_pickup_is_still_a_coupon() {
        val text = "איזה כיף שרכשת הטבה בלאומי בונוס. הקוד למימוש ההטבה שובר בשווי 100 ₪ לרשת אצה הינו: 167112865-2965. על מנת לממש את ההטבה באיסוף עצמי/ישיבה במסעדה יש להציג את הקוד בבית העסק. למימוש במשלוח יש להתקשר. תוקף למימוש ההטבה: 28-11-2031"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("בובה", text, now)
        assertEquals("אצה", p.store)
        assertEquals("167112865-2965", p.code)
        assertEquals(100.0, p.amount!!, 0.001)
    }

    @Test
    fun message_with_three_codes_becomes_three_vouchers() {
        val text = "תודה על רכישתך באתר ההטבות פיס פלוס.\nהקוד למימוש ההטבה תו קנייה בשווי 100 ₪ לאתר הסחר TERMINAL X הינו: 888805396777,\n 888839955698,\n 888870987532\nיש להזין את הקוד שהתקבל באתר.\nתוקף למימוש ההטבה: 26-11-2031.\nבכפוף לתקנון האתר."
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals(listOf("888805396777", "888839955698", "888870987532"), p.codes)
        assertEquals(100.0, p.amount!!, 0.001)
        assertEquals("TERMINAL X", p.store)
        assertNotNull(p.expiry)
    }

    @Test
    fun empty_list_items_are_skipped() {
        val text = "הקוד למימוש ההטבה תו קניה בשווי 100 ₪ למימוש באתר אושי אושי הינו: ,\n ,\n DV347894909,\n DV347894848\nעל מנת לממש את ההטבה יש להיכנס לאתר.\nתוקף למימוש ההטבה: 27-08-2031."
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals(listOf("DV347894909", "DV347894848"), p.codes)
        assertEquals("אושי אושי", p.store)
        assertNotNull(p.expiry)
    }

    @Test
    fun love_card_with_balance() {
        val text = "Love card 1423224786323 יתרה 25 שח"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals("Love Card", p.store)
        assertEquals("1423224786323", p.code)
        assertEquals(25.0, p.amount!!, 0.001)
    }

    @Test
    fun card_voucher_with_expiry_and_cvv() {
        val text = "איזה כיף שרכשת הטבה בלאומי בונוס.\nהקוד למימוש ההטבה תו קנייה בשווי 200 ₪ לרשת חנויות FEMINA הינו: \n9376-7601-9067-8454\nתוקף:  11/31\nקוד אימות (CVV):  552\nיש להקליד במסופון האשראי בבית העסק את הקוד."
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals("FEMINA", p.store)
        assertEquals(listOf("9376-7601-9067-8454"), p.codes)
        assertEquals(200.0, p.amount!!, 0.001)
        assertNotNull(p.expiry)
        assertEquals("תוקף 11/31 · CVV 552", p.note)
    }

    @Test
    fun item_voucher_without_amount() {
        val text = "איזה כיף שרכשת הטבה בלאומי בונוס.\nהקוד למימוש ההטבה  \nמשקה ברשת LARGE - REBAR  \n הינו 162500485-8790\nעל מנת לממש את ההטבה יש להציג את הקוד בבית העסק.\nתוקף למימוש: 31-12-2027.\n בכפוף לתקנון התוכנית ופרטי ההטבה"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals("LARGE - REBAR", p.store)
        assertEquals(listOf("162500485-8790"), p.codes)
        assertEquals(null, p.amount)
        assertNotNull(p.expiry)
    }

    @Test
    fun gift_from_employer_with_link() {
        val text = "אנו שמחים להעניק לך במתנה\nרומיאו ויוליה\nקוד השובר is9-842452\nבתוקף עד - 11/10/2028\nבמיוחד בשבילך,\nDeloitte\n\nלצפייה בשובר לחץ כאן\nhttps://happygift.co.il/#/landingPage?codeId=abc"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals("רומיאו ויוליה", p.store)
        assertEquals(listOf("is9-842452"), p.codes)
        assertEquals("מתנה מ-Deloitte", p.note)
        assertNotNull(p.expiry)
    }

    @Test
    fun post_reminder_waiting_at_unit() {
        val text = "להזכירך - משלוח LX117716163NL עדיין ממתין לך ביחידת הדואר הקולה (שוסטר) (בית עסק) כתובת: אבא אחימאיר 33 תל אביב-יפו. למידע נוסף: https://sop1.biz/t/BvadW34m לתשומת ליבך, ליחידות הדואר נדרש לזמן תור מראש לאחר קבלת המשלוח יש ללחוץ https://sop1.biz/t/hS2M1Wh0 תודה, דואר ישראל"
        assertEquals("delivery", SmsParser.classify(text))
    }

    @Test
    fun good_pharm_voucher_relative_expiry() {
        val text = "קיבלת שובר כספי לרשת GOOD PHARM בשווי 100 ₪\nהקוד שלך:\n146113495-7224\n\n\nקוד השובר ישלח למייל ובסמס לנייד\nכולל כפל מבצעים והנחות סוף שנה אינו ניתן למימוש בחנויות עודפים\nניתן לממש קוד אחד בעסקה לאתר https://goodpharm.co.il/allstores\nתוקף השובר: 5 שנים"
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals("GOOD PHARM", p.store)
        assertEquals(listOf("146113495-7224"), p.codes)
        assertEquals(100.0, p.amount!!, 0.01)
        assertNotNull(p.expiry)
        assert(p.expiry!! > now + 4 * 365 * 86_400_000L)
    }

    @Test
    fun repeated_sentence_two_vouchers() {
        val text = "איזה כיף שרכשת הטבה בלאומי בונוס.\nהקוד למימוש ההטבה\nמשקה ברשת LARGE - REBAR\nהינו 160572390-7213\nהקוד למימוש ההטבה\nמשקה ברשת LARGE - REBAR\nהינו 160572391-6271\nעל מנת לממש את ההטבה יש להציג את הקוד בבית העסק.\nתוקף למימוש: 31-12-2027.\nבכפוף לתקנון התוכנית ופרטי ההטבה"
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals(listOf("160572390-7213", "160572391-6271"), p.codes)
        assertEquals("LARGE - REBAR", p.store)
        assertNotNull(p.expiry)
    }

    @Test
    fun whatsapp_copy_with_direction_marks() {
        val text = "\u200Fקיבלת שובר כספי לרשת GOOD PHARM בשווי 100 ₪\n\u200Fהקוד שלך:\n\u200E146113495\u20117224\u200E\n\n\nקוד השובר ישלח למייל ובסמס לנייד\nתוקף השובר: 5 שנים"
        val p = SmsParser.parseCoupon("", text, now)
        assertEquals(listOf("146113495-7224"), p.codes)
        assertEquals("GOOD PHARM", p.store)
    }

    @Test
    fun long_number_keeps_its_suffix() {
        val p = SmsParser.parseCoupon("", "שובר מתנה בשווי 50 ₪ לרשת כלשהי\n146113495-7224\nבתוקף עד 01/01/2030", now)
        assertEquals("146113495-7224", p.code)
    }

    @Test
    fun dream_card_plural_codes_pasted_by_hand() {
        val text = "איזה כיף שרכשת הטבה בלאומי בונוס.\nהקודים למימוש ההטבה תו קנייה בשווי 200 ש\"ח - DREAM CARD הינם:\n8765780036963848\n8765800381456439\nלברקודים לסריקה לחץ כאן https://barcodes.dolcemaster.co.il/v1/bsv/token/abc\nכדי לממש את ההטבה יש להציג את הקוד בבית העסק.תוקף למימוש ההטבה: 08-11-2031 בכפוף לתקנון התוכנית ופרטי ההטבה."
        val p = SmsParser.parseCoupon("ידני", text, now)
        assertEquals(listOf("8765780036963848", "8765800381456439"), p.codes)
        assertEquals("DREAM CARD", p.store)
        assertEquals(200.0, p.amount!!, 0.01)
        assertNotNull(p.expiry)
    }

    @Test
    fun store_after_hachanuyot() {
        val p = SmsParser.parseCoupon("ידני", "הקוד למימוש ההטבה תו קנייה בשווי 20 ₪ ברשת החנויות Toys R Us הינו: 123456789", now)
        assertEquals("Toys R Us", p.store)
    }

    @Test
    fun advertisement_is_not_a_voucher() {
        val ad = "🛒 שוברים שיאים במבצעים\n🔴 2.90 ₪- מגוון פסטות 500 ג'\nבתוקף עד 1.1.27 או עד גמר המלאי. " +
            "להסרה שלחו 'הסר' ל- 050-0000000"
        assertNull(SmsParser.classify(ad))
    }

    @Test
    fun voucher_with_unsubscribe_line_is_still_a_voucher() {
        val text = "שופרסל: קיבלת שובר בסך 100 ₪. קוד שובר: AB12-CD34. בתוקף עד 31/03/2027. להסרה השב הסר"
        assertEquals("coupon", SmsParser.classify(text))
    }

    @Test
    fun balance_reminder_without_a_code_is_kept() {
        val text = "היי, רצינו להזכיר שיש לך כרטיס מתנה \"Swish Premium (Rainbow)\" המסתיים בספרות 2860, עם יתרה למימוש בסכום 460.00 ש\"ח.\n" +
            "התאריך האחרון למימוש הוא 03/08/2032.\nלפרטים נוספים יש להיכנס לאתר Swish https://www.swish.co.il/home/my-gifts\nצוות Swish.\n" +
            "*הודעה זו היא הודעת שירות, על פי המידע המצוי ברשותנו וכמחויב בתקנות לחוק אמצעי תשלום."
        assertEquals("coupon", SmsParser.classify(text))
        val p = SmsParser.parseCoupon("שיתוף", text, now)
        assertEquals("swish", p.store.lowercase())
        assertEquals(460.0, p.amount!!, 0.001)
        assertNotNull(p.expiry)
        assertTrue(p.note.contains("2860"))
    }
}

class PaisPlusPasteTest {
    private val now = 1_800_000_000_000L
    private val papa = "תודה על רכישתך באתר ההטבות פיס פלוס.\nהקוד למימוש ההטבה פאפא ג'ונס - 2 פיצות משפחתיות + 2 תוספות + מנה נלוות הינו: \n111111111-2222,\n333333333-4444.\nעל מנת לממש את ההטבה יש להזין את הקוד באתר.\nתוקף למימוש ההטבה: 22-12-2028.\nבכפוף לתקנון האתר ולתנאי ההטבה."
    private val minene = "תודה על רכישתך באתר ההטבות פיס פלוס. הקודים למימוש ההטבה תו קנייה בשווי 100 ₪ לרשת חנויות מיננה MINENE הינם: \n5550000000001\n5550000000002\nעל מנת לממש את ההטבה יש להציג את הקוד בבית העסק.תוקף למימוש ההטבה: 22-12-2031 בכפוף לתנאי הרכישה."

    @org.junit.Test fun codeEndingWithAPeriodIsKept() {
        val p = SmsParser.parseCoupon("פיס פלוס", papa, now)
        org.junit.Assert.assertEquals(listOf("111111111-2222", "333333333-4444"), p.codes)
    }
    @org.junit.Test fun businessBeforeTheDashIsTheStore() {
        org.junit.Assert.assertEquals("פאפא ג'ונס", SmsParser.parseCoupon("פיס פלוס", papa, now).store)
    }
    @org.junit.Test fun twoMessagesPastedTogetherAreSplit() {
        val parts = SmsParser.splitMessages(papa + "\n\nוגם " + minene)
        org.junit.Assert.assertEquals(2, parts.size)
        val m = SmsParser.parseCoupon("ידני", parts[1], now)
        org.junit.Assert.assertEquals(listOf("5550000000001", "5550000000002"), m.codes)
        org.junit.Assert.assertEquals(100.0, m.amount!!, 0.0)
    }
    @org.junit.Test fun oneMessageIsNotSplit() = org.junit.Assert.assertEquals(1, SmsParser.splitMessages(papa).size)
}
