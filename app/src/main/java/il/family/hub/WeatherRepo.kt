package il.family.hub

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import il.family.hub.sched.Wx
import il.family.hub.sched.WxDay
import il.family.hub.sched.WxHour
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The family's weather, from Open-Meteo (free, no key; CC BY 4.0, so the app shows "Open-Meteo.com" wherever the
 * weather appears). A parent picks the family's town once; it is shared through families/{code}/config/weather.
 * Each device keeps the last forecast and refreshes it at most once an hour.
 */
object WeatherRepo {
    data class Place(val name: String, val lat: Double, val lon: Double, val area: String = "")

    const val CREDIT = "מזג אוויר: Open-Meteo.com"

    val wx = MutableStateFlow<Wx?>(null)
    val place = MutableStateFlow<Place?>(null)
    /** Tips the person closed (keys include the day, so they come back only for another day). */
    val hidden = MutableStateFlow<Set<String>>(emptySet())

    private fun p(ctx: Context) = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)

    /** Loads what this device already has (no network). */
    fun load(ctx: Context) {
        val pr = p(ctx)
        if (place.value == null) pr.getString("name", null)?.let { n ->
            place.value = Place(n, pr.getFloat("lat", 0f).toDouble(), pr.getFloat("lon", 0f).toDouble())
        }
        if (wx.value == null) pr.getString("json", null)?.let { j ->
            try { wx.value = parse(j, pr.getString("used_name", null) ?: pr.getString("name", "").orEmpty(), pr.getLong("at", 0)) } catch (_: Exception) { }
        }
        if (hidden.value.isEmpty()) hidden.value = pr.getStringSet("hidden", emptySet()).orEmpty()
    }

    fun hide(ctx: Context, key: String) {
        val s = (hidden.value + key).toList().takeLast(60).toSet()
        hidden.value = s
        p(ctx).edit().putStringSet("hidden", s).apply()
    }

    private fun savePlace(ctx: Context, pl: Place?) {
        val e = p(ctx).edit()
        if (pl == null) e.remove("name").remove("lat").remove("lon").remove("json").remove("at")
        else {
            if (pl.name != place.value?.name) e.remove("json").remove("at")
            e.putString("name", pl.name).putFloat("lat", pl.lat.toFloat()).putFloat("lon", pl.lon.toFloat())
        }
        e.apply()
        if (pl?.name != place.value?.name) wx.value = null
        place.value = pl
    }

    /** Reads the family's town (set by a parent). */
    private suspend fun pullPlace(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val d = fam.collection("config").document("weather").get().await()
            val lat = d.getDouble("lat"); val lon = d.getDouble("lon"); val name = d.getString("name")
            if (name != null && lat != null && lon != null) savePlace(ctx, Place(name, lat, lon))
            p(ctx).edit().putLong("pulled", System.currentTimeMillis()).apply()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Saves the family's town for everyone. Null = ok, else a message. */
    suspend fun setPlace(ctx: Context, pl: Place): String? {
        val fam = Sync.familyRef(ctx)
        if (fam != null) try {
            fam.collection("config").document("weather").set(mapOf("name" to pl.name, "lat" to pl.lat, "lon" to pl.lon)).await()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return "השמירה נכשלה: ${e.message}" }
        savePlace(ctx, pl)
        refresh(ctx, force = true)
        return null
    }

    /** Towns matching [q] (Hebrew names when there are). */
    suspend fun search(q: String): List<Place> = withContext(Dispatchers.IO) {
        val url = "https://geocoding-api.open-meteo.com/v1/search?count=8&language=he&format=json&name=" + URLEncoder.encode(q.trim(), "UTF-8")
        val o = JSONObject(get(url))
        val a = o.optJSONArray("results") ?: return@withContext emptyList()
        (0 until a.length()).map { i ->
            val r = a.getJSONObject(i)
            Place(
                r.getString("name"), r.getDouble("latitude"), r.getDouble("longitude"),
                listOf(r.optString("admin1"), r.optString("country")).filter { it.isNotBlank() }.joinToString(", ")
            )
        }
    }

    /** Updates the forecast if it is older than an hour (or [force]). Safe to call often. */
    suspend fun refresh(ctx: Context, force: Boolean = false) {
        load(ctx)
        val pr = p(ctx)
        if (force || place.value == null || System.currentTimeMillis() - pr.getLong("pulled", 0) > 6 * 3_600_000L) pullPlace(ctx)
        val at = pr.getLong("at", 0)
        val fresh = wx.value != null && System.currentTimeMillis() - at < 3_600_000L
        // Where the weather is for: this phone's position, else the family's home, else the town a parent chose.
        val pl = where(ctx, askLocation = !fresh || force) ?: return
        val moved = pr.contains("used_lat") && pr.contains("used_lon") &&
            dist(pl.lat, pl.lon, pr.getFloat("used_lat", 0f).toDouble(), pr.getFloat("used_lon", 0f).toDouble()) > 8_000
        if (!force && !moved && fresh) return
        try {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=${pl.lat}&longitude=${pl.lon}&timezone=auto&forecast_days=8" +
                "&current=temperature_2m,weather_code" +
                "&hourly=temperature_2m,apparent_temperature,precipitation_probability,weather_code,uv_index,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,precipitation_probability_max,uv_index_max"
            val json = withContext(Dispatchers.IO) { get(url) }
            val now = System.currentTimeMillis()
            wx.value = parse(json, pl.name, now)
            pr.edit().putString("json", json).putLong("at", now)
                .putString("used_name", pl.name).putFloat("used_lat", pl.lat.toFloat()).putFloat("used_lon", pl.lon.toFloat()).apply()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Metres between two points (good enough for "did the phone go somewhere else"). */
    private fun dist(a: Double, b: Double, c: Double, d: Double): Double {
        val r = FloatArray(1)
        android.location.Location.distanceBetween(a, b, c, d, r)
        return r[0].toDouble()
    }

    /** Short name for a home address: its town (the last part, without the country) or the street. */
    private fun townOf(address: String): String {
        val parts = address.split(',').map { it.trim() }.filter { it.isNotBlank() && it != "ישראל" && it != "Israel" }
        return parts.getOrNull(parts.size - 1)?.takeIf { it.any { ch -> ch.isLetter() } } ?: address
    }

    /**
     * The place to show weather for. The phone's own position when it is allowed and known (so the weather follows
     * the person on a trip), else the home address the family already gave for drive times, else the chosen town.
     * The position is only used for this request; it is never stored beyond the last point used to decide whether
     * the phone has moved, and it is never shared.
     */
    @android.annotation.SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun where(ctx: Context, askLocation: Boolean): Place? {
        val granted = ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted && askLocation) try {
            val loc = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(ctx).lastLocation.await()
            if (loc != null && System.currentTimeMillis() - loc.time < 6 * 3_600_000L) {
                val name = withContext(Dispatchers.IO) {
                    try {
                        android.location.Geocoder(ctx, java.util.Locale("he", "IL")).getFromLocation(loc.latitude, loc.longitude, 1)
                            ?.firstOrNull()?.let { it.locality ?: it.subAdminArea }
                    } catch (_: Exception) { null }
                }
                return Place(name ?: "המיקום שלי", loc.latitude, loc.longitude).also { here.value = it }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        here.value?.takeIf { granted && !askLocation }?.let { return it }
        Routes.load(ctx)
        Routes.home.value?.let { return Place(townOf(it.address), it.lat, it.lon) }
        return place.value
    }

    /** Where this phone was last found (this run only). */
    private val here = MutableStateFlow<Place?>(null)

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun parse(json: String, name: String, at: Long): Wx {
        val o = JSONObject(json)
        val h = o.getJSONObject("hourly")
        val ht = h.getJSONArray("time")
        fun d(obj: JSONObject, k: String, i: Int) = obj.optJSONArray(k)?.optDouble(i, 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        fun n(obj: JSONObject, k: String, i: Int) = obj.optJSONArray(k)?.optInt(i, 0) ?: 0
        val hours = (0 until ht.length()).map { i ->
            val t = LocalDateTime.parse(ht.getString(i))
            WxHour(
                t.toLocalDate().toEpochDay(), t.hour * 60 + t.minute, d(h, "temperature_2m", i), d(h, "apparent_temperature", i),
                n(h, "precipitation_probability", i), n(h, "weather_code", i), d(h, "uv_index", i), d(h, "wind_speed_10m", i)
            )
        }
        val dd = o.getJSONObject("daily")
        val dt = dd.getJSONArray("time")
        val days = (0 until dt.length()).map { i ->
            WxDay(
                LocalDate.parse(dt.getString(i)).toEpochDay(), d(dd, "temperature_2m_max", i), d(dd, "temperature_2m_min", i),
                d(dd, "apparent_temperature_max", i), n(dd, "precipitation_probability_max", i), d(dd, "uv_index_max", i), n(dd, "weather_code", i)
            )
        }
        val cur = o.optJSONObject("current")
        return Wx(
            name, at, cur?.optDouble("temperature_2m", 0.0) ?: 0.0, cur?.optInt("weather_code", 0) ?: 0, hours, days
        )
    }
}

/**
 * Opens the phone's map or navigation app (Waze, Google Maps…; the person's choice) on a place. Falls back to Waze's
 * web link when no app handles map addresses.
 */
fun navigateTo(ctx: Context, place: String) {
    val q = Uri.encode(place.trim())
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$q&navigate=yes&utm_source=family-hub")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { }
    }
}
