package il.family.hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import il.family.hub.data.AppDb
import il.family.hub.sched.NEAR_OUT
import il.family.hub.sched.nearId
import il.family.hub.sched.nearTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.LocalDate

/**
 * Reminders by place, opt-in on each phone: passing near the pickup point of a delivery that is still waiting shows
 * its code. Uses Android geofences (the phone watches up to 100 areas itself, battery-friendly); the phone's location
 * never leaves the phone and is not stored.
 */
object Nearby {
    private const val RADIUS = 200f
    private const val MAX = 30
    val on = MutableStateFlow(false)

    private fun p(ctx: Context) = ctx.getSharedPreferences("nearby", Context.MODE_PRIVATE)
    fun load(ctx: Context) { on.value = p(ctx).getBoolean("on", false) }

    fun hasForeground(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun hasBackground(ctx: Context) = Build.VERSION.SDK_INT < 29 ||
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun ready(ctx: Context) = hasForeground(ctx) && hasBackground(ctx)

    /** The phone's name for "Allow all the time", in its own language. */
    fun allTheTimeLabel(ctx: Context): String =
        if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.backgroundPermissionOptionLabel.toString() else "כל הזמן"

    suspend fun setOn(ctx: Context, v: Boolean) {
        p(ctx).edit().putBoolean("on", v).remove("ids").remove("synced").apply()
        on.value = v
        if (v) sync(ctx, force = true) else clear(ctx)
    }

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, NearbyReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    )

    private suspend fun clear(ctx: Context) {
        try { LocationServices.getGeofencingClient(ctx).removeGeofences(pending(ctx)).await() } catch (_: Exception) { }
    }

    /**
     * Watches the pickup points of the deliveries still waiting. Called by the background worker (every 15 minutes);
     * the areas are set again when the list changes or every few hours (the phone forgets them after a restart).
     */
    @SuppressLint("MissingPermission")
    suspend fun sync(ctx: Context, force: Boolean = false) {
        load(ctx)
        if (!on.value || !ready(ctx)) return
        val waiting = AppDb.get(ctx).deliveries().waiting().filter { !it.pickupPoint.isNullOrBlank() }.take(MAX)
        val fences = mutableListOf<Geofence>()
        val now = System.currentTimeMillis()
        for (d in waiting) {
            val pt = Routes.locate(ctx, il.family.hub.parse.pickupAddress(d.pickupPoint!!)) ?: continue
            val until = (d.deadline?.let { it + 86_400_000L } ?: (now + 14 * 86_400_000L)) - now
            if (until <= 0) continue
            fences += Geofence.Builder().setRequestId("dl:" + d.hash).setCircularRegion(pt.lat, pt.lon, RADIUS)
                .setExpirationDuration(until).setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER).build()
        }
        for (t in tasks(ctx)) {
            val pt = spot(ctx, t.optString("place")) ?: continue
            val near = t.optString("near")
            fences += Geofence.Builder().setRequestId(nearId(t.optString("id"), near)).setCircularRegion(pt.first, pt.second, RADIUS)
                .setExpirationDuration(60 * 86_400_000L)
                .setTransitionTypes(if (near == NEAR_OUT) Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER).build()
        }
        val ids = fences.joinToString(",") { it.requestId }
        val pr = p(ctx)
        if (!force && ids == pr.getString("ids", null) && now - pr.getLong("synced", 0) < 4 * 3_600_000L) return
        try {
            val client = LocationServices.getGeofencingClient(ctx)
            client.removeGeofences(pending(ctx)).await()
            if (fences.isNotEmpty()) client.addGeofences(
                GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(fences).build(), pending(ctx)
            ).await()
            pr.edit().putString("ids", ids).putLong("synced", now).apply()
        } catch (_: Exception) { }
    }

    /** Open tasks that remind near a place and are mine, or anyone's to take. */
    private fun tasks(ctx: Context): List<org.json.JSONObject> = try {
        val me = Sync.deviceName(ctx).trim()
        val a = org.json.JSONArray(ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("near_tasks", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
            .filter { t -> t.optBoolean("open") || t.optString("owner").split(',').any { it.trim().equals(me, true) } }
    } catch (_: Exception) { emptyList() }

    /** The saved place a task names ("בית" = the family's home address). A free-text address has none: never guessed. */
    fun spot(ctx: Context, place: String): Pair<Double, Double>? {
        Places.load(ctx); Routes.load(ctx)
        Places.book.value.find(place)?.let { return it.lat to it.lon }
        return if (place.trim() == HOME) Routes.home.value?.let { it.lat to it.lon } else null
    }
    const val HOME = "בית"

    /** How many places are watched now (for the settings). */
    fun watched(ctx: Context): Int = p(ctx).getString("ids", "").orEmpty().split(',').count { it.isNotBlank() }

    /** A watched area was entered: shows the delivery waiting there (once a day each). */
    suspend fun entered(ctx: Context, ids: List<String>) {
        val db = AppDb.get(ctx)
        val pr = p(ctx)
        val today = LocalDate.now().toEpochDay()
        val near = ids.mapNotNull { nearTask(it) }
        if (near.isNotEmpty()) {
            // Someone may have done it a minute ago: look again before reminding (if there is internet).
            kotlinx.coroutines.withTimeoutOrNull(4_000) { FamilyChat.refreshTasks(ctx) }
            val open = tasks(ctx).associateBy { it.optString("id") }
            for ((id, how) in near) {
                val t = open[id] ?: continue
                val k = "shown_${today}_$id"
                if (pr.getBoolean(k, false)) continue
                pr.edit().putBoolean(k, true).apply()
                val place = t.optString("place")
                Notifier.show(
                    ctx, 200_000 + (id.hashCode() and 0xFFFF), "📍 " + t.optString("text").lineSequence().first(),
                    if (how == NEAR_OUT) "יצאתם מ$place" else "הגעתם ל$place", openTab = 12
                )
            }
        }
        for (id in ids.filter { it.startsWith("dl:") }) {
            val d = db.deliveries().byHash(id.removePrefix("dl:")) ?: continue
            if (d.collected) continue
            val k = "shown_${today}_$id"
            if (pr.getBoolean(k, false)) continue
            pr.edit().putBoolean(k, true).apply()
            val details = il.family.hub.parse.SmsParser.pickupDetails(d.rawText)
            val open = il.family.hub.parse.openNow(details.hours, java.time.LocalDateTime.now())?.text
            Notifier.show(
                ctx, 95_000 + (id.hashCode() and 0xFFFF), "📦 עוברים ליד נקודת האיסוף",
                listOfNotNull(open, d.carrier.ifBlank { null }, d.pickupCode?.let { "קוד $it" },
                    details.spot.ifBlank { null }, d.pickupPoint).joinToString(" · "),
                openTab = 4
            )
        }
    }
}

class NearbyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val e = GeofencingEvent.fromIntent(intent) ?: return
        if (e.hasError() || e.geofenceTransition !in listOf(Geofence.GEOFENCE_TRANSITION_ENTER, Geofence.GEOFENCE_TRANSITION_EXIT)) return
        val ids = e.triggeringGeofences?.map { it.requestId }.orEmpty()
        if (ids.isEmpty()) return
        val done = goAsync()
        bgScope.launch {
            try { Nearby.entered(ctx.applicationContext, ids) } finally { done.finish() }
        }
    }
}
