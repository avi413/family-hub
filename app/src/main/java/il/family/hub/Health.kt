package il.family.hub

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import org.json.JSONArray

/**
 * The admin's view of each phone. Crashes and usage go to the Firebase console (Crashlytics, Analytics); what the
 * console can't tell (is this phone's app up to date, are its notifications on, does the calendar sync) each phone
 * writes to families/{code}/health/{uid}, readable by the admin only. No names of places, codes or locations.
 */
object Health {
    private const val KEEP = 5
    private fun p(ctx: Context) = ctx.getSharedPreferences("health", Context.MODE_PRIVATE)

    /** Something went wrong that the person may not notice: kept for the admin (last [KEEP]) and sent to Crashlytics. */
    fun error(ctx: Context, where: String, e: Throwable) {
        if (e is CancellationException) return
        // No internet is not a fault of the app.
        if (e is java.io.IOException) return
        if (e is com.google.firebase.firestore.FirebaseFirestoreException &&
            e.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE) return
        try { FirebaseCrashlytics.getInstance().recordException(RuntimeException(where, e)) } catch (_: Exception) { }
        try {
            val line = "${System.currentTimeMillis()}\t$where\t${(e.message ?: e.javaClass.simpleName).take(120)}"
            val list = errors(ctx).toMutableList()
            list.add(0, line)
            p(ctx).edit().putString("errors", JSONArray(list.take(KEEP)).toString()).apply()
        } catch (_: Exception) { }
    }

    fun errors(ctx: Context): List<String> = try {
        val a = JSONArray(p(ctx).getString("errors", "[]"))
        (0 until a.length()).map { a.getString(it) }
    } catch (_: Exception) { emptyList() }

    /** Which screen is open, for the usage numbers in the Firebase console (one activity holds every tab). */
    fun screen(ctx: Context, name: String) {
        try {
            FirebaseAnalytics.getInstance(ctx).logEvent(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, name)
            })
        } catch (_: Exception) { }
    }

    private fun report(ctx: Context): Map<String, Any> {
        val gcal = ctx.getSharedPreferences("gcal", Context.MODE_PRIVATE)
        val hub = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
        Access.load(ctx)
        return mapOf(
            "name" to Sync.deviceName(ctx),
            "me" to Alerts.meKey(ctx).orEmpty(),
            "role" to (Access.role.value?.key ?: ""),
            "tv" to Access.display(ctx),
            "version" to BuildConfig.VERSION_CODE,
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            "android" to Build.VERSION.RELEASE,
            "notif" to NotificationManagerCompat.from(ctx).areNotificationsEnabled(),
            "battery" to Sos.unrestricted(ctx),
            "cal" to gcal.getBoolean("on", false),
            "calStatus" to gcal.getString("status", "").orEmpty().take(100),
            "offline" to (Sos.autoOn(ctx) && Sos.meshAllowed(ctx)),
            "push" to hub.getString("push_received", "").orEmpty().take(60),
            "errors" to errors(ctx)
        )
    }

    /** Writes this phone's report when something changed, or once an hour so "last seen" stays fresh. */
    suspend fun publish(ctx: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val fam = Sync.familyRef(ctx) ?: return
        try {
            try { FirebaseCrashlytics.getInstance().setCustomKey("role", Access.role.value?.key ?: "") } catch (_: Exception) { }
            val r = report(ctx)
            val hash = r.toString().hashCode()
            val now = System.currentTimeMillis()
            if (p(ctx).getInt("hash", 0) == hash && now - p(ctx).getLong("at", 0) < 60 * 60_000L) return
            fam.collection("health").document(uid).set(r + ("at" to now)).await()
            p(ctx).edit().putInt("hash", hash).putLong("at", now).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    data class Device(
        val uid: String, val name: String, val me: String, val role: String, val tv: Boolean, val version: Int,
        val model: String, val android: String, val notif: Boolean, val battery: Boolean, val cal: Boolean,
        val calStatus: String, val offline: Boolean, val push: String, val errors: List<String>, val at: Long
    )

    /** Every phone's report (admin only). Null = not allowed or no connection. */
    suspend fun all(ctx: Context): List<Device>? {
        val fam = Sync.familyRef(ctx) ?: return null
        return try {
            fam.collection("health").get().await().documents.map { d ->
                Device(
                    d.id, d.getString("name").orEmpty(), d.getString("me").orEmpty(), d.getString("role").orEmpty(),
                    d.getBoolean("tv") == true, (d.getLong("version") ?: 0L).toInt(), d.getString("model").orEmpty(),
                    d.getString("android").orEmpty(), d.getBoolean("notif") != false, d.getBoolean("battery") == true,
                    d.getBoolean("cal") == true, d.getString("calStatus").orEmpty(), d.getBoolean("offline") == true,
                    d.getString("push").orEmpty(),
                    (d.get("errors") as? List<*>).orEmpty().filterIsInstance<String>(), d.getLong("at") ?: 0L
                )
            }.sortedByDescending { it.at }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
    }
}
