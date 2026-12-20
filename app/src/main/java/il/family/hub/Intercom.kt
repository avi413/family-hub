package il.family.hub

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.RingtoneManager
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.io.File

/**
 * Calling a family member who doesn't hear you at home: their phone rings like an alarm and shows a full-screen
 * call, optionally with a short voice message (push-to-talk). Delivered through the chat (kind "call").
 */
object Intercom {
    const val CHANNEL = "calls_v2"

    const val LIVE_CHANNEL = "calls_live_v1"

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("calls_v1") // the old one rang even on silent
        if (nm.getNotificationChannel(LIVE_CHANNEL) == null) nm.createNotificationChannel(
            NotificationChannel(LIVE_CHANNEL, "קריאות מבני משפחה", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "קריאה מבן משפחה: צליל קצר (לא במצב שקט או רטט), וההקלטה מושמעת רק אחרי לחיצה."
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 250, 600)
            }
        )
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "קריאות (גיבוי)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "כשאי אפשר להשמיע צליל מיוחד: התראה רגילה שמכבדת מצב שקט ורטט."
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 250, 600)
            }
        )
    }

    /** True when the phone may make sound now: not on silent or vibrate, and not in Do Not Disturb. */
    fun maySound(ctx: Context): Boolean {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val dnd = Build.VERSION.SDK_INT >= 23 && nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        return am?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL && !dnd
    }

    fun notifId(id: String) = 63_000 + (id.hashCode() and 0xFFF)

    private fun norm(x: String) = x.trim().lowercase()

    /** The names this phone answers to: "who am I" in settings, the phone's name and the Google account's name. */
    fun myNames(ctx: Context): List<String> {
        val p = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
        val acc = try { Account.name() } catch (_: Exception) { "" }
        return listOf(p.getString("me_name", null).orEmpty(), Sync.deviceName(ctx), acc)
            .map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }

    /** True when a call to [to] is for this phone. A first name alone also counts ("אבי" for "אבי כהן"). */
    fun isForMe(ctx: Context, to: List<String>): Boolean {
        val mine = myNames(ctx).map(::norm)
        val firsts = mine.map { it.substringBefore(' ') }
        return to.map(::norm).any { t -> t in mine || t.substringBefore(' ') in firsts }
    }

    internal fun notification(ctx: Context, m: ChatMsg, channel: String, hasVoice: Boolean = false, playing: Boolean = false): android.app.Notification {
        val nid = notifId(m.id)
        val open = Intent(ctx, CallActivity::class.java)
            .putExtra("id", m.id).putExtra("from", m.from).putExtra("text", m.text).putExtra("nid", nid)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, nid, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun reply(code: Int, text: String) = PendingIntent.getBroadcast(
            ctx, nid * 10 + code,
            Intent(ctx, CallReplyReceiver::class.java).putExtra("nid", nid).putExtra("text", text).putExtra("from", m.from),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("📣 ${m.from} קורא/ת לך")
            .setContentText(if (hasVoice) m.text + " · 🎙 יש הקלטה" else m.text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        if (hasVoice) {
            val play = PendingIntent.getForegroundService(
                ctx, nid * 10 + 3,
                Intent(ctx, CallRingService::class.java).setAction(CallRingService.PLAY)
                    .putExtra("id", m.id).putExtra("from", m.from).putExtra("text", m.text),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            b.addAction(0, if (playing) "🔊 משמיע…" else "▶ להשמיע", play)
        }
        // Android shows three answers at most: "heard it" and "coming" always, "5 more minutes" when there is room.
        b.addAction(0, "👍 שמעתי", reply(3, "👍 שמעתי"))
        b.addAction(0, "🏃 אני בא/ה", reply(1, "🏃 אני בא/ה"))
        if (!hasVoice) b.addAction(0, "⏱ עוד 5 דקות", reply(2, "⏱ עוד 5 דקות"))
        return b.build()
    }

    /** A call for this phone: a short sound (not on silent/vibrate), and the recording plays only after a tap. */
    fun ring(ctx: Context, m: ChatMsg) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val started = try {
            androidx.core.content.ContextCompat.startForegroundService(
                ctx, Intent(ctx, CallRingService::class.java).putExtra("id", m.id).putExtra("from", m.from).putExtra("text", m.text)
            )
            true
        } catch (_: Exception) {
            false // Android does not allow it from the background right now: a loud notification instead.
        }
        if (!started) NotificationManagerCompat.from(ctx).notify(notifId(m.id), notification(ctx, m, CHANNEL))
    }

    /** Calls whose voice is playing or was played by the ring service (the call screen then does not repeat it). */
    val played = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Sends a call to [to]. Returns a line for the sender, starting with ✓ when the call went out. */
    suspend fun call(ctx: Context, to: List<String>, text: String, audio: File?): String {
        val fam = Sync.familyRef(ctx) ?: return "הקריאה לא נשלחה. אין חיבור"
        // No internet: the call goes through nearby phones (with its recording when it is short enough), instead of
        // waiting forever for the cloud. It lands in the chat as soon as any phone has internet.
        if (!Sos.online(ctx) && Sos.key(ctx) != null) {
            val who = to.joinToString(", ")
            if (Sos.mode.value == "off") { Sos.autoRun = true; Sos.start(ctx, full = false) }
            val label = "📞 קריאה ל" + who.ifBlank { "כולם" } + text.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
            val sec = audio?.let { f -> try { android.media.MediaMetadataRetriever().run { setDataSource(f.path); val d = extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L; release(); (d / 1000).toInt() } } catch (_: Exception) { 0 } } ?: 0
            val viaVoice = audio != null && Sos.sendVoice(ctx, audio, sec, label) != null
            if (!viaVoice) Sos.send(ctx, "msg", label)
            val near = nearNow()
            return if (near.isEmpty()) "📡 אין אינטרנט ואין טלפון קרוב: הקריאה תצא כשיהיה" else "✓ נקרא ל$who בלי אינטרנט, דרך " + near.joinToString(", ")
        }
        var voiceId = ""
        var voiceError = ""
        if (audio != null && audio.length() in 1..600_000) {
            try {
                val ref = fam.collection("voice").document()
                ref.set(
                    mapOf(
                        "data" to Base64.encodeToString(audio.readBytes(), Base64.NO_WRAP), "mime" to "audio/mp4",
                        "at" to System.currentTimeMillis(), "from" to Sync.deviceName(ctx)
                    )
                ).await()
                voiceId = ref.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                voiceError = e.message.orEmpty()
            }
        }
        // A parent's call is played at once on the child's phone; anyone else's waits for a tap.
        val role = if (Access.role.value.canEdit()) "parent" else "child"
        val extra = mutableMapOf<String, Any>("fromRole" to role)
        if (voiceId.isNotEmpty()) extra["voiceId"] = voiceId
        val ok = FamilyChat.send(ctx, text, kind = "call", to = to, extra = extra)
        val who = to.joinToString(", ")
        return when {
            !ok -> "הקריאה לא נשלחה. בדקו חיבור"
            audio != null && voiceId.isEmpty() -> "✓ נקרא ל$who, אבל בלי ההקלטה ($voiceError)"
            voiceId.isNotEmpty() -> "✓ נקרא ל$who עם הקלטה"
            else -> "✓ נקרא ל$who"
        }
    }

    /** The voice clip of a call, saved to a temporary file (null when there is none). */
    suspend fun voiceFile(ctx: Context, chatId: String): File? = callInfo(ctx, chatId).first

    /** The call's recording (null when there is none) and whether a parent made the call. */
    suspend fun callInfo(ctx: Context, chatId: String): Pair<File?, Boolean> {
        val fam = Sync.familyRef(ctx) ?: return null to false
        return try {
            val doc = fam.collection("chat").document(chatId).get().await()
            val parent = doc.getString("fromRole") == "parent"
            val vid = doc.getString("voiceId")?.takeIf { it.isNotBlank() } ?: return null to parent
            val data = fam.collection("voice").document(vid).get().await().getString("data") ?: return null to parent
            File(ctx.cacheDir, "voice_$vid.m4a").apply { writeBytes(Base64.decode(data, Base64.DEFAULT)) } to parent
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null to false
        }
    }

    /** Plays a clip (media volume) and returns when it ends (or after 20 seconds). */
    suspend fun playAndWait(file: File, usage: Int = AudioAttributes.USAGE_MEDIA) {
        val mp = play(file, usage) ?: return
        try {
            kotlinx.coroutines.withTimeoutOrNull(20_000) {
                kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c ->
                    mp.setOnCompletionListener { if (c.isActive) c.resumeWith(Result.success(Unit)) }
                    mp.setOnErrorListener { _, _, _ -> if (c.isActive) c.resumeWith(Result.success(Unit)); true }
                }
            }
        } finally {
            mp.release()
        }
    }

    fun play(file: File, usage: Int = AudioAttributes.USAGE_MEDIA): MediaPlayer? = try {
        MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setDataSource(file.absolutePath)
            prepare()
            start()
        }
    } catch (_: Exception) {
        null
    }
}

