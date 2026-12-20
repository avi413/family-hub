package il.family.hub

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import il.family.hub.data.AppDb
import il.family.hub.sched.briefFacts
import il.family.hub.sched.briefOk
import il.family.hub.sched.buildDay
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.tips
import il.family.hub.sched.wxDayLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.LocalTime

/**
 * A short morning summary written by Gemini from the day's facts only (schedule, rides, weather suggestions), once a
 * day on the admin's phone, shared in families/{code}/config/brief {day, text, at}. Off until the admin turns it on.
 * The text is checked against the facts (`briefOk`) and labelled as written by AI wherever it shows.
 */
object Brief {
    data class Today(val day: Long, val text: String)

    val today = MutableStateFlow<Today?>(null)
    val lastError = MutableStateFlow("")

    private fun p(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
    fun on(ctx: Context) = p(ctx).getBoolean("brief_on", false)
    fun setOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("brief_on", v).apply()

    private val models = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")

    private const val PROMPT = """You write a short morning summary for an Israeli family's shared screen, in Hebrew.
Use only the facts below. Never add, guess or change anything; keep every time exactly as written (HH:MM).
Two or three short sentences, at most 280 characters in total. First what needs attention (a ride with nobody to drive, rain or heat at a ride's time), then the main plan of the day.
Plain and warm. No greeting, no emojis, no lists, no quotes."""

    /** Reads today's summary (any device). */
    suspend fun pull(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val d = fam.collection("config").document("brief").get().await()
            val day = d.getLong("day") ?: return
            val text = d.getString("text").orEmpty()
            today.value = if (day == LocalDate.now().toEpochDay() && text.isNotBlank()) Today(day, text) else null
            p(ctx).edit().putLong("brief_text_day", day).putString("brief_text", text).apply()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /**
     * Writes today's summary when it is missing (admin's phone, mornings) or when [force]. Null = ok or nothing to
     * do, else a message for the settings.
     */
    suspend fun generate(ctx: Context, force: Boolean = false): String? {
        if (!on(ctx) || Access.role.value != Role.ADMIN || Access.display(ctx)) return null
        val todayDay = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        if (!force) {
            if (nowMin !in (5 * 60 + 30)..(11 * 60)) return null
            if (p(ctx).getLong("brief_day", 0) == todayDay) return null
        }
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        if (!force) try {
            val d = fam.collection("config").document("brief").get().await()
            if (d.getLong("day") == todayDay) { p(ctx).edit().putLong("brief_day", todayDay).apply(); return null }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }

        val db = AppDb.get(ctx)
        val members = db.members().everything().map { it.name to it.role }
        Places.pullIfOld(ctx)
        val board = buildDay(todayDay, db.activities().everything(), db.sessions().everything(), members, Places.book.value.school)
        WeatherRepo.refresh(ctx)
        val wx = WeatherRepo.wx.value
        Routes.load(ctx)
        val leaves = board.rides.mapNotNull { r -> Routes.leave(todayDay, r)?.let { r.key to it } }.toMap()
        val openTasks = FamilyChat.messages.value.count { it.kind == "task" && !it.done }
        val bdays = db.birthdays().everything().filter { nextBirthday(it.month, it.day, todayDay) == todayDay }.map { it.name }
        val facts = briefFacts(
            board, wx?.let { wxDayLine(it, todayDay) }, wx?.let { tips(board, it, -1) }.orEmpty(), leaves,
            openTasks, db.deliveries().waiting().size, bdays
        )
        if (board.slots.values.all { it.isEmpty() } && board.rides.isEmpty() && wx == null) return "אין היום מספיק מידע לסיכום"

        var err = "הכתיבה נכשלה"
        for (name in models) {
            try {
                val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(modelName = name)
                val resp = withTimeoutOrNull(30_000) { model.generateContent(content { text(PROMPT + "\n\nFacts:\n" + facts) }) } ?: continue
                val text = resp.text.orEmpty().trim().trim('"', '״')
                if (!briefOk(text, facts)) { err = "הסיכום לא תאם את הלוז, לא נשמר"; continue }
                fam.collection("config").document("brief")
                    .set(mapOf("day" to todayDay, "text" to text, "at" to System.currentTimeMillis())).await()
                p(ctx).edit().putLong("brief_day", todayDay).apply()
                today.value = Today(todayDay, text)
                p(ctx).edit().putLong("brief_text_day", todayDay).putString("brief_text", text).apply()
                lastError.value = ""
                return null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val m = generateSequence(e as Throwable?) { it.cause }.joinToString(" | ") { it.message.orEmpty() }
                err = if (m.contains("App Check", true) || m.contains("403")) "גוגל עוד לא אישרה את הטלפון הזה (הגדרות ← ניהול המשפחה ← אימות מול גוגל)" else "הכתיבה נכשלה"
            }
        }
        lastError.value = err
        return err
    }
}
