package il.family.hub.sched

import kotlin.math.roundToInt

/** One hour of the forecast (local time of the family's place). */
data class WxHour(val day: Long, val minute: Int, val temp: Double, val feels: Double, val rain: Int, val code: Int, val uv: Double, val wind: Double)

/** One day of the forecast. */
data class WxDay(val day: Long, val max: Double, val min: Double, val feelsMax: Double, val rain: Int, val uv: Double, val code: Int)

/** The forecast for the family's place, as last fetched. */
data class Wx(val place: String, val fetchedAt: Long, val nowTemp: Double, val nowCode: Int, val hours: List<WxHour>, val days: List<WxDay>) {
    fun hourAt(day: Long, minute: Int): WxHour? = hours.firstOrNull { it.day == day && it.minute == (minute / 60) * 60 }
    fun dayOf(day: Long): WxDay? = days.firstOrNull { it.day == day }
}

/** WMO weather code → a small picture. */
fun wxIcon(code: Int): String = when (code) {
    0 -> "☀️"; 1 -> "🌤"; 2 -> "⛅"; 3 -> "☁️"
    45, 48 -> "🌫"
    in 51..57 -> "🌦"
    in 61..67, in 80..82 -> "🌧"
    in 71..77, 85, 86 -> "❄️"
    in 95..99 -> "⛈"
    else -> "🌡"
}

/** WMO weather code → Hebrew. */
fun wxText(code: Int): String = when (code) {
    0 -> "בהיר"; 1 -> "בהיר ברובו"; 2 -> "מעונן חלקית"; 3 -> "מעונן"
    45, 48 -> "ערפל"
    in 51..57 -> "טפטוף"
    in 61..65, in 80..82 -> "גשם"
    66, 67 -> "גשם קר"
    in 71..77, 85, 86 -> "שלג"
    in 95..99 -> "סופת רעמים"
    else -> ""
}

fun isWet(code: Int) = code in 51..67 || code in 80..82 || code in 95..99

/**
 * A short, explainable suggestion. [why] says what it is based on (shown under it), [key] lets the person hide it
 * for the day, and a lower [prio] comes first.
 */
data class Tip(val key: String, val icon: String, val text: String, val why: String, val prio: Int)

private fun r(x: Double) = x.roundToInt()

/** A temperature that keeps its degree sign on the right in Hebrew text (an LTR embedding). */
fun deg(x: Double) = "\u202A${r(x)}°\u202C"

/** A day's range, low to high, kept left-to-right like time ranges. */
fun degRange(d: WxDay) = "\u202A${r(d.min)}°-${r(d.max)}°\u202C"

/** "גשם 70%" when rain is likely enough to matter, else "". */
fun rainText(p: Int) = if (p >= 30) "גשם $p%" else ""

/** The line for a day: "☁️ 12°-21° · גשם 70%". */
fun wxDayLine(wx: Wx, day: Long): String? {
    val d = wx.dayOf(day) ?: return null
    return listOf("${wxIcon(d.code)} ${degRange(d)}", rainText(d.rain)).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * Suggestions for one day from the family's schedule and the forecast. Rules, not guesses: each tip comes from a
 * specific hour and number in the forecast, and only things that change what the family does are said.
 * [nowMin] is -1 for a day other than today (then the whole day counts). [prefix] goes before each text ("מחר: ").
 */
fun tips(board: DayBoard, wx: Wx, nowMin: Int, prefix: String = ""): List<Tip> {
    val day = board.day
    val out = mutableListOf<Tip>()
    val later = { minute: Int -> nowMin < 0 || minute >= nowMin }
    val dayHours = wx.hours.filter { it.day == day && later(it.minute + 59) }

    // A storm: worth checking that activities still take place.
    dayHours.firstOrNull { it.code in 95..99 }?.let { h ->
        out += Tip("storm-$day", "⛈", "${prefix}סופת רעמים צפויה ב-${hm(h.minute)}. כדאי לוודא שהחוגים מתקיימים", "לפי התחזית לשעה הזו", 0)
    }

    // Rain while someone is out: going to an activity or being picked up.
    data class Wet(val minute: Int, val title: String, val pickup: Boolean, val rain: Int, val who: MutableList<String>)
    val wet = linkedMapOf<String, Wet>()
    for (p in board.people) for (s in board.slots[p].orEmpty()) {
        if (s.school || s.occ?.activity?.remote() == true) continue
        for ((minute, pickup) in listOf(s.start to false, s.end to true)) {
            if (!later(minute)) continue
            val h = wx.hourAt(day, minute) ?: continue
            if (h.rain >= 50 || (isWet(h.code) && h.rain >= 30)) {
                val k = "$minute|${s.title}|$pickup"
                wet.getOrPut(k) { Wet(minute, s.title, pickup, h.rain, mutableListOf()) }.who += p
            }
        }
    }
    for (w in wet.values.sortedBy { it.minute }.take(2)) {
        val who = w.who.distinct().joinToString(", ")
        out += Tip(
            "rain-$day-${w.minute}-${w.title}", "☔",
            "${prefix}צפוי גשם ב-${hm(w.minute)}, " + (if (w.pickup) "באיסוף של $who מ${w.title}" else "כש$who יוצא/ת ל${w.title}") + ". מעיל ומטרייה, אולי עדיף ברכב",
            "סיכוי לגשם ${w.rain}% באותה שעה", 1
        )
    }

    // Rain on the way to school.
    val hasSchool = board.slots.values.flatten().any { it.school }
    if (hasSchool && (nowMin < 0 || nowMin < 9 * 60)) {
        val morning = wx.hours.filter { it.day == day && it.minute in (7 * 60)..(8 * 60) }
        morning.maxByOrNull { it.rain }?.takeIf { it.rain >= 50 }?.let { h ->
            out += Tip("schoolrain-$day", "☔", "${prefix}גשם בבוקר. מעילים ומטריות לבית הספר ולגן", "סיכוי לגשם ${h.rain}% בין 07:00 ל-08:00", 1)
        }
    }

    val d = wx.dayOf(day)
    // Heat (what it feels like, not only the thermometer).
    if (d != null && d.feelsMax >= 32 && (nowMin < 0 || nowMin < 17 * 60)) {
        out += Tip("heat-$day", "🥵", "${prefix}חם מאוד היום. בקבוק מים, כובע ובגדים קלים", "טמפרטורה מורגשת עד ${deg(d.feelsMax)}", 2)
    }
    // Cold morning.
    if (nowMin < 0 || nowMin < 9 * 60) {
        wx.hours.filter { it.day == day && it.minute in (6 * 60)..(8 * 60) }.minByOrNull { it.feels }?.takeIf { it.feels <= 8 }?.let { h ->
            out += Tip("cold-$day", "🧥", "${prefix}קר בבוקר. מעילים לילדים", "מורגש כמו ${deg(h.feels)} בבוקר", 3)
        }
    }
    // Strong sun.
    if (d != null && d.uv >= 8 && (nowMin < 0 || nowMin < 15 * 60)) {
        out += Tip("uv-$day", "🧴", "${prefix}קרינה חזקה. קרם הגנה וכובע, בעיקר בצהריים", "מדד UV עד ${r(d.uv)}", 4)
    }
    // Strong wind.
    dayHours.maxByOrNull { it.wind }?.takeIf { it.wind >= 50 }?.let { h ->
        out += Tip("wind-$day", "💨", "${prefix}רוח חזקה ב-${hm(h.minute)}", "עד ${r(h.wind)} קמ״ש", 5)
    }
    return out.sortedBy { it.prio }
}