/** Records a short voice message while the button is held. */
class VoiceRecorder(private val ctx: Context, private val maxMs: Int = 15_000, private val bitRate: Int = 32_000) {
    private var rec: MediaRecorder? = null
    var file: File? = null
        private set
    private var started = 0L

    fun start(): Boolean = try {
        val f = File(ctx.cacheDir, "call_${System.currentTimeMillis()}.m4a")
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(16_000)
        r.setAudioEncodingBitRate(bitRate)
        r.setMaxDuration(maxMs)
        r.setOutputFile(f.absolutePath)
        r.prepare()
        r.start()
        rec = r
        file = f
        started = System.currentTimeMillis()
        true
    } catch (_: Exception) {
        rec = null
        false
    }

    /** Milliseconds recorded so far (0 when not recording). */
    fun elapsed(): Long = if (rec == null) 0L else System.currentTimeMillis() - started

    /** Throws the recording away. */
    fun cancel() {
        val r = rec ?: return
        rec = null
        try { r.stop() } catch (_: Exception) { }
        try { r.release() } catch (_: Exception) { }
        file?.delete()
    }

    /** Stops and returns the clip, or null when it was too short to be a message. */
    fun stop(): File? {
        val r = rec ?: return null
        rec = null
        val long = System.currentTimeMillis() - started >= 600
        return try {
            r.stop()
            r.release()
            if (long) file else null
        } catch (_: Exception) {
            // After the maximum length the recorder has already stopped by itself; the file is still good.
            try { r.release() } catch (_: Exception) { }
            file?.takeIf { long && it.length() > 0 }
        }
    }
}
