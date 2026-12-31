package il.family.hub.parse

import java.security.MessageDigest
import java.util.Calendar

data class CouponParse(val store: String, val code: String?, val amount: Double?, val expiry: Long?, val codes: List<String> = listOfNotNull(code), val note: String = "")
data class DeliveryParse(val carrier: String, val pickupPoint: String?, val code: String?, val deadline: Long?)

/** What the clerk or the locker asks for: numbers (label to value) in the order of the message, the opening hours, and a link. */
data class PickupDetails(val numbers: List<Pair<String, String>>, val hours: String, val link: String? = null,
    /** What to collect ("1 כרטיסי סים") and a number to call, when the message says so. */
    val item: String = "", val phone: String? = null, val callAfter: Boolean = false,
    /** The link to press after collecting, and whether the message says to book a turn at a post office first. */
    val receivedLink: String? = null, val bookFirst: Boolean = false,
    /** The message says that [link] shows the opening hours. */
    val linkHasHours: Boolean = false
) {
    /** "ארונית 4, מדף 2": where the parcel lies, for a notification. */
    val spot: String get() = numbers.filter { it.first in SPOTS }.joinToString(", ") { "${it.first} ${it.second}" }
}

/** Numbers that say where the parcel lies: shown large. [POST_NO] is Israel Post's "ג 6021", written with no title. */
const val POST_NO = "מספר לאיסוף"
val SPOTS = setOf("ארונית", "מדף", POST_NO)

/** Pure-Kotlin parsing of Hebrew/English SMS texts. No Android dependencies, so it is unit-testable. */
object SmsParser {
    private const val DAY = 86_400_000L

    private val strongDelivery = listOf(
        "חבילה", "חבילתך", "איסוף", "לוקר", "פיקאפ", "ממתינה לך",
        "parcel", "package", "locker", "pickup", "pick-up", "pick up", "ממתין ב", "ממתין לאיסוף", "לאיסופ",
        "ממתין לך", "ממתין עבורך", "ביחידת הדואר", "יחידת הדואר"
    )
    /** Texts that merely confirm a purchase or announce a later notice; the actionable SMS arrives separately. */
    private val notActionable = listOf(
        "יתקבל קוד", "מספר קבלה", "will notify you", "יעדכן אותך", "order confirmation"
    )
    // Marketing messages (sales, "שוברים שיאים במבצעים") mention vouchers without being one: by law they carry an
    // unsubscribe line, and sales say "while stocks last". A real voucher has a code, so a code keeps it.
    private val adMarks = listOf("להסרה", "'הסר'", "\"הסר\"", "הסר ל", "השב הסר", "עד גמר המלאי", "גמר מלאי", "להפסקת קבלת")
    private val codeMarks = listOf("קוד שובר", "קוד קופון", "קוד הטבה", "מספר שובר", "קוד:", "קוד מימוש", "code")

    /** An advertisement (has the marks of one and no voucher code). */
    fun isAd(text: String): Boolean {
        val t = text.lowercase()
        return adMarks.any { t.contains(it) } && codeMarks.none { t.contains(it) }
    }

    private val weakDelivery = listOf("משלוח", "delivery", "שליח")
    private val strongCoupon = listOf(
        "קופון", "שובר", "גיפט", "כרטיס מתנה", "תו קנייה", "תו הקנייה", "תו קניה",
        "voucher", "gift card", "coupon", "הטבה", "בשווי", "love card", "lovecard"
    )

    private val knownNames = listOf(
        "שופרסל", "רמי לוי", "ויקטורי", "יוחננוף", "סופר-פארם", "סופר פארם", "super-pharm", "קסטרו", "פוקס",
        "זארה", "zara", "h&m", "איקאה", "ikea", "buyme", "ביי מי", "דרים קארד", "תו הזהב", "נופשונית",
        "דואר ישראל", "צ'יטה", "cheetah", "Epost", "HFD", "בוקסיט", "boxit", "dhl", "fedex", "aliexpress",
        "amazon", "iherb", "temu", "shein", "שיין", "wolt", "וולט", "מקדונלדס", "ארומה", "קפה גרג", "גולברי",
        "עזריאלי", "הום סנטר", "טרמינל x", "terminal x", "אושי אושי", "Love Card", "good pharm", "גוד פארם", "אופיס דיפו", "פאפא ג'ונס", "papa john", "סטימצקי", "צומת ספרים", "Swish", "סוויש", "Parcel Home", "019 Mobile"
    )

