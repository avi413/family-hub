package il.family.hub

import android.content.Context
import il.family.hub.data.AppDb
import il.family.hub.sched.DayBoard
import il.family.hub.sched.buildDay
import il.family.hub.sched.weekdayOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import java.time.LocalDate
import java.time.ZoneId

/**
 * What AI agents (Claude, Claude Duet, other MCP clients) read through the family's connector (the `mcp/` Worker):
 * the next 7 days of the board (who is where, rides and drivers, holidays, clashes) in `config/week`. Written by a
 * parent's phone, only when it changed, so the connector never has to repeat the schedule logic. No addresses, codes
 * or locations: only names, times, activity and place names, as the app shows them.
 */
object AgentWeek {
    private val zone = ZoneId.of("Asia/Jerusalem")

    private fun dayMap(b: DayBoard): Map<String, Any> = mapOf(
        "date" to LocalDate.ofEpochDay(b.day).toString(), "day" to b.day, "weekday" to weekdayOf(b.day),
        "holidays" to b.holidays,
        "events" to b.events.map { mapOf("who" to it.who, "title" to it.title) },
        "people" to b.people.map { p ->
            mapOf("name" to p, "slots" to b.slots[p].orEmpty().map { s ->
                mapOf("title" to s.title, "place" to s.place, "start" to s.start, "end" to s.end, "school" to s.school)
            })
        },
        "rides" to b.rides.map { r ->
            mapOf("time" to r.time, "pickup" to r.pickup, "who" to r.who, "title" to r.title, "place" to r.place, "driver" to r.driver)
        },
        "clashes" to b.clashes
    )

    /** Publishes the week when this phone may edit the schedule and something changed (cheap to call often). */
    suspend fun publish(ctx: Context) {
        if (Access.display(ctx)) return
        Access.load(ctx)
        if (!Access.role.value.canEdit()) return
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val db = AppDb.get(ctx)
            val acts = db.activities().everything()
            if (acts.isEmpty()) return
            val sess = db.sessions().everything()
            val members = db.members().everything().map { it.name to it.role }
            val school = Places.book.value.school
            val today = LocalDate.now(zone).toEpochDay()
            val days = (0..6).map { dayMap(buildDay(today + it, acts, sess, members, school)) }
            val hash = days.toString().hashCode()
            val prefs = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
            if (prefs.getInt("week_hash", 0) == hash) return
            fam.collection("config").document("week").set(
                mapOf("updatedAt" to System.currentTimeMillis(), "by" to Sync.deviceName(ctx), "days" to days)
            ).await()
            prefs.edit().putInt("week_hash", hash).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { Health.error(ctx, "week for agents", e) }
    }
}

/** The connector's address, set once by the admin (config/agents.url), shown to everyone with the family code. */
object Agents {
    val url = MutableStateFlow("")

    suspend fun pull(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try { url.value = fam.collection("config").document("agents").get().await().getString("url").orEmpty() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Null = saved; else what is wrong, in Hebrew. */
    suspend fun save(ctx: Context, raw: String): String? {
        val u = raw.trim().removeSuffix("/")
        if (u.isNotEmpty() && !Regex("""https://[A-Za-z0-9.-]+(/[A-Za-z0-9._~/-]*)?""").matches(u)) return "הכתובת צריכה להתחיל ב-https://"
        val full = if (u.isEmpty() || u.endsWith("/mcp")) u else "$u/mcp"
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("agents").set(mapOf("url" to full)).await()
            url.value = full; null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }
}
