package il.family.hub.parse

import java.util.Calendar

/** Splits a WhatsApp "export chat" text file into individual messages. Pure Kotlin, unit-testable. */
object ChatImport {
    data class Msg(val sender: String, val text: String, val at: Long)

    private val head = Regex(
        """^\[?(\d{1,2})[./](\d{1,2})[./](\d{2,4}),?\s+(\d{1,2}):(\d{2})(?::\d{2})?\]?\s*[-–]?\s*([^:\n]{1,60}?):\s(.*)$"""
    )

    fun parse(content: String): List<Msg> {
        val out = ArrayList<Msg>()
        var sender = ""
        var at = 0L
        var buf: StringBuilder? = null
        fun flush() {
            buf?.let { out.add(Msg(sender, it.toString().trim(), at)) }
            buf = null
        }
        for (raw in content.lineSequence()) {
            val line = raw.trimStart('\u200e', '\u200f', '\u202a', '\u202b', '\u202c', '\uFEFF')
            val m = head.find(line)
            if (m != null) {
                flush()
                val g = m.groupValues
                val cal = Calendar.getInstance()
                var y = g[3].toInt()
                if (y < 100) y += 2000
                cal.clear()
                cal.set(y, g[2].toInt() - 1, g[1].toInt(), g[4].toInt(), g[5].toInt())
                at = cal.timeInMillis
                sender = g[6].trim()
                buf = StringBuilder(g[7])
            } else {
                buf?.append('\n')?.append(line)
            }
        }
        flush()
        return out.filter { it.text.isNotBlank() }
    }
}