    private val amountAfter = Regex("""(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:₪|ש"ח|ש״ח|שח|שקלים|שקל|NIS)""", RegexOption.IGNORE_CASE)
    private val amountBefore = Regex("""₪\s*(\d{1,5}(?:[.,]\d{1,2})?)""")
    private val codeRe = Regex(
        """(?:קוד|code|מספר\s*(?:שובר|כרטיס|קופון|הזמנה|משלוח)|pin)[^A-Za-z0-9\n]{0,15}([A-Za-z0-9][A-Za-z0-9\-]{3,23})""",
        RegexOption.IGNORE_CASE
    )
    // English "is" only as a word of its own: in "השובר is9-842452" the "is" belongs to the code.
    private val afterIsRe = Regex("""(?:הינו|הינם|הוא|\bis(?=[\s:：]))\s*[:：]?\s*([A-Za-z0-9][A-Za-z0-9\-]{5,29})""", RegexOption.IGNORE_CASE)
    private val giftRe = Regex("""להעניק לך במתנה\s+([^\n]{2,60})""")
    private val giftFromRe = Regex("""בשבילך[,:]?\s*\n\s*([^\n]{2,40})""")
    private val trackingRe = Regex("""\b[A-Z]{2}\d{9}[A-Z]{2}\b""")
    private val brandRe = Regex("""(?:[לב]רשת(?:\s+ה?חנויות)?|[בל]אתר(?:\s+הסחר)?)\s+(.{2,40}?)\s+(?:הינו|הינם|הוא|בשווי|בסך)""")
    private val brandDashRe = Regex("""(?:בשווי|בסך)\s*\d[\d,.]*\s*(?:₪|ש"ח|ש״ח|שח)?\s*-\s*([^\n:]{2,40}?)\s+(?:הינו|הינם|הוא)""")
    /** "הקוד למימוש ההטבה פאפא ג'ונס - 2 פיצות הינו": the business is the words before the dash. */
    private val benefitRe = Regex("""למימוש ההטבה\s+([^\n\d₪:]{2,30}?)\s+-\s+\S""")
    private val longNumberRe = Regex("""\b(?!0)\d{8,20}(?:-\d{2,8})?\b""")

    /**
     * Text copied from WhatsApp or an RTL app often carries invisible direction marks around numbers, and dashes
     * that are not the plain "-". Both would cut a code like 146113495-7224 short, so they are cleaned first.
     */
    fun norm(text: String): String = text
        .replace(Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF\u200B\u061C]"), "")
        .replace(Regex("[\u2010-\u2015\u2212\uFE63\uFF0D]"), "-")
        .replace('\u00A0', ' ')
    private val expiryRe = Regex(
        """(?:תוקף|(?<![א-ת])עד(?![א-ת])|אחרון למימוש|valid|expires?)[^0-9]{0,30}(\d{1,2})[/.\-](\d{1,2})(?:[/.\-](\d{2,4}))?""",
        RegexOption.IGNORE_CASE
    )
    private val withinDaysRe = Regex("""(?:תוך|within)\s*(\d{1,3})\s*(?:ימים|יום|days?)""", RegexOption.IGNORE_CASE)
    private val pointRe = Regex(
        """(?:נקודת איסוף|נקודת החלוקה|לאיסוף (?:ב|מ)|(?:ממתין|ממתינה) (?:לך )?ב|pickup point|locker)[\s:\-]*([^\n.,]{3,40})""",
        RegexOption.IGNORE_CASE
    )

