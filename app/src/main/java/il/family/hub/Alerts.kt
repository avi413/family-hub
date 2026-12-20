package il.family.hub

import android.content.Context
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import il.family.hub.data.AppDb
import il.family.hub.data.Member
import il.family.hub.sched.NONE
import il.family.hub.sched.includes
import il.family.hub.sched.Occ

/** Per-phone notification settings and who is using this phone. */
object Alerts {
    private fun p(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    /** The settings the family TV copies from the admin's phone. */
    private val SHARED = listOf(
        "rem_offsets", "rem_on", "pickup_on", "equip_on", "equip_min", "chores_on", "bd_on", "bd_offsets",
        "sf_on", "sf_offsets", "sl_on", "sl_offsets", "sl_kids", "wx_on"
    )

    /**
     * The family's time zone (from the admin's phone), used on the family TV: a TV box set to another zone would
     * otherwise show the wrong time, day and reminders.
     */
    fun setFamilyZone(ctx: Context, id: String) {
        val tz = java.util.TimeZone.getTimeZone(id)
        if (tz.id != id) return // unknown zone name
        p(ctx).edit().putString("family_tz", id).apply()
        java.util.TimeZone.setDefault(tz)
    }

    /** At start-up on the family TV. */
    fun applyFamilyZone(ctx: Context) {
        if (!Access.display(ctx)) return
        p(ctx).getString("family_tz", null)?.let { java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(it)) }
    }

    /** The admin's reminder settings also decide what the family TV shows (families/{code}/config/alerts). */
    fun share(ctx: Context) {
        if (Access.role.value != Role.ADMIN || Access.display(ctx)) return
        val all = p(ctx).all
        val map = SHARED.mapNotNull { k -> all[k]?.let { k to it } }.toMap() + ("tz" to java.time.ZoneId.systemDefault().id)
        bgScope.launch {
            try { Sync.familyRef(ctx)?.collection("config")?.document("alerts")?.set(map)?.await() } catch (_: Exception) { }
        }
    }

    /** On the family TV: takes the admin's reminder settings. */
    suspend fun pullShared(ctx: Context) {
        val doc = try { Sync.familyRef(ctx)?.collection("config")?.document("alerts")?.get()?.await() } catch (_: Exception) { null } ?: return
        if (!doc.exists()) return
        doc.getString("tz")?.let { setFamilyZone(ctx, it) }
        val e = p(ctx).edit()
        for (k in SHARED) when (val v = doc.get(k)) {
            is Boolean -> e.putBoolean(k, v)
            is String -> e.putString(k, v)
            is Number -> e.putInt(k, v.toInt())
        }
        e.apply()
    }

    /** Minutes before an activity at which a reminder is sent. Every entry is one more notification. */
    fun offsets(ctx: Context): List<Int> =
        p(ctx).getString("rem_offsets", "60")!!.split(",").mapNotNull { it.trim().toIntOrNull() }.distinct().sortedDescending()

    fun setOffsets(ctx: Context, v: Collection<Int>) = p(ctx).edit().putString("rem_offsets", v.sortedDescending().joinToString(",")).apply().also { share(ctx) }

    fun activityOn(ctx: Context) = p(ctx).getBoolean("rem_on", true)
    fun setActivityOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("rem_on", v).apply().also { share(ctx) }

    fun pickupOn(ctx: Context) = p(ctx).getBoolean("pickup_on", true)
    fun setPickupOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("pickup_on", v).apply().also { share(ctx) }

    /** A reminder to the driver when it is time to leave (needs the home address and TomTom in the settings). */
    fun leaveOn(ctx: Context) = p(ctx).getBoolean("leave_on", true)
    fun setLeaveOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("leave_on", v).apply()

    /** One morning message when the weather changes what the family should do (rain at a pickup, heat, cold…). */
    fun wxOn(ctx: Context) = p(ctx).getBoolean("wx_on", true)
    fun setWxOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("wx_on", v).apply().also { share(ctx) }

    fun equipOn(ctx: Context) = p(ctx).getBoolean("equip_on", true)
    fun setEquipOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("equip_on", v).apply().also { share(ctx) }

    /** Minutes after midnight at which tomorrow's school equipment is announced. */
    fun equipMin(ctx: Context) = p(ctx).getInt("equip_min", 20 * 60)
    fun setEquipMin(ctx: Context, v: Int) = p(ctx).edit().putInt("equip_min", v).apply().also { share(ctx) }

    fun choresOn(ctx: Context) = p(ctx).getBoolean("chores_on", true)
    fun setChoresOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("chores_on", v).apply().also { share(ctx) }

    fun birthdaysOn(ctx: Context) = p(ctx).getBoolean("bd_on", true)
    fun setBirthdaysOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("bd_on", v).apply().also { share(ctx) }

