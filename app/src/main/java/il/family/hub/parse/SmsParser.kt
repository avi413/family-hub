package il.family.hub.parse

import java.security.MessageDigest
import java.util.Calendar

data class CouponParse(val store: String, val code: String?, val amount: Double?, val expiry: Long?)
data class DeliveryParse(val carrier: String, val pickupPoint: String?, val code: String?, val deadline: Long?)

/** Pure-Kotlin parsing of Hebrew/English SMS texts. No Android dependencies, so it is unit-testable. */
object SmsParser {
    private const val DAY = 86_400_000L

    private val strongDelivery = listOf(
        "חבילה", "חבילתך", "איסוף", "לוקר", "פיקאפ", "ממתינה לך",
        "parcel", "package", "locker", "pickup", "pick-up", "pick up", "ממתין ב", "ממתין לאיסוף"
    )
    /** Texts that merely confirm a purchase or announce a later notice; the actionable SMS arrives separately. */
    private val notActionable = listOf(
        "יתקבל קוד", "מספר קבלה", "will notify you", "יעדכן אותך", "order confirmation"
    )
    private val weakDelivery = listOf("משלוח", "delivery", "שליח")
    private val strongCoupon = listOf(
        "קופון", "שובר", "גיפט", "כרטיס מתנה", "תו קנייה", "תו הקנייה", "תו קניה",
        "voucher", "gift card", "coupon", "הטבה", "בשווי"
    )

    private val knownNames = listOf(
        "שופרסל", "רמי לוי", "ויקטורי", "יוחננוף", "סופר-פארם", "סופר פארם", "super-pharm", "קסטרו", "פוקס",
        "זארה", "zara", "h&m", "איקאה", "ikea", "buyme", "ביי מי", "דרים קארד", "תו הזהב", "נופשונית",
        "דואר ישראל", "צ'יטה", "cheetah", "hfd", "בוקסיט", "boxit", "dhl", "fedex", "aliexpress",
        "amazon", "iherb", "temu", "shein", "שיין", "wolt", "וולט", "מקדונלדס", "ארומה", "קפה גרג", "גולברי",
        "עזריאלי", "הום סנטר", "טרמינל x", "אופיס דיפו", "סטימצקי", "צומת ספרים"
    )

    private val amountAfter = Regex("""(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:₪|ש"ח|ש״ח|שח|שקלים|שקל|NIS)""", RegexOption.IGNORE_CASE)
    private val amountBefore = Regex("""₪\s*(\d{1,5}(?:[.,]\d{1,2})?)""")
    private val codeRe = Regex(
        """(?:קוד|code|מספר\s*(?:שובר|כרטיס|קופון|הזמנה|משלוח)|pin)[^A-Za-z0-9\n]{0,15}([A-Za-z0-9][A-Za-z0-9\-]{3,23})""",
        RegexOption.IGNORE_CASE
    )
    private val afterIsRe = Regex("""(?:הינו|הוא|is)\s*[:：]?\s*([A-Za-z0-9][A-Za-z0-9\-]{5,29})""", RegexOption.IGNORE_CASE)
    private val trackingRe = Regex("""\b[A-Z]{2}\d{9}[A-Z]{2}\b""")
    private val brandRe = Regex("""[לב]רשת(?:\s+חנויות)?\s+(.{2,40}?)\s+(?:הינו|הוא)""")
    private val longNumberRe = Regex("""\b(?!0)\d{8,20}\b""")
    private val expiryRe = Regex(
        """(?:תוקף|(?<![א-ת])עד(?![א-ת])|valid|expires?)[^0-9]{0,30}(\d{1,2})[/.\-](\d{1,2})(?:[/.\-](\d{2,4}))?""",
        RegexOption.IGNORE_CASE
    )
    private val withinDaysRe = Regex("""(?:תוך|within)\s*(\d{1,3})\s*(?:ימים|יום|days?)""", RegexOption.IGNORE_CASE)
    private val pointRe = Regex(
        """(?:נקודת איסוף|נקודת החלוקה|לאיסוף (?:ב|מ)|(?:ממתין|ממתינה) (?:לך )?ב|pickup point|locker)[\s:\-]*([^\n.,]{3,40})""",
        RegexOption.IGNORE_CASE
    )

    /** Returns "coupon", "delivery", or null when the text looks like neither. */
    fun classify(text: String): String? {
        val t = text.lowercase()
        if (notActionable.any { t.contains(it) }) return null
        val d = strongDelivery.count { t.contains(it) } + 0.5 * weakDelivery.count { t.contains(it) }
        val c = strongCoupon.count { t.contains(it) }.toDouble()
        if (d < 1.0 && c < 1.0) return null
        return when {
            d > c -> "delivery"
            c > d -> "coupon"
            else -> if (t.contains("איסוף")) "delivery" else "coupon"
        }
    }

    fun hash(body: String): String {
        val normalized = body.trim().replace(Regex("\\s+"), " ")
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun parseCoupon(sender: String, text: String, now: Long): CouponParse {
        val amount = (amountAfter.find(text)?.groupValues?.get(1) ?: amountBefore.find(text)?.groupValues?.get(1))
            ?.replace(',', '.')?.toDoubleOrNull()
        return CouponParse(
            store = detectName(sender, text),
            code = findCode(text),
            amount = amount,
            expiry = findExpiry(text, now)
        )
    }

    fun parseDelivery(sender: String, text: String, now: Long): DeliveryParse {
        val point = pointRe.find(text)?.groupValues?.get(1)
            ?.replace(Regex("""^\s*נקודת איסוף[\s:\-]*"""), "")
            ?.trim()
            ?.takeIf { it.length >= 3 }
        val deadline = findExpiry(text, now)
            ?: withinDaysRe.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { now + it * DAY }
        return DeliveryParse(
            carrier = detectName(sender, text),
            pickupPoint = point,
            code = findCode(text),
            deadline = deadline
        )
    }

    private fun detectName(sender: String, text: String): String {
        brandRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val t = text.lowercase()
        knownNames.firstOrNull { t.contains(it.lowercase()) }?.let { return it }
        if (sender.any { it.isLetter() }) return sender.trim()
        val prefix = text.substringBefore(':', "").trim()
        if (prefix.length in 2..25 && !prefix.contains('\n')) return prefix
        return "לא זוהה"
    }

    private fun findCode(text: String): String? =
        afterIsRe.find(text)?.groupValues?.get(1)?.takeIf { c -> c.any { it.isDigit() } }
            ?: trackingRe.find(text)?.value
            ?: codeRe.find(text)?.groupValues?.get(1)
            ?: longNumberRe.find(text)?.value

    private fun findExpiry(text: String, now: Long): Long? {
        val m = expiryRe.find(text) ?: return null
        val d = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val y = m.groupValues[3].toIntOrNull()
        return toMillis(d, mo, y, now)
    }

    private fun toMillis(d: Int, m: Int, y: Int?, now: Long): Long? {
        if (m !in 1..12 || d !in 1..31) return null
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        var year = y ?: cal.get(Calendar.YEAR)
        if (year < 100) year += 2000
        cal.clear()
        cal.set(year, m - 1, d, 23, 59, 59)
        var t = cal.timeInMillis
        if (y == null && t < now - 30 * DAY) {
            cal.set(Calendar.YEAR, year + 1)
            t = cal.timeInMillis
        }
        return t
    }
}
