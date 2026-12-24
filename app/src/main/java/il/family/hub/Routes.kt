package il.family.hub

import android.content.Context
import android.location.Geocoder
import il.family.hub.sched.Leave
import il.family.hub.sched.Ride
import il.family.hub.sched.arriveTarget
import il.family.hub.sched.PlanStep
import il.family.hub.sched.leaveAt
import il.family.hub.sched.needsDrive
import il.family.hub.sched.parseTomTom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * "When to leave": drive time from home to each ride's place, with the traffic expected at that hour (TomTom Routing,
 * free daily quota, no credit card). A parent sets the home address and the TomTom key in the app; both are kept in
 * families/{code}/config/route (never in the code). Places are found with the phone's geocoder near home.
 */
object Routes {
    data class Home(val address: String, val lat: Double, val lon: Double)
    data class Pt(val lat: Double, val lon: Double, val label: String)

    const val CREDIT = "זמני נסיעה: TomTom"
    /** MyTomTom's list of keys (asks to sign in or register first). */
    const val SIGNUP = "https://my.tomtom.com/keys"

    val home = MutableStateFlow<Home?>(null)
    val hasKey = MutableStateFlow(false)
    /** Leave times by [id]. */
    val leaves = MutableStateFlow<Map<String, Leave>>(emptyMap())
    /** The last problem talking to TomTom (shown in the settings), or "". */
    val problem = MutableStateFlow("")

    private val lock = Mutex()
    private fun p(ctx: Context) = ctx.getSharedPreferences("route", Context.MODE_PRIVATE)
    private fun key(ctx: Context) = p(ctx).getString("key", "").orEmpty()

    /** Changes when the ride, its time, its place or the place's address change (then it is computed again). */
    fun id(day: Long, r: Ride) = "$day|${r.key}|${r.time}|${r.place.trim()}|" + (Places.book.value.find(r.place)?.let { "${it.lat},${it.lon}" } ?: "")
    fun leave(day: Long, r: Ride): Leave? = leaves.value[id(day, r)]

    private fun spotId(place: String) = Places.book.value.find(place)?.let { "${it.lat},${it.lon}" } ?: ""
    /** A drive in one person's plan. A ride from home shares the time already computed for that ride. */
    fun id(day: Long, s: PlanStep): String =
        if (s.ride != null && s.from.isBlank()) id(day, s.ride)
        else "$day|step|${s.key}|${s.arrive}|${s.from.trim()}|${s.place.trim()}|${spotId(s.from)}|${spotId(s.place)}"

    /** One drive to compute; [from] "" = home. */
    private data class Want(val id: String, val from: String, val to: String, val target: Int)

