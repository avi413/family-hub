package il.family.hub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

/** Voice messages in the family chat, and replaying the recordings of calls. One clip plays at a time. */
object Voice {
    /** Up to 2 minutes at 24 kb/s ≈ 360 KB (≈ 480 KB as text), well under Firestore's 1 MB per document. */
    const val MAX_MS = 120_000
    const val BIT_RATE = 24_000
    const val MAX_BYTES = 700_000L
    /** Walkie-talkie between nearby phones: 15 seconds at 16 kb/s ≈ 30 KB, so it hops quickly even over Bluetooth. */
    const val MESH_MS = 15_000
    const val MESH_BIT_RATE = 16_000
    const val MESH_MAX_BYTES = 60_000L

    /** The clip that plays now ("" = none), and how far it got (0..1). */
    val playing = MutableStateFlow("")
    val progress = MutableStateFlow(0f)
    val loading = MutableStateFlow("")
    private var player: MediaPlayer? = null

    fun len(sec: Int) = "%d:%02d".format(sec / 60, sec % 60)

    fun cached(ctx: Context, voiceId: String) = File(ctx.cacheDir, "voice_$voiceId.m4a")

    /** The recording as a local file: from the cache, else downloaded once. */
    suspend fun file(ctx: Context, voiceId: String): File? {
        val f = cached(ctx, voiceId)
        if (f.exists() && f.length() > 0) return f
        val fam = Sync.familyRef(ctx) ?: return null
        return try {
            val data = fam.collection("voice").document(voiceId).get().await().getString("data") ?: return null
            f.apply { writeBytes(Base64.decode(data, Base64.DEFAULT)) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    fun stop() {
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        playing.value = ""
        progress.value = 0f
    }

    /** Plays [voiceId] (or stops it when it is the one playing). Returns an error line, or null. */
    suspend fun toggle(ctx: Context, voiceId: String): String? {
        if (playing.value == voiceId) { stop(); return null }
        stop()
        loading.value = voiceId
        val f = withContext(Dispatchers.IO) { file(ctx, voiceId) }
        loading.value = ""
        if (f == null) return "ההקלטה לא נטענה. בדקו חיבור"
        val mp = try {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setDataSource(f.absolutePath)
                prepare()
                setOnCompletionListener { if (player === it) stop() }
                start()
            }
        } catch (_: Exception) { return "אי אפשר להשמיע את ההקלטה" }
        player = mp
        playing.value = voiceId
        bgScope.launch(Dispatchers.Main) {
            while (player === mp && playing.value == voiceId) {
                progress.value = try { if (mp.duration > 0) mp.currentPosition.toFloat() / mp.duration else 0f } catch (_: Exception) { 0f }
                delay(200)
            }
        }
        return null
    }
}

/** A voice message or a call's clip in a bubble: ▶/⏸, progress, length. */
@Composable
fun VoiceRow(voiceId: String, sec: Int, tint: Color) {
    val ctx = LocalContext.current
    val playing by Voice.playing.collectAsState()
    val progress by Voice.progress.collectAsState()
    val loading by Voice.loading.collectAsState()
    var err by remember { mutableStateOf("") }
    val on = playing == voiceId
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 200.dp)) {
        FilledIconButton(onClick = { bgScope.launch(Dispatchers.Main) { err = Voice.toggle(ctx, voiceId).orEmpty() } }) {
            Text(if (loading == voiceId) "…" else if (on) "⏸" else "▶", fontSize = 18.sp)
        }
        Spacer(Modifier.width(8.dp))
        LinearProgressIndicator(progress = { if (on) progress else 0f }, modifier = Modifier.weight(1f), color = tint)
        Spacer(Modifier.width(8.dp))
        Text(if (sec > 0) Voice.len(sec) else "🎤", fontSize = 13.sp, color = tint)
    }
    if (err.isNotBlank()) Text(err, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
}

/**
 * Recording bar under the chat: tap 🎤 to start, then ➤ to send or ✖ to throw away (up to 2 minutes; at the end it
 * stops by itself and waits). Tapping beats holding for long messages and small hands.
 */
@Composable
fun VoiceRecordBar(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val rec = remember { VoiceRecorder(ctx, Voice.MAX_MS, Voice.BIT_RATE) }
    var ms by remember { mutableLongStateOf(0L) }
    var started by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var hasMic by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> hasMic = ok; if (!ok) onClose() }
    LaunchedEffect(hasMic) {
        if (!hasMic) { askMic.launch(Manifest.permission.RECORD_AUDIO); return@LaunchedEffect }
        Voice.stop()
        if (!rec.start()) { toast(ctx, "המיקרופון תפוס או לא זמין"); onClose(); return@LaunchedEffect }
        started = true
        while (started) { ms = rec.elapsed().coerceAtMost(Voice.MAX_MS.toLong()); delay(250) }
    }
    DisposableEffect(Unit) { onDispose { if (!sending) rec.cancel() } }
    Surface(
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp)
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { started = false; rec.cancel(); onClose() }) { Text("✖", fontSize = 18.sp) }
            Text(
                if (!started) "מכין מיקרופון…" else "🔴 מקליט ${Voice.len((ms / 1000).toInt())} / ${Voice.len(Voice.MAX_MS / 1000)}" +
                    if (ms >= Voice.MAX_MS) " · הגעתם למקסימום" else "",
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
            )
            FilledIconButton(enabled = started && !sending, onClick = {
                val sec = ((rec.elapsed().coerceAtMost(Voice.MAX_MS.toLong()) + 500) / 1000).toInt().coerceAtLeast(1)
                started = false
                sending = true
                val f = rec.stop()
                if (f == null) { toast(ctx, "קצר מדי. מקליטים לפחות שנייה"); onClose(); return@FilledIconButton }
                bgScope.launch {
                    val ok = FamilyChat.sendVoice(ctx, f, sec)
                    withContext(Dispatchers.Main) { if (!ok) toast(ctx, "ההודעה הקולית לא נשלחה. בדקו חיבור"); onClose() }
                }
            }) { Text("➤", fontSize = 18.sp) }
        }
    }
}

