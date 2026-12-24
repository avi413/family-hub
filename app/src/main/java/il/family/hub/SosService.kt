package il.family.hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Keeps the emergency listener running with the screen off.
 * Standby: Bluetooth Low Energy only, no GPS; wakes to full mode when a family message arrives or after 5 minutes
 * without internet. Full: every radio, GPS every minute and my position every 5 minutes.
 */
class SosService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var fullJobs: Job? = null
    private var watchers = false
    private var bg = false
    private val loc = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { Sos.myLoc.value = it } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { Sos.end(this); return START_NOT_STICKY }
        val wanted = intent?.getStringExtra("mode") ?: if (Sos.mode.value == "off") "standby" else Sos.mode.value
        bg = intent?.getBooleanExtra("bg", false) ?: true
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("sos_v1", "מצב חירום", NotificationManager.IMPORTANCE_LOW))
            // Standby sits there all day: a silent, collapsed notification (Android requires one for a background service).
            nm.createNotificationChannel(NotificationChannel("sos_standby_v1", "כוננות חירום (שקט)", NotificationManager.IMPORTANCE_MIN))
        }
        // Never go back from full to standby by a later standby request (only "end" does that).
        val target = if (Sos.mode.value == "full" && wanted == "standby" && intent?.getBooleanExtra("force", false) != true) "full" else wanted
        if (!foreground(target)) return START_NOT_STICKY
        Sos.load(this)
        if (target == "full") full() else standbyMode()
        if (!watchers) {
            watchers = true
            scope.launch { Mesh.peers.collect { if (Sos.mode.value == "full") nm.notify(98_001, note(it.size)) } }
            // A call for help (or a family-wide start) wakes a phone on standby.
            scope.launch { Sos.wantFull.drop(1).collect { if (Sos.mode.value == "standby") upgrade("🆘 מישהו במשפחה צריך עזרה") } }
            // On standby without the quiet automatic mode: 5 minutes without internet → emergency mode, once.
            scope.launch {
                var offline = 0
                var online = 0
                while (true) {
                    delay(60_000)
                    offline = if (Sos.online(this@SosService)) 0 else offline + 1
                    if (Sos.mode.value == "standby" && offline == 5 && Sos.standby.value && !Sos.autoRun && !Sos.outing()) upgrade("🆘 אין אינטרנט כבר 5 דקות: מצב חירום הופעל")
                    online = if (offline == 0) online + 1 else 0
                    // A family phone without internet is near: keep helping it.
                    if (Shout.nearRecently()) online = 0
                    // Full power with internet back for 10 minutes and nobody asked for help in the last hour: it is
                    // over, back to quiet (no phone should keep GPS and every radio on for nothing).
                    if (Sos.mode.value == "full" && online >= 10 && Sos.msgs.value.none { (it.kind == "help" || it.kind == "start") && System.currentTimeMillis() - it.at < 3_600_000L }) {
                        Sos.end(this@SosService); if (!Sos.outing()) break else continue
                    }
                    // Listening only because the internet went away: stop 10 minutes after it is back (in the
                    // meantime this phone also carries nearby phones' messages to the cloud).
                    // Without internet a phone keeps listening (also after Android restarted the service).
                    if (online < 10 && (Sos.autoRun || offline > 0)) continue
                    Sos.autoRun = false
                    if (Sos.mode.value == "standby" && !Sos.outing()) { Sos.autoRun = false; Sos.stop(this@SosService); break }
                }
            }
        }
        return START_STICKY
    }

    /** Puts the service in the foreground with the types it is allowed now. */
    private fun foreground(target: String): Boolean {
        var types = 0
        if (Build.VERSION.SDK_INT >= 29) {
            if (Sos.meshAllowed(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val bgLoc = Build.VERSION.SDK_INT < 29 || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (target == "full" && Sos.locationAllowed(this) && (!bg || bgLoc)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        Sos.mode.value = target
        return try {
            ServiceCompat.startForeground(this, 98_001, note(Mesh.peers.value.size), types)
            Sos.active.value = true
            true
        } catch (e: Exception) {
            Sos.problem.value = "לא הצלחתי להפעיל ברקע: ${e.message}"
            Sos.active.value = false
            Sos.mode.value = "off"
            stopSelf()
            false
        }
    }

    private fun standbyMode() {
        fullJobs?.cancel(); fullJobs = null
        stopGps()
        Mesh.start(this, lowPower = true)?.let { Sos.problem.value = it }
        // Without internet the shout is the main way to talk: listen at full speed (it stops once the internet is back).
        Shout.start(this, lowPower = Sos.online(this))
        Tags.background(this)
    }

    @SuppressLint("MissingPermission")
    private fun full() {
        Mesh.start(this, lowPower = false)?.let { Sos.problem.value = it }
        Shout.start(this, lowPower = false)
        Tags.background(this)
        if (Sos.locationAllowed(this)) try {
            LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 60_000L).setMinUpdateIntervalMillis(20_000L).build(), loc, Looper.getMainLooper()
            )
        } catch (_: Exception) { }
        if (fullJobs == null) fullJobs = scope.launch {
            while (true) {
                delay(5 * 60_000L)
                // A quiet phone goes back to standby by itself: nobody has to end an emergency that was only a test.
                if (Sos.calmFor(this@SosService)) { Sos.end(this@SosService); break }
                try { Sos.send(this@SosService, "loc") } catch (_: Exception) { }
            }
        }
    }

    private fun upgrade(why: String) {
        if (!foreground("full")) return
        full()
        Sos.loud(this, 98_003, why, "הטלפון עבר למצב חירום. לחצו לפתיחה")
    }

    private fun stopGps() {
        try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(loc) } catch (_: Exception) { }
    }

    private fun note(peers: Int): android.app.Notification {
        val full = Sos.mode.value == "full"
        return NotificationCompat.Builder(this, if (full) "sos_v1" else "sos_standby_v1")
            .setPriority(if (full) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_MIN)
            .setSilent(!full)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (full) "📡 קשר בלי קליטה פעיל" else if (Sos.autoRun) "📡 קשר בלי קליטה" else "🛡 מקשיב ברקע")
            .setContentText(
                when {
                    !full && Sos.autoRun -> "אין אינטרנט: ההודעות עוברות דרך טלפונים קרובים"
                    !full -> "פעילה ברקע"
                    peers > 0 -> "מחובר ל-$peers טלפונים קרובים"
                    full -> "מקשיב לטלפונים קרובים. נכבה לבד כשהאינטרנט חוזר"
                    else -> "מקשיב לטלפונים של המשפחה בחיסכון בסוללה"
                }
            )
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 99, Intent(this, MainActivity::class.java).putExtra("tab", 99), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .apply { if (full) addAction(0, "סיום", PendingIntent.getService(this@SosService, 98, Intent(this@SosService, SosService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)) }
            .build()
    }

    override fun onDestroy() {
        Mesh.stop()
        Shout.stop()
        Tags.stopScan(this)
        stopGps()
        scope.cancel()
        Sos.active.value = false
        Sos.mode.value = "off"
        super.onDestroy()
    }
}

/** After a restart the phone goes back on standby (Android lets an app start this after boot). */
class SosBootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try { Sos.ensureStandby(ctx.applicationContext, bg = true); Sos.autoCheck(ctx.applicationContext, bg = true) } catch (_: Exception) { }
    }
}