    /** What this device already knows (no network). */
    fun load(ctx: Context) {
        val pr = p(ctx)
        if (home.value == null) pr.getString("home", null)?.let { a ->
            home.value = Home(a, pr.getFloat("lat", 0f).toDouble(), pr.getFloat("lon", 0f).toDouble())
        }
        hasKey.value = key(ctx).isNotBlank()
        if (leaves.value.isEmpty()) leaves.value = cache(ctx).mapValues { (_, a) -> Leave(a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3)) }
    }

    /** id → [leave, travel, delay, target, fetchedAt]; only today and later. */
    private fun cache(ctx: Context): Map<String, JSONArray> {
        val o = try { JSONObject(p(ctx).getString("leaves2", "{}")!!) } catch (_: Exception) { JSONObject() }
        val today = LocalDate.now().toEpochDay()
        return o.keys().asSequence().filter { (it.substringBefore('|').toLongOrNull() ?: 0) >= today }.associateWith { o.getJSONArray(it) }
    }

    private fun saveCache(ctx: Context, m: Map<String, JSONArray>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        p(ctx).edit().putString("leaves2", o.toString()).apply()
        leaves.value = m.mapValues { (_, a) -> Leave(a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3)) }
    }

    /** Reads the family's home and key (set by a parent). */
    suspend fun pull(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val d = fam.collection("config").document("route").get().await()
            val e = p(ctx).edit()
            val a = d.getString("home"); val lat = d.getDouble("lat"); val lon = d.getDouble("lon")
            if (a != null && lat != null && lon != null) {
                e.putString("home", a).putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat())
                home.value = Home(a, lat, lon)
            }
            e.putString("key", d.getString("key").orEmpty()).putLong("pulled", System.currentTimeMillis()).apply()
            hasKey.value = key(ctx).isNotBlank()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    private suspend fun save(ctx: Context, fields: Map<String, Any>): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("route").set(fields, com.google.firebase.firestore.SetOptions.merge()).await()
            null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    /** Finds and saves the home address. Returns the address as found, or an error starting with "!". */
    suspend fun setHome(ctx: Context, address: String): String {
        val pt = geocodeAndroid(ctx, address.trim(), null) ?: return "!לא מצאתי את הכתובת. נסו רחוב, מספר ועיר"
        save(ctx, mapOf("home" to pt.label, "lat" to pt.lat, "lon" to pt.lon))?.let { return "!$it" }
        p(ctx).edit().putString("home", pt.label).putFloat("lat", pt.lat.toFloat()).putFloat("lon", pt.lon.toFloat())
            .remove("leaves2").apply()
        home.value = Home(pt.label, pt.lat, pt.lon)
        leaves.value = emptyMap()
        return pt.label
    }

    /** Checks the key with one short route and saves it. Null = ok, else a message. */
    suspend fun setKey(ctx: Context, k: String): String? {
        val clean = k.trim()
        if (clean.isNotEmpty()) {
            val h = home.value ?: return "קודם שומרים את כתובת הבית"
            when (val r = route(clean, Pt(h.lat, h.lon, ""), Pt(h.lat + 0.01, h.lon + 0.01, ""), null)) {
                is RouteResult.Ok -> {}
                is RouteResult.Fail -> return r.msg
            }
        }
        save(ctx, mapOf("key" to clean))?.let { return it }
        p(ctx).edit().putString("key", clean).remove("leaves2").apply()
        hasKey.value = clean.isNotEmpty()
        leaves.value = emptyMap()
        problem.value = ""
        return null
    }

    /**
     * Computes the missing or stale leave times of a day's rides. Near rides (3 hours) are refreshed every 30 minutes
     * for live traffic; others once. [nowMin] is -1 for another day. [steps] = the drives of this person's own plan
     * (also from one place straight to the next). Safe to call often.
     */
    suspend fun refresh(ctx: Context, day: Long, rides: List<Ride>, nowMin: Int, steps: List<PlanStep> = emptyList()) {
        load(ctx)
        Places.load(ctx)
        val pr = p(ctx)
        if (System.currentTimeMillis() - pr.getLong("pulled", 0) > 6 * 3_600_000L) pull(ctx)
        val k = key(ctx)
        val h = home.value ?: return
        if (k.isBlank() || !lock.tryLock()) return
        try {
            val now = System.currentTimeMillis()
            val m = cache(ctx).toMutableMap()
            var calls = 0
            var changed = false
            val wants = (steps.filter { it.goes }.map { Want(id(day, it), it.from, it.place, it.arrive) } +
                rides.filter { needsDrive(it) }.map { Want(id(day, it), "", it.place, arriveTarget(it)) }).distinctBy { it.id }
            for (w in wants) {
                if (calls >= 10) break
                val target = w.target
                if (nowMin >= 0 && target <= nowMin) continue
                val id = w.id
                val old = m[id]
                val age = old?.let { now - it.getLong(4) } ?: Long.MAX_VALUE
                val soon = nowMin >= 0 && target - nowMin <= 180
                if (old != null && !(soon && age > 30 * 60_000L) && age < 24 * 3_600_000L) continue
                // Only places with an address a parent chose; never a guess from the activity's text.
                val spot = Places.book.value.find(w.to) ?: continue
                val start = if (w.from.isBlank()) Pt(h.lat, h.lon, "") else Places.book.value.find(w.from)?.let { Pt(it.lat, it.lon, "") } ?: continue
                val to = Pt(spot.lat, spot.lon, spot.address)
                val at = LocalDate.ofEpochDay(day).atTime(target / 60, target % 60).atZone(ZoneId.systemDefault())
                calls++
                when (val res = route(k, start, to, at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))) {
                    is RouteResult.Ok -> {
                        val l = leaveAt(target, res.travelSec, res.delaySec)
                        m[id] = JSONArray(listOf(l.leaveMin, l.travelMin, l.delayMin, l.target, now))
                        changed = true
                        problem.value = ""
                    }
                    is RouteResult.Fail -> { problem.value = res.msg; if (res.stop) break }
                }
            }
            if (changed) saveCache(ctx, m)
        } finally { lock.unlock() }
    }

    /** A place's position near home (cached; "not found" is retried after a day). */
    private suspend fun place(ctx: Context, text: String, h: Home, k: String): Pt? {
        val pr = p(ctx)
        val ck = "geo:" + text.trim()
        pr.getString(ck, null)?.let { v ->
            val parts = v.split('|')
            if (parts[0] == "none") { if (System.currentTimeMillis() - (parts.getOrNull(1)?.toLongOrNull() ?: 0) < 24 * 3_600_000L) return null }
            else return Pt(parts[0].toDouble(), parts[1].toDouble(), parts.getOrElse(2) { "" })
        }
        val pt = geocodeAndroid(ctx, text.trim(), h) ?: if (k.isBlank()) null else geocodeTomTom(text.trim(), h, k)
        pr.edit().putString(ck, if (pt == null) "none|${System.currentTimeMillis()}" else "${pt.lat}|${pt.lon}|${pt.label.replace('|', ' ')}").apply()
        return pt
    }

    /**
     * A place's position for other features (delivery pickup points): near home, or near the family's weather town.
     * Uses the same cache as the drive times.
     */
    suspend fun locate(ctx: Context, text: String): Pt? {
        load(ctx)
        WeatherRepo.load(ctx)
        val near = home.value ?: WeatherRepo.place.value?.let { Home(it.name, it.lat, it.lon) }
        return if (near == null) geocodeAndroid(ctx, text.trim(), null) else place(ctx, text, near, key(ctx))
    }

    /** How a place was found (for the settings): its address, "" when not found, null when not tried yet. */
    fun placeLabel(ctx: Context, text: String): String? {
        val v = p(ctx).getString("geo:" + text.trim(), null) ?: return null
        return if (v.startsWith("none|")) "" else v.split('|').getOrElse(2) { "" }.ifBlank { "נמצא" }
    }

    /** Forgets how places were found (after the address of an activity was corrected). */
    fun forgetPlaces(ctx: Context) {
        val e = p(ctx).edit()
        for (k in p(ctx).all.keys) if (k.startsWith("geo:")) e.remove(k)
        e.remove("leaves2").apply()
        leaves.value = emptyMap()
    }

    @Suppress("DEPRECATION")
    private suspend fun geocodeAndroid(ctx: Context, text: String, near: Home?): Pt? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        try {
            val g = Geocoder(ctx, Locale("he", "IL"))
            val list = if (near != null) g.getFromLocationName(text, 1, near.lat - 0.35, near.lon - 0.35, near.lat + 0.35, near.lon + 0.35)
            else g.getFromLocationName(text, 1)
            list?.firstOrNull()?.let { a -> Pt(a.latitude, a.longitude, a.getAddressLine(0) ?: text) }
        } catch (_: Exception) { null }
    }

    private suspend fun geocodeTomTom(text: String, near: Home, k: String): Pt? = withContext(Dispatchers.IO) {
        try {
            val url = "https://api.tomtom.com/search/2/geocode/${URLEncoder.encode(text, "UTF-8").replace("+", "%20")}.json" +
                "?key=${URLEncoder.encode(k, "UTF-8")}&limit=1&lat=${near.lat}&lon=${near.lon}&radius=40000"
            val r = JSONObject(http(url).second).getJSONArray("results").getJSONObject(0)
            val pos = r.getJSONObject("position")
            Pt(pos.getDouble("lat"), pos.getDouble("lon"), r.optJSONObject("address")?.optString("freeformAddress").orEmpty().ifBlank { text })
        } catch (_: Exception) { null }
    }

    private sealed class RouteResult {
        data class Ok(val travelSec: Int, val delaySec: Int) : RouteResult()
        /** [stop]: the same problem will hit every other ride too (key, quota, no internet). */
        data class Fail(val msg: String, val stop: Boolean) : RouteResult()
    }

    private suspend fun route(k: String, from: Pt, to: Pt, arriveAt: String?): RouteResult = withContext(Dispatchers.IO) {
        val url = "https://api.tomtom.com/routing/1/calculateRoute/${from.lat},${from.lon}:${to.lat},${to.lon}/json" +
            "?key=${URLEncoder.encode(k, "UTF-8")}&traffic=true&travelMode=car" +
            (arriveAt?.let { "&arriveAt=" + URLEncoder.encode(it, "UTF-8") } ?: "")
        try {
            val (code, body) = http(url)
            when {
                code == 403 || code == 401 -> RouteResult.Fail("TomTom לא קיבל את המפתח. בדקו שהעתקתם אותו במלואו", true)
                code == 429 -> RouteResult.Fail("נגמרה המכסה היומית החינמית של TomTom. מחר זה יחזור", true)
                code !in 200..299 -> RouteResult.Fail("TomTom ענה בשגיאה $code", false)
                else -> parseTomTom(body)?.let { RouteResult.Ok(it.first, it.second) } ?: RouteResult.Fail("לא נמצא מסלול", false)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            RouteResult.Fail("אין חיבור לאינטרנט", true)
        }
    }

    /** (HTTP code, body). */
    private fun http(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try {
            val code = c.responseCode
            val s = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to s
        } finally { c.disconnect() }
    }
}
