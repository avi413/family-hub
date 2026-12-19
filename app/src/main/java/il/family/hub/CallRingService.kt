package il.family.hub

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A family call on this phone.
 * RING: shows the call, makes a short sound only when the phone is not on silent/vibrate/Do Not Disturb,
 *       and fetches the recording so it is ready. PLAY: plays the recording, only after the person taps "להשמיע".
 */
class CallRingService : Service() {
    companion object {
        const val PLAY = "il.family.hub.CALL_PLAY"
        private val ready = mutableMapOf<String, File>()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if (id == null) { stopSelf(startId); return START_NOT_STICKY }
        val m = ChatMsg(id, intent.getStringExtra("text").orEmpty(), intent.getStringExtra("from").orEmpty(), System.currentTimeMillis(), "call", emptyList(), emptyMap())
        val nid = Intercom.notifId(id)
        val play = intent.action == PLAY
        ServiceCompat.startForeground(
            this, nid, Intercom.notification(this, m, Intercom.LIVE_CHANNEL, hasVoice = play, playing = play),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        )
        scope.launch {
            try {
                if (play) {
                    Intercom.played.add(id)
                    val f = ready[id] ?: withContext(Dispatchers.IO) { Intercom.voiceFile(this@CallRingService, id) }
                    if (f != null) Intercom.playAndWait(f)
                    NotificationManagerCompat.from(this@CallRingService).notify(nid, Intercom.notification(this@CallRingService, m, Intercom.LIVE_CHANNEL, hasVoice = f != null))
                } else {
                    val (f, fromParent) = withContext(Dispatchers.IO) { Intercom.callInfo(this@CallRingService, id) }
                    val sound = Intercom.maySound(this@CallRingService)
                    if (f != null) {
                        ready[id] = f
                        NotificationManagerCompat.from(this@CallRingService).notify(nid, Intercom.notification(this@CallRingService, m, Intercom.LIVE_CHANNEL, hasVoice = true))
                    }
                    if (sound && fromParent && f != null) {
                        // A parent's call: a short beep and the recording right away, at ringer volume
                        // (never on silent, vibrate or Do Not Disturb: then it waits for "להשמיע").
                        beep()
                        Intercom.played.add(id)
                        Intercom.playAndWait(f, AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    } else if (sound) chime()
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
            val t = android.media.ToneGenerator(android.media.AudioManager.STREAM_RING, 90)
            t.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 500)
            delay(800)
            t.release()
        } catch (_: Exception) { }
    }

    /** A short, clear sound at ringer volume (so silent and vibrate are respected by the volume itself too). */
    private suspend fun chime() {
        val r = try { RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)) } catch (_: Exception) { null } ?: return
        try {
            r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
            r.play()
            delay(3_000)
        } finally {
            r.stop()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