    /** "כתובת: כיכר ויצמן 3 חולון" on a line of its own, or up to the opening hours when the message came as one line. */
    private val addressRe = Regex(
        """(?<![א-ת])ב?כתובת(?:\s+(?:הנקודה|נקודת האיסוף|האיסוף|לאיסוף|החנות))?[ *]*:[ *]*([^\n]{3,80}?)[ *.,]*(?=\n|$|שעות|טלפון|משלוח מספר|https?:)"""
    )
    /** "בנקודת המסירה צ'יטה שופס חולון,*כיכר וויצמן* 8 חולון. לשעות פתיחה": the shop's name and its address. */
    private val handoverRe = Regex("""נקודת ה?מסירה[\s:\-]+([^\n]{3,100}?)[ *.,]*(?=\n|$|\.\s|לשעות|שעות|https?:)""")
    /** Israel Post: "ממתין בביט אחזקות (בית עסק) ראש פינה 5 חולון", sometimes with "כתובת:" before the street. */
    private val businessRe = Regex(
        """(?:ממתין|ממתינה)(?:\s+(?:לך|עבורך))?\s+ב([^\n]{2,60}?)\s*\(בית עסק\)[\s,]*(?:כתובת\s*:?\s*)?([^\n.]{3,60}?)\s*(?=[.\n]|למידע|https?:|$)"""
    )
    private val receivedLinkRe = Regex("""(?:לאחר|אחרי)\s+(?:קבלת|איסוף)\s+(?:המשלוח|החבילה)[^\n]{0,30}?(https?://[^\s*]+)""")
    /** "גש/י לחנות: <shop> א-ה 10:00-18:30 … בכתובת: <street> ב: <town> וקבל/י <item>": a parcel without the word parcel. */
    private val shopInviteRe = Regex("""(?:גש|גשי|גשו|לגשת)(?:/י)?\s+ל(?:חנות|סניף|נקוד)""")
    private const val DAY_WORD = """(?:[א-ו]['׳]?(?![א-ת])|ראשון|שני|שלישי|רביעי|חמישי|שישי)"""
    private const val SPAN = """\d{1,2}:\d{2}\s*-\s*\d{1,2}:\d{2}"""
    private val shopRe = Regex("""ל(?:חנות|סניף)\s*:\s*([^\n]{2,60}?)[ ,]*(?=\s(?:ימים\s+)?$DAY_WORD\s*(?:-|\d)|\d{1,2}:\d{2}|בכתובת|\n|$)""")
    private val shopAddressRe = Regex("""בכתובת\s*:\s*([^\n]{3,60}?)\s+ב\s*:\s*([א-ת][א-ת '"׳״\-]{1,30}?)\s*(?=\n|$|וקבל)""")
    private val itemRe = Regex("""(?<![א-ת])וקבל(?:/י|י|ו)?\s+([^\n.]{3,40}?)\s*(?=\.|\n|$)""")
    private val phoneRe = Regex("""(?:טלפון|ליצור קשר)[^\d\n*]{0,15}(\*?\d[\d\-]{2,14}\d)""")
    /** Opening hours written with no title, right after the shop's name. */
    private val bareHoursRe = Regex("""(?<![א-ת])((?:ימים\s+)?$DAY_WORD[^\n\d]{0,20}$SPAN(?:[^\n\d]{0,20}$SPAN)*)""")

    private fun isShopInvite(text: String) = shopInviteRe.containsMatchIn(text) && text.contains("קבל") && text.contains("כתובת")

    private fun shopPoint(text: String): String? {
        if (!isShopInvite(text)) return null
        val address = shopAddressRe.find(text)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: addressRe.find(text)?.groupValues?.get(1)
        return listOfNotNull(shopRe.find(text)?.groupValues?.get(1), address)
            .joinToString(", ") { it.replace(Regex("""\s+"""), " ").trim() }.ifBlank { null }
    }

    private val businessDaysRe = Regex("""(?:תוך|within)\s*(\d{1,2})\s*(?:ימי עסקים|ימי עבודה|business days?|working days?)""", RegexOption.IGNORE_CASE)

