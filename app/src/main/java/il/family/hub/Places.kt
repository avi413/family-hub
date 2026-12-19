package il.family.hub

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import il.family.hub.data.Activity
import il.family.hub.data.AppDb
import il.family.hub.sched.PlaceBook
import il.family.hub.sched.SchoolWay
import il.family.hub.sched.Spot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * The family's saved places (school, kindergarten, clubs…) with addresses a parent picked from search results, and
 * each child's way to school. Kept in families/{code}/config/places {list: {id: {name, address, lat, lon}},
 * school: {child: {place, drop, pickup}}}; cached on the device.
 */
object Places {
    val book = MutableStateFlow(PlaceBook())
    private var loaded = false

    private fun p(ctx: Context) = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)
    private suspend fun doc(ctx: Context) = Sync.familyRef(ctx)?.collection("config")?.document("places")

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try { book.value = parse(toMap(JSONObject(p(ctx).getString("json", "{}")!!))) } catch (_: Exception) { }
    }

    suspend fun pull(ctx: Context) {
        load(ctx)
        val d = doc(ctx) ?: return
        try {
            val m = d.get().await().data ?: emptyMap()
            p(ctx).edit().putString("json", JSONObject(m).toString()).putLong("pulled", System.currentTimeMillis()).apply()
            book.value = parse(m)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Pulls when the copy on this device is older than [maxAgeMs]. */
    suspend fun pullIfOld(ctx: Context, maxAgeMs: Long = 30 * 60_000L) {
        load(ctx)
        if (System.currentTimeMillis() - p(ctx).getLong("pulled", 0) > maxAgeMs) pull(ctx)
    }

    @Suppress("UNCHECKED_CAST")
    private fun parse(m: Map<String, Any?>): PlaceBook {
        val list = (m["list"] as? Map<String, Any?>).orEmpty().mapNotNull { (id, v) ->
            val o = v as? Map<String, Any?> ?: return@mapNotNull null
            val lat = (o["lat"] as? Number)?.toDouble() ?: return@mapNotNull null
            val lon = (o["lon"] as? Number)?.toDouble() ?: return@mapNotNull null
            Spot(id, o["name"] as? String ?: return@mapNotNull null, o["address"] as? String ?: "", lat, lon)
        }.sortedBy { it.name }
        val school = (m["school"] as? Map<String, Any?>).orEmpty().mapNotNull { (child, v) ->
            val o = v as? Map<String, Any?> ?: return@mapNotNull null
            child to SchoolWay(o["place"] as? String ?: "", o["drop"] as? String ?: il.family.hub.sched.NONE, o["pickup"] as? String ?: il.family.hub.sched.NONE)
        }.toMap()
        return PlaceBook(list, school)
    }

    private fun toMap(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { k ->
        when (val v = o.get(k)) {
            is JSONObject -> toMap(v)
            is JSONArray -> null
            JSONObject.NULL -> null
            else -> v
        }
    }

    private suspend fun write(ctx: Context, data: Map<String, Any>): String? {
        val d = doc(ctx) ?: return "קודם מחברים את המשפחה"
        return try { d.set(data, SetOptions.merge()).await(); pull(ctx); null }
        catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    /**
     * Saves a place for the whole family. When it was renamed, activities and ways to school that used the old name
     * move to the new one. Null = ok, else a message.
     */
    suspend fun saveSpot(ctx: Context, s: Spot, oldName: String? = null): String? {
        val id = s.id.ifBlank { UUID.randomUUID().toString().take(10) }
        val err = write(ctx, mapOf("list" to mapOf(id to mapOf("name" to s.name.trim(), "address" to s.address, "lat" to s.lat, "lon" to s.lon))))
        if (err != null) return err
        if (oldName != null && !oldName.trim().equals(s.name.trim(), true)) rename(ctx, oldName, s.name.trim())
        return null
    }

    suspend fun deleteSpot(ctx: Context, s: Spot): String? {
        val d = doc(ctx) ?: return "קודם מחברים את המשפחה"
        return try { d.update(FieldPath.of("list", s.id), FieldValue.delete()).await(); pull(ctx); null }
        catch (e: CancellationException) { throw e } catch (e: Exception) { "המחיקה נכשלה: ${e.message}" }
    }

    suspend fun setSchool(ctx: Context, child: String, w: SchoolWay): String? =
        write(ctx, mapOf("school" to mapOf(child.trim() to mapOf("place" to w.place, "drop" to w.drop, "pickup" to w.pickup))))

    /**
     * Merges places that are one: [keep] gets [newName] (when different), every activity and way to school that used one
     * of [others] moves to it, and [others] are deleted. Null = ok, else a message.
     */
    suspend fun merge(ctx: Context, keep: Spot, others: List<Spot>, newName: String): String? {
        val name = newName.trim().ifEmpty { keep.name.trim() }
        val err = saveSpot(ctx, keep.copy(name = name), keep.name)
        if (err != null) return err
        for (o in others) {
            if (o.id == keep.id) continue
            rename(ctx, o.name, name)
            deleteSpot(ctx, o)?.let { return it }
        }
        return null
    }

    private suspend fun rename(ctx: Context, old: String, new: String) {
        for (a in AppDb.get(ctx).activities().everything()) if (a.place.trim().equals(old.trim(), true)) ScheduleActions.saveActivity(ctx, a.copy(place = new))
        for ((child, w) in book.value.school) if (w.place.trim().equals(old.trim(), true)) setSchool(ctx, child, w.copy(place = new))
    }

    /**
     * Sends an activity to a saved place (its place text becomes the place's name). A kindergarten/after-school frame
     * moves on all its days; a child's school rides change the way to school.
     */
    suspend fun assign(ctx: Context, a: Activity, name: String) {
        if (a.key.startsWith("school-")) {
            val child = a.key.removePrefix("school-")
            setSchool(ctx, child, (book.value.schoolOf(child) ?: SchoolWay()).copy(place = name))
            return
        }
        val all = AppDb.get(ctx).activities().everything()
        val group = if (a.key.startsWith("frame-")) a.key.substringBeforeLast("-") + "-" else null
        val targets = if (group != null) all.filter { it.key.startsWith(group) } else listOfNotNull(all.firstOrNull { it.key == a.key })
        for (t in targets) ScheduleActions.saveActivity(ctx, t.copy(place = name))
    }

    /** Where to look first: near home, else near the family's weather town. */
    private fun near(ctx: Context): Pair<Double, Double>? {
        Routes.load(ctx); WeatherRepo.load(ctx)
        return Routes.home.value?.let { it.lat to it.lon } ?: WeatherRepo.place.value?.let { it.lat to it.lon }
    }

    /** Addresses that match [q], best first (up to 5), for the parent to choose from. */
    @Suppress("DEPRECATION")
    suspend fun search(ctx: Context, q: String): List<Spot> = withContext(Dispatchers.IO) {
        val text = q.trim()
        if (text.length < 2 || !Geocoder.isPresent()) return@withContext emptyList()
        val g = Geocoder(ctx, Locale("he", "IL"))
        val c = near(ctx)
        val list = try {
            (if (c != null) g.getFromLocationName(text, 5, c.first - 0.5, c.second - 0.5, c.first + 0.5, c.second + 0.5) else null)
                ?.takeIf { it.isNotEmpty() } ?: g.getFromLocationName(text, 5)
        } catch (_: Exception) { null }
        list.orEmpty().map { a -> Spot("", "", a.getAddressLine(0) ?: text, a.latitude, a.longitude) }
            .distinctBy { it.address }
    }

    /** The phone's position now, with its address (needs the location permission). */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    suspend fun here(ctx: Context): Spot? = try {
        val loc = LocationServices.getFusedLocationProviderClient(ctx).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
            ?: return null
        val addr = withContext(Dispatchers.IO) {
            try { Geocoder(ctx, Locale("he", "IL")).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.getAddressLine(0) } catch (_: Exception) { null }
        }
        Spot("", "", addr ?: "%.5f, %.5f".format(Locale.US, loc.latitude, loc.longitude), loc.latitude, loc.longitude)
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}
