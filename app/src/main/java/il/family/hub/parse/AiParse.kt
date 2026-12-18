package il.family.hub.parse

import il.family.hub.sched.parseDmy
import org.json.JSONObject

/** What Gemini read from a message. Only values that really appear in the message are kept. */
data class AiRead(
    val kind: String,
    val store: String,
    val codes: List<String>,
    val amount: Double?,
    val expiry: Long?,
    val notes: String,
    val carrier: String = "",
    val pickupPoint: String = "",
    val pickupCode: String = ""
)

/**
 * Turns Gemini's JSON answer into an [AiRead]. Codes, sums and dates that do not appear in [source] are dropped,
 * so an invented value can never become a voucher.
 */
fun parseAiRead(raw: String, source: String): AiRead {
    val o = JSONObject(raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
    val src = SmsParser.norm(source)
    val compact = src.replace(Regex("""\s"""), "")
    fun present(v: String) = v.isNotBlank() && (src.contains(v) || compact.contains(v.replace(Regex("""\s"""), "")))

    val codes = mutableListOf<String>()
    o.optJSONArray("codes")?.let { a ->
        for (i in 0 until a.length()) {
            val c = SmsParser.norm(a.optString(i, "")).trim()
            if (c.length >= 4 && c.any(Char::isDigit) && present(c)) codes += c
        }
    }
    val amount = o.optDouble("amount", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.takeIf { a ->
        val n = if (a % 1.0 == 0.0) a.toLong().toString() else a.toString()
        Regex("""(?<!\d)""" + Regex.escape(n) + """(?!\d)""").containsMatchIn(src)
    }
    fun date(key: String): Long? {
        val s = o.optString(key, "")
        val m = Regex("""(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})""").find(s) ?: return null
        val y = m.groupValues[3]
        // The year has to be in the message (written in full or as two digits).
        if (!src.contains(y) && !src.contains(y.takeLast(2))) return null
        return parseDmy(s)
    }
    val pickupCode = o.optString("pickupCode", "").trim().takeIf { present(it) }.orEmpty()
    return AiRead(
        kind = o.optString("kind", "other"),
        store = o.optString("store", "").trim().take(40),
        codes = codes.distinct(),
        amount = amount,
        expiry = date("validUntil") ?: date("deadline"),
        notes = o.optString("notes", "").trim().take(120),
        carrier = o.optString("carrier", "").trim().take(40),
        pickupPoint = o.optString("pickupPoint", "").trim().take(60),
        pickupCode = pickupCode
    )
}
