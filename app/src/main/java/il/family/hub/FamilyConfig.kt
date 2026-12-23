package il.family.hub

import android.content.Context
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import il.family.hub.data.AppDb
import il.family.hub.data.ChoreItem
import il.family.hub.sched.HABIT_PREFIX
import il.family.hub.sched.Habit
import il.family.hub.sched.habitCount
import il.family.hub.sched.habitKey
import il.family.hub.sched.habitNext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Parts of the app a family may hide. Hiding only takes a part off the screens: nothing is deleted or stopped. */
enum class Feature(val id: String, val title: String, val about: String) {
    VOUCHERS("vouchers", "שוברים", "שוברים, קופונים וכרטיסי מתנה"),
    DELIVERIES("deliveries", "משלוחים", "חבילות שמחכות לאיסוף"),
    HABITS("habits", "הרגלים", "קריאה, מים, אימון, עם מונה יומי"),
    LESSONS("lessons", "מערכת שעות", "השיעורים בבית הספר"),
    FRAMES("frames", "גן וצהרון", "שעות הגן, הצהרון והמסגרות"),
    BIRTHDAYS("birthdays", "ימי הולדת", "רשימה ותזכורות"),
    OFFLINE("offline", "קשר בלי קליטה", "כפתור 🆘 במסך הבית. ברקע זה ממשיך לעבוד")
}

/**
 * What a parent sets for the whole family besides people and places: hidden parts (config/features {off}) and the daily
 * habits (config/habits {list: {id: {...}}}). Both use the existing config rule. Cached on the phone.
 */
object FamilyConfig {
    val off = MutableStateFlow<Set<String>>(emptySet())
    val habits = MutableStateFlow<List<Habit>>(emptyList())
    private var regs = listOf<ListenerRegistration>()
    private var loaded = false
    private val counting = Mutex()

    private fun p(ctx: Context) = ctx.getSharedPreferences("famconf", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        off.value = p(ctx).getStringSet("off", emptySet()).orEmpty().toSet()
        try {
            val a = JSONArray(p(ctx).getString("habits", "[]"))
            habits.value = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Habit(o.getString("id"), o.getString("name"), o.optString("who"), o.optInt("target", 1), o.optString("unit"), o.optInt("step", 1), o.optInt("days", 0x7F), o.optString("icon", "star"))
            }
        } catch (_: Exception) { }
    }

    fun shows(f: Feature) = f.id !in off.value

    suspend fun start(ctx: Context) {
        stop()
        load(ctx)
        val col = Sync.familyRef(ctx)?.collection("config") ?: return
        regs = listOf(
            col.document("features").addSnapshotListener { d, e ->
                if (e != null || d == null || (!d.exists() && d.metadata.isFromCache)) return@addSnapshotListener
                val v = (d.get("off") as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()
                off.value = v
                p(ctx).edit().putStringSet("off", v).apply()
            },
            col.document("habits").addSnapshotListener { d, e ->
                if (e != null || d == null || (!d.exists() && d.metadata.isFromCache)) return@addSnapshotListener
                val list = parse(d.data.orEmpty())
                habits.value = list
                val a = JSONArray()
                list.forEach { a.put(JSONObject(map(it) + ("id" to it.id))) }
                p(ctx).edit().putString("habits", a.toString()).apply()
            }
        )
    }

    fun stop() {
        regs.forEach { it.remove() }
        regs = emptyList()
    }

    private fun parse(m: Map<String, Any?>): List<Habit> = (m["list"] as? Map<*, *>).orEmpty().mapNotNull { (id, v) ->
        val o = v as? Map<*, *> ?: return@mapNotNull null
        fun n(k: String, d: Int) = (o[k] as? Number)?.toInt() ?: d
        Habit(
            id as? String ?: return@mapNotNull null, o["name"] as? String ?: return@mapNotNull null, o["who"] as? String ?: "",
            n("target", 1).coerceIn(1, 9999), o["unit"] as? String ?: "", n("step", 1).coerceAtLeast(1), n("days", 0x7F), o["icon"] as? String ?: "star"
        )
    }.sortedBy { it.name }

    private fun map(h: Habit): Map<String, Any> =
        mapOf("name" to h.name, "who" to h.who, "target" to h.target, "unit" to h.unit, "step" to h.step, "days" to h.days, "icon" to h.icon)

    /** Shows or hides a part of the app for the whole family. Null = ok. */
    suspend fun show(ctx: Context, f: Feature, on: Boolean): String? = write(ctx) { col ->
        col.document("features").set(mapOf("off" to if (on) FieldValue.arrayRemove(f.id) else FieldValue.arrayUnion(f.id)), SetOptions.merge()).await()
    }

    suspend fun saveHabit(ctx: Context, h: Habit): String? = write(ctx) { col ->
        val id = h.id.ifBlank { UUID.randomUUID().toString().take(8) }
        col.document("habits").set(mapOf("list" to mapOf(id to map(h))), SetOptions.merge()).await()
    }

    suspend fun deleteHabit(ctx: Context, h: Habit): String? = write(ctx) { col ->
        col.document("habits").update(FieldPath.of("list", h.id), FieldValue.delete()).await()
    }

    private suspend fun write(ctx: Context, block: suspend (com.google.firebase.firestore.CollectionReference) -> Unit): String? {
        val col = Sync.familyRef(ctx)?.collection("config") ?: return "קודם מחברים את המשפחה"
        return try {
            if (kotlinx.coroutines.withTimeoutOrNull(15_000) { block(col); true } == true) null else "אין חיבור. זה יישמר כשהאינטרנט יחזור"
        } catch (e: CancellationException) { throw e } catch (_: Exception) { "השמירה נכשלה. בדקו חיבור" }
    }

    /** One tap on + or - (quick taps are counted one after another). True when this tap reached the target. */
    suspend fun count(ctx: Context, h: Habit, person: String, day: Long, up: Boolean): Boolean = counting.withLock {
        val key = habitKey(h.id, day, person)
        val item = AppDb.get(ctx).choreItems().byKey(key)
        val before = habitCount(item)
        val after = habitNext(h, before, up)
        if (after == before) return@withLock false
        val base = item ?: ChoreItem(key = key, choreKey = HABIT_PREFIX + h.id, date = day, assignee = person.trim())
        HomeActions.saveItem(ctx, base.copy(done = after >= h.target, doneBy = "$after"))
        up && after >= h.target
    }
}
