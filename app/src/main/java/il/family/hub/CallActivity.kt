package il.family.hub

import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Full-screen "someone is calling you" with the voice message and quick answers. Shows over the lock screen. */
class CallActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        val id = intent.getStringExtra("id").orEmpty()
        val from = intent.getStringExtra("from").orEmpty()
        val text = intent.getStringExtra("text").orEmpty()
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HubTheme {
                    Surface(Modifier.fillMaxSize()) {
                        CallScreen(id, from, text, onPlay = { f -> play(f) }, onClose = { stopAll(); finish() })
                    }
                }
            }
        }
    }

    private fun play(f: File) {
        player?.release()
        // The ringing stops as soon as the voice plays.
        NotificationManagerCompat.from(this).cancel(intent.getIntExtra("nid", 0))
        player = Intercom.play(f)
    }

    private fun stopAll() {
        NotificationManagerCompat.from(this).cancel(intent.getIntExtra("nid", 0))
        player?.release()
        player = null
    }

    override fun onDestroy() {
        player?.release()
        super.onDestroy()
    }
}

@Composable
private fun CallScreen(id: String, from: String, text: String, onPlay: (File) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var voice by remember { mutableStateOf<File?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(id) {
        voice = withContext(Dispatchers.IO) { Intercom.voiceFile(ctx, id) }
        loading = false
        // The recording plays only when the person chooses to hear it.
    }
    fun answer(reply: String) {
        bgScope.launch { FamilyChat.send(ctx, reply) }
        onClose()
    }
    Column(
        Modifier.fillMaxSize().background(Palette.SoonBg).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Text("📣", fontSize = 72.sp)
        Text("$from קורא/ת לך", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = Palette.SoonFg, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(text, fontSize = 26.sp, color = Palette.SoonFg, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        when {
            loading -> Text("טוען הודעה קולית…", color = Palette.SoonFg)
            voice != null -> Button(onClick = { voice?.let(onPlay) }, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("▶ להשמיע את ההקלטה", fontSize = 22.sp) }
        }
        Spacer(Modifier.height(32.dp))
        Button(onClick = { answer("👍 שמעתי") }, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("👍 שמעתי", fontSize = 22.sp) }
        Spacer(Modifier.height(12.dp))
        Button(onClick = { answer("🏃 אני בא/ה") }, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("🏃 אני בא/ה", fontSize = 22.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { answer("⏱ עוד 5 דקות") }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("⏱ עוד 5 דקות", fontSize = 18.sp) }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onClose) { Text("סגירה", color = Palette.SoonFg) }
    }
}
