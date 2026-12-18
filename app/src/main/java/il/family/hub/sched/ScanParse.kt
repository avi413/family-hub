package il.family.hub.sched

import org.json.JSONObject

data class ScanLesson(val day: Int, val subject: String, val start: Int, val end: Int, val room: String, val note: String, val period: Int = 0)

data class ScanParty(val celebrant: String, val day: Int, val month: Int, val year: Int, val startMin: Int?, val place: String, val eventType: String = "")

data class ScanVoucher(val store: String, val title: String, val code: String, val expiry: Long?, val amount: Double?, val notes: String)

data class ScanResult(val kind: String, val child: String, val lessons: List<ScanLesson>, val party: ScanParty?, val voucher: ScanVoucher? = null)

/** "07/01/2027" (day first) to the end of that day, local time; null when it is not a date. */
fun parseDmy(s: String?): Long? {
    val m = Regex("""(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})""").find(s ?: return null) ?: return null
    val d = m.groupValues[1].toInt()
    val mo = m.groupValues[2].toInt()
    var y = m.groupValues[3].toInt()
    if (y < 100) y += 2000
    return try {
        java.time.LocalDate.of(y, mo, d).atTime(23, 59).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (e: Exception) {
        null
    }
}

/** "08:00", "8:00" or "8.00" to minutes after midnight; null when it is not a time. */
fun parseHm(s: String?): Int? {
    val m = Regex("""(\d{1,2})[:.](\d{2})""").find(s ?: return null) ?: return null
    val h = m.groupValues[1].toInt()
    val min = m.groupValues[2].toInt()
    return if (h in 0..23 && min in 0..59) h * 60 + min else null
}

/** Reads the model's JSON answer; drops entries that make no sense (bad day, no subject, no time). */
fun parseScan(raw: String): ScanResult {
    val text = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val o = JSONObject(text)
    val kind = o.optString("kind", "other")
    val lessons = mutableListOf<ScanLesson>()
    val arr = o.optJSONArray("lessons")
    if (arr != null) {
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            val day = l.optInt("day", -1)
            val subject = l.optString("subject", "").trim()
            val period = l.optInt("period", 0).let { if (it in 1..12) it else 0 }
            if (day !in 0..6 || subject.isBlank()) continue
            val parsed = parseHm(l.optString("start", ""))
            // No clock time on the page: keep the lesson by its period number (start = -1 means "use the bell schedule").
            val start = parsed ?: if (period > 0) -1 else continue
            var end = if (start < 0) -1 else (parseHm(l.optString("end", "")) ?: (start + 45))
            if (start >= 0 && end <= start) end = start + 45
            lessons += ScanLesson(day, subject, start, end, l.optString("room", "").trim(), l.optString("equipment", "").trim(), period)
        }
    }
    val celebrant = o.optString("celebrant", "").trim()
    val dayN = o.optInt("partyDay", 0)
    val monthN = o.optInt("partyMonth", 0)
    val party = if (kind == "party" && celebrant.isNotBlank() && dayN in 1..31 && monthN in 1..12) {
        ScanParty(celebrant, dayN, monthN, o.optInt("partyYear", 0), parseHm(o.optString("partyTime", "")), o.optString("place", "").trim(), o.optString("eventType", "").trim())
    } else null
    val voucher = if (kind == "voucher") {
        val amount = o.optDouble("amount", Double.NaN)
        ScanVoucher(
            o.optString("store", "").trim(), o.optString("title", "").trim(), o.optString("code", "").trim(),
            parseDmy(o.optString("validUntil", "")), if (amount.isNaN() || amount <= 0) null else amount, o.optString("notes", "").trim()
        )
    } else null
    return ScanResult(kind, o.optString("childName", "").trim(), lessons, party, voucher)
}
