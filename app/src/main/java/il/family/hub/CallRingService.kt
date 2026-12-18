package il.family.hub

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Rings a family call on this phone and plays its voice message right away, at alarm volume, like a walkie-talkie.
 * Runs for a few seconds in the foreground (its notification is the call itself) and then stops.
 */
class CallRingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if (id == null) { stopSelf(startId); return START_NOT_STICKY }
        val m = ChatMsg(id, intent.getStringExtra("text").orEmpty(), intent.getStringExtra("from").orEmpty(), System.currentTimeMillis(), "call", emptyList(), emptyMap())
        val nid = Intercom.notifId(id)
        val n = Intercom.notification(this, m, Intercom.LIVE_CHANNEL)
        ServiceCompat.startForeground(
            this, nid, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        )
        scope.launch {
            try {
                Intercom.played.add(id)
                val voice = kotlinx.coroutines.withContext(Dispatchers.IO) { Intercom.voiceFile(this@CallRingService, id) }
                if (voice != null) {
                    beep()
                    Intercom.playAndWait(voice)
                    delay(1200)
                    Intercom.playAndWait(voice) // twice, in case the first time was missed
                } else {
                    alarm(5_000)
                }
            } catch (_: Exception) {
            } finally {
                ServiceCompat.stopForeground(this@CallRingService, ServiceCompat.STOP_FOREGROUND_DETACH)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun beep() {
        try {
            val t = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            t.startTone(ToneGenerator.TONE_PROP_BEEP2, 600)
            delay(900)
            t.release()
        } catch (_: Exception) { }
    }

    /** No voice message: the alarm sound for a few seconds. */
    private suspend fun alarm(ms: Long) {
        val r = try { RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)) } catch (_: Exception) { null } ?: return
        try {
            r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            r.play()
            delay(ms)
        } finally {
            r.stop()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