    /** Days before a birthday at which a notification is sent (0 = on the day). */
    fun bdOffsets(ctx: Context): List<Int> =
        p(ctx).getString("bd_offsets", "1,0")!!.split(",").mapNotNull { it.trim().toIntOrNull() }.distinct().sortedDescending()

    fun setBdOffsets(ctx: Context, v: Collection<Int>) = p(ctx).edit().putString("bd_offsets", v.sortedDescending().joinToString(",")).apply().also { share(ctx) }

    private fun ints(ctx: Context, key: String, def: String): List<Int> =
        p(ctx).getString(key, def)!!.split(",").mapNotNull { it.trim().toIntOrNull() }.distinct().sortedDescending()

    /** Notification before the first school lesson of the day (the child gets own, parents get every child's). */
    fun schoolFirstOn(ctx: Context) = p(ctx).getBoolean("sf_on", true)
    fun setSchoolFirstOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("sf_on", v).apply().also { share(ctx) }
    fun schoolFirstOffsets(ctx: Context): List<Int> = ints(ctx, "sf_offsets", "45")
    fun setSchoolFirstOffsets(ctx: Context, v: Collection<Int>) = p(ctx).edit().putString("sf_offsets", v.sortedDescending().joinToString(",")).apply().also { share(ctx) }

    /** Notification before the last school lesson of the day (parents by default). */
    fun schoolLastOn(ctx: Context) = p(ctx).getBoolean("sl_on", true)
    fun setSchoolLastOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("sl_on", v).apply().also { share(ctx) }
    fun schoolLastOffsets(ctx: Context): List<Int> = ints(ctx, "sl_offsets", "30")
    fun setSchoolLastOffsets(ctx: Context, v: Collection<Int>) = p(ctx).edit().putString("sl_offsets", v.sortedDescending().joinToString(",")).apply().also { share(ctx) }
    fun schoolLastKids(ctx: Context) = p(ctx).getBoolean("sl_kids", false)
    fun setSchoolLastKids(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("sl_kids", v).apply().also { share(ctx) }

    /** Before every lesson (not the first or last, which have their own): off by default, each phone opts in.
     *  Kept on this phone only (not shared to the TV), so a TV never pops up every lesson of every child. */
    fun schoolEachOn(ctx: Context) = p(ctx).getBoolean("se_on", false)
    fun setSchoolEachOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("se_on", v).apply()
    fun schoolEachMin(ctx: Context) = p(ctx).getInt("se_min", 5)
    fun setSchoolEachMin(ctx: Context, v: Int) = p(ctx).edit().putInt("se_min", v).apply()

    fun meKey(ctx: Context): String? = p(ctx).getString("me", null)
    fun setMe(ctx: Context, key: String?, name: String? = null) {
        val e = p(ctx).edit()
        if (key == null) e.remove("me") else e.putString("me", key)
        // The person's own name is what shows as "received by" on coupons and deliveries.
        if (key == null || name.isNullOrBlank()) e.remove("me_name") else e.putString("me_name", name.trim())
        e.apply()
    }

    suspend fun me(ctx: Context): Member? = meKey(ctx)?.let { AppDb.get(ctx).members().byKey(it) }
}

/** An activity that the whole family attends (a bar mitzvah, say). */
const val FAMILY = "כל המשפחה"

private fun same(a: String, b: String) = a.isNotBlank() && a.trim().equals(b.trim(), true)

/**
 * Should the person using this phone hear about this occurrence? Unknown user: everything.
 * Anyone named as participant, bringer or collector gets it; parents also get activities nobody collects.
 */
fun involves(o: Occ, meName: String?, meRole: String?): Boolean {
    if (meName == null) return true
    if (o.activity.includes(meName) || same(o.dropoff, meName) || same(o.pickup, meName)) return true
    return meRole == "parent" && !o.cancelled && (o.pickup.isBlank() || o.pickup == NONE)
}

/** School bell schedule: start/end minute of each period, used when a timetable shows period numbers instead of times. */
object Bells {
    private val DEFAULT = listOf(
        495 to 540, 540 to 580, 610 to 655, 655 to 700, 720 to 765, 765 to 810, 820 to 865, 865 to 910, 910 to 955, 955 to 1000
    )

    fun get(ctx: Context): List<Pair<Int, Int>> {
        val raw = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("bells_v2", null) ?: return DEFAULT
        val parsed = raw.split(",").mapNotNull { part ->
            val ab = part.split("-").mapNotNull { it.trim().toIntOrNull() }
            if (ab.size == 2) ab[0] to ab[1] else null
        }
        return if (parsed.size >= DEFAULT.size) parsed else parsed + DEFAULT.drop(parsed.size)
    }

    fun set(ctx: Context, v: List<Pair<Int, Int>>) =
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("bells_v2", v.joinToString(",") { "${it.first}-${it.second}" }).apply()
}