    /** The end of the n-th business day (Sunday to Thursday) after [from]. Holidays are not known here. */
    private fun addBusinessDays(from: Long, n: Int): Long = Calendar.getInstance().apply {
        timeInMillis = from
        var left = n
        while (left > 0) {
            add(Calendar.DAY_OF_MONTH, 1)
            val d = get(Calendar.DAY_OF_WEEK)
            if (d != Calendar.FRIDAY && d != Calendar.SATURDAY) left--
        }
        set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Returns "coupon", "delivery", or null when the text looks like neither. */
    fun classify(raw: String): String? {
        val t = norm(raw).lowercase()
        if (notActionable.any { t.contains(it) }) return null
        if (isAd(t)) return null
        val d = strongDelivery.count { t.contains(it) } + 0.5 * weakDelivery.count { t.contains(it) }
        val c = strongCoupon.count { t.contains(it) }.toDouble()
        if (c == 0.0 && isShopInvite(t)) return "delivery"
        if (d < 1.0 && c < 1.0) return null
        return when {
            d > c -> "delivery"
            c > d -> "coupon"
            else -> if (t.contains("איסוף")) "delivery" else "coupon"
        }
    }

    private val messageStart = Regex("""(?=תודה על רכישתך|איזה כיף שרכשת)""")

    /** Several messages pasted together become one text each (a purchase confirmation starts a new message). */
    fun splitMessages(raw: String): List<String> {
        val parts = norm(raw).split(messageStart).map { it.trim() }.filter { it.length > 30 }
        return if (parts.size > 1) parts else listOf(raw)
    }

    /** True when a voucher message was only partly understood: no code, no store, or a validity that was not read. */
    fun weakCoupon(p: CouponParse, raw: String): Boolean =
        p.codes.isEmpty() || p.store == "לא זוהה" ||
            (p.expiry == null && Regex("""תוקף|בתוקף|valid""", RegexOption.IGNORE_CASE).containsMatchIn(norm(raw)))

    fun hash(body: String): String {
        val normalized = body.trim().replace(Regex("\\s+"), " ")
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun parseCoupon(sender: String, raw: String, now: Long): CouponParse {
        val text = norm(raw)
        val amount = (amountAfter.find(text)?.groupValues?.get(1) ?: amountBefore.find(text)?.groupValues?.get(1))
            ?.replace(',', '.')?.toDoubleOrNull()
        val codes = findCodes(text)
        return CouponParse(
            store = detectName(sender, text),
            code = codes.firstOrNull() ?: findCode(text),
            amount = amount,
            expiry = findExpiry(text, now),
            codes = codes.ifEmpty { listOfNotNull(findCode(text)) },
            note = findNote(text)
        )
    }

    fun parseDelivery(sender: String, raw: String, now: Long): DeliveryParse {
        val text = norm(raw)
        val handover = handoverRe.find(text)?.groupValues?.get(1)?.replace("*", "")
            ?.replace(Regex("""\s*,\s*"""), ", ")?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf { it.length >= 3 }
        val business = businessRe.find(text)?.let { "${it.groupValues[1].trim()}, ${it.groupValues[2].trim()}" }
        val point = handover ?: business ?: shopPoint(text) ?: pointRe.find(text)?.groupValues?.get(1)
            ?.replace(Regex("""^\s*נקודת איסוף[\s:\-]*"""), "")
            ?.replace(Regex("""^\s*(?:חנות|סניף|לוקר)\s*:\s*"""), "")
            ?.trim()
            ?.takeIf { it.length >= 3 }
            ?: addressRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.length >= 3 }
        val deadline = findExpiry(text, now)
            ?: businessDaysRe.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { addBusinessDays(now, it) }
            ?: withinDaysRe.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { now + it * DAY }
        return DeliveryParse(
            carrier = detectName(sender, text),
            pickupPoint = point,
            code = findCode(text),
            deadline = deadline
        )
    }

    private const val NUM = """[ *]*[:\-]?[ *]*([A-Za-z]{0,6}\d[A-Za-z0-9\-]{0,24})"""
    private val detailRes = listOf(
        POST_NO to Regex("""משלוח\s+[A-Z]{1,6}\d{6,20}[A-Z]{0,2}\s+([א-ת]['׳]?\s?\d{2,6})(?=\s+(?:שנשלח|ממתי|עדיין))"""),
        "ארונית" to Regex("""(?<![א-ת])ב?(?:מספר\s+)?(?:ארונית|לוקר|תא)(?:\s+מספר)?$NUM"""),
        "מדף" to Regex("""(?<![א-ת])ב?(?:מספר\s+)?מדף(?:\s+מספר)?$NUM"""),
        "חבילה" to Regex("""(?<![א-ת])(?:מספר\s+חבילה|חבילה\s+מספר)$NUM"""),
        "חבילה" to Regex("""(?<![א-ת])חבילה\s+(\d{5,20})"""),
        "קוד אימות" to Regex("""(?<![א-ת])קוד\s+(?:ה?אימות)$NUM"""),
        "משלוח" to Regex("""(?<![א-ת])(?:מספר\s+משלוח|משלוח\s+מספר)$NUM"""),
        "משלוח" to Regex("""(?<![א-ת])משלוח\s+([A-Z]{0,6}\d{6,20}[A-Z]{0,2})"""),
        // "משלוח Epost מספר Hfd010000000": the company's name stands between the words.
        "משלוח" to Regex("""(?<![א-ת])משלוח\s+[A-Za-z]{2,15}\s+מספר$NUM""")
    )
    private val hoursRe = Regex("""(?<![א-ת])שעות\s+(?:ה?פתיחה|ה?פעילות)[ *]*:?[ *]*([^\n]{5,200}?)(?=\n|$|משלוח מספר|מספר משלוח|כתובת|תודה על)""")

    /** Read from the saved message each time, so parcels saved by an older version show them too. */
    fun pickupDetails(raw: String): PickupDetails {
        val text = norm(raw)
        val numbers = detailRes.mapNotNull { (label, re) ->
            re.find(text)?.groupValues?.get(1)?.trimEnd('-')?.let { label to it }
        }.distinctBy { it.first }
        // One line for each group of days: "ראשון 14:00-19:00", "שני-חמישי 11:00-19:00".
        val hours = hoursRe.find(text)?.groupValues?.get(1)?.takeIf { Regex("""\d:\d\d""").containsMatchIn(it) }
            .let { it ?: bareHoursRe.find(text)?.groupValues?.get(1) }.orEmpty()
            .replace(Regex("""(\d{1,2}:\d{2}\s*-\s*\d{1,2}:\d{2})[ ,;]+"""), "$1\n").trim()
        fun clean(url: String) = url.trimEnd('.', ',', ')', ';')
        val received = receivedLinkRe.find(text)?.groupValues?.get(1)?.let(::clean)
        val link = Regex("""https?://[^\s*]+""").findAll(text).map { clean(it.value) }.firstOrNull { it != received }
        return PickupDetails(
            numbers, hours, link,
            item = if (isShopInvite(text)) itemRe.find(text)?.groupValues?.get(1).orEmpty() else "",
            phone = phoneRe.find(text)?.groupValues?.get(1),
            callAfter = Regex("""לאחר הקבלה[^\n]{0,20}(?:קשר|להתקשר)""").containsMatchIn(text),
            receivedLink = received,
            bookFirst = Regex("""לזמן\s+תור""").containsMatchIn(text),
            linkHasHours = Regex("""שעות\s+(?:ה?פתיחה|ה?פעילות)[^\n\d]{0,40}https?:""").containsMatchIn(text)
        )
    }

    private fun detectName(sender: String, text: String): String {
        brandRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        brandDashRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val t = text.lowercase()
        knownNames.firstOrNull { t.contains(it.lowercase()) }?.let { return it }
        benefitRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        giftRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        if (sender.any { it.isLetter() } && sender.trim() !in setOf("ידני", "שיתוף")) return sender.trim()
        val prefix = text.substringBefore(':', "").trim()
        if (prefix.length in 2..25 && !prefix.contains('\n')) return prefix
        return "לא זוהה"
    }

    private val cvvRe = Regex("""(?:CVV|CVC|קוד אימות)[^0-9]{0,20}(\d{3,4})""", RegexOption.IGNORE_CASE)
    private val cardExpiryRe = Regex("""תוקף[^0-9\n]{0,10}(\d{1,2})/(\d{2})(?![\d/])""")

    /** Card-style vouchers print an expiry (month/year) and a CVV next to the number; kept as a note. */
    private val lastDigitsRe = Regex("""(?:מסתיי?ם|המסתיים|שמסתיים)\s+ב(?:ספרות|־|-)?\s*(\d{4})""")

    private fun findNote(text: String): String {
        // A balance reminder names the card only by its last digits (no code to redeem with): kept so it can be found.
        val card = lastDigitsRe.find(text)?.let { "כרטיס שמסתיים ב-${it.groupValues[1]}" }
        val from = (giftFromRe.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { "מתנה מ-$it" } ?: "")
            .let { f -> listOfNotNull(card, f.ifBlank { null }).joinToString(" · ") }
        val cvv = cvvRe.find(text)?.groupValues?.get(1) ?: return from
        val exp = cardExpiryRe.find(text)?.let { "תוקף ${it.groupValues[1]}/${it.groupValues[2]} · " } ?: ""
        return exp + "CVV $cvv"
    }

    private val codeToken = Regex("""[A-Za-z0-9][A-Za-z0-9\-]{5,29}""")
    private val listMarker = Regex("""(?:הינו|הינם|הוא|is|הקוד שלך|הקוד שלכם|הקודים שלך)\s*[:：]""", RegexOption.IGNORE_CASE)

    /**
     * A message can carry several vouchers in one list ("הקוד ... הינו: A, B, C"). Empty list items (a stray comma on its own
     * line) are skipped; the list ends at the first line that is not a code.
     */
    fun findCodes(text: String): List<String> {
        val out = mutableListOf<String>()
        // A list after one marker: "...is: A, B" or one code per line.
        listMarker.find(text)?.let { m ->
            for (line in text.substring(m.range.last + 1).lines().take(20)) {
                val tokens = line.split(',', ' ', '\t').map { it.trim().trimEnd('.', ';') }.filter { it.isNotEmpty() }
                if (tokens.isEmpty()) continue
                if (tokens.all { codeToken.matches(it) && it.any(Char::isDigit) }) out += tokens else break
            }
        }
        // The same sentence repeated once per voucher: "... is 111", "... is 222".
        afterIsRe.findAll(text).forEach { m -> m.groupValues[1].takeIf { c -> c.any(Char::isDigit) }?.let { out += it } }
        return out.distinct()
    }

    private fun findCode(text: String): String? =
        afterIsRe.find(text)?.groupValues?.get(1)?.takeIf { c -> c.any { it.isDigit() } }
            ?: trackingRe.find(text)?.value
            ?: codeRe.find(text)?.groupValues?.get(1)
            ?: longNumberRe.find(text)?.value

    private val relExpiryRe = Regex("""תוקף[^0-9\n]{0,20}(\d{1,2})\s*(שנים|שנה|חודשים|חודש)""")

    private fun findExpiry(text: String, now: Long): Long? {
        val m = expiryRe.find(text) ?: return relExpiryRe.find(text)?.let { r ->
            val n = r.groupValues[1].toInt()
            Calendar.getInstance().apply {
                timeInMillis = now
                if (r.groupValues[2].startsWith("שנ")) add(Calendar.YEAR, n) else add(Calendar.MONTH, n)
            }.timeInMillis
        }
        val d = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val y = m.groupValues[3].toIntOrNull()
        // "11/31" on a card is month/year, valid to the end of that month.
        if (y == null && mo > 12 && d in 1..12) {
            val cal = Calendar.getInstance()
            cal.clear()
            cal.set(2000 + mo, d - 1, 1, 23, 59, 59)
            cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
            return cal.timeInMillis
        }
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
