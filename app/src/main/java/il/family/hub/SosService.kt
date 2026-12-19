package il.family.hub

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps emergency mode running with the screen off: nearby phones, GPS position and a position update every 5 minutes. */
class SosService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loc = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { Sos.myLoc.value = it } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { Sos.stop(this); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("sos_v1", "מצב חירום", NotificationManager.IMPORTANCE_LOW))
        var types = 0
        if (Build.VERSION.SDK_INT >= 29) {
            if (Sos.meshAllowed(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (Sos.locationAllowed(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        try {
            ServiceCompat.startForeground(this, 98_001, note(0), types)
        } catch (e: Exception) {
            Sos.problem.value = "לא הצלחתי להפעיל ברקע: ${e.message}"
            Sos.active.value = false
            stopSelf(); return START_NOT_STICKY
        }
        Sos.active.value = true
        Sos.load(this)
        Mesh.start(this)?.let { Sos.problem.value = it }
        if (Sos.locationAllowed(this)) try {
            LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 60_000L).setMinUpdateIntervalMillis(20_000L).build(), loc, Looper.getMainLooper()
            )
        } catch (_: Exception) { }
        scope.launch { Mesh.peers.collect { nm.notify(98_001, note(it.size)) } }
        scope.launch { while (true) { delay(5 * 60_000L); try { Sos.send(this@SosService, "loc") } catch (_: Exception) { } } }
        return START_STICKY
    }

    private fun note(peers: Int) = NotificationCompat.Builder(this, "sos_v1")
        .setSmallIcon(android.R.drawable.ic_dialog_alert)
        .setContentTitle("🆘 מצב חירום פעיל")
        .setContentText(if (peers == 0) "מחפש מכשירים של המשפחה בסביבה…" else "מחובר ל-$peers מכשירים של המשפחה")
        .setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 99, Intent(this, MainActivity::class.java).putExtra("tab", 99), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .addAction(0, "סיום", PendingIntent.getService(this, 98, Intent(this, SosService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onDestroy() {
        Mesh.stop()
        try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(loc) } catch (_: Exception) { }
        scope.cancel()
        Sos.active.value = false
        super.onDestroy()
    }
}