/**
 * Walkie-talkie for the emergency screen: hold, talk (up to 15 seconds), let go. The recording hops from phone to
 * phone like the other emergency messages, also with no internet or cell service, and plays by itself on family
 * phones that have the emergency screen open. Holding is the walkie-talkie habit and keeps clips short enough to hop.
 */
@Composable
fun WalkieTalkieButton(onStatus: (String) -> Unit) {
    val ctx = LocalContext.current
    val rec = remember { VoiceRecorder(ctx, Voice.MESH_MS, Voice.MESH_BIT_RATE) }
    var on by remember { mutableStateOf(false) }
    var ms by remember { mutableLongStateOf(0L) }
    var hasMic by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasMic = it }
    LaunchedEffect(on) { while (on) { ms = rec.elapsed().coerceAtMost(Voice.MESH_MS.toLong()); delay(200) } }
    DisposableEffect(Unit) { onDispose { rec.cancel() } }
    Box(
        Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(32.dp))
            .background(if (on) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondaryContainer)
            .pointerInput(hasMic) {
                detectTapGestures(onPress = {
                    if (!hasMic) { askMic.launch(Manifest.permission.RECORD_AUDIO); return@detectTapGestures }
                    Voice.stop()
                    on = rec.start()
                    if (!on) { onStatus("המיקרופון תפוס או לא זמין"); return@detectTapGestures }
                    val t0 = System.currentTimeMillis()
                    tryAwaitRelease()
                    val sec = (((System.currentTimeMillis() - t0).coerceAtMost(Voice.MESH_MS.toLong()) + 500) / 1000).toInt().coerceAtLeast(1)
                    on = false
                    val f = rec.stop()
                    if (f == null) onStatus("קצר מדי: מחזיקים את הכפתור בזמן הדיבור")
                    else bgScope.launch {
                        val m = Sos.sendVoice(ctx, f, sec)
                        withContext(Dispatchers.Main) { onStatus(if (m != null) "✓ ההקלטה נשלחה לכולם" else "ההקלטה לא נשלחה") }
                    }
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (on) "🔴 מקליט ${ms / 1000}/${Voice.MESH_MS / 1000} · שחררו לשליחה" else "🎙 החזיקו ודברו לכל המשפחה",
            fontSize = 17.sp, fontWeight = FontWeight.Bold,
            color = if (on) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}
