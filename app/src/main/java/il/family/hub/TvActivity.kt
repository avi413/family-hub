package il.family.hub

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * The family screen for Google TV / Android TV: the day's board with rides, tasks and the latest chat,
 * and new messages popping up. Paired once with a 6-digit code that a parent types in the phone app.
 */
class TvActivity : ComponentActivity() {
    private var live = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HubTheme { Surface(Modifier.fillMaxSize()) { TvRoot(onPaired = { startLive() }) } }
            }
        }
    }

    private fun paired() = Sync.familyCode(this) != null && Access.display(this)

    private fun startLive() {
        if (!live) {
            live = true
            Live.acquire(this)
        }
    }

    override fun onStart() {
        super.onStart()
        if (paired()) startLive()
    }

    override fun onStop() {
        if (live) {
            live = false
            Live.release()
        }
        super.onStop()
    }
}

@Composable
private fun TvRoot(onPaired: () -> Unit) {
    val ctx = LocalContext.current
    var paired by remember { mutableStateOf(Sync.familyCode(ctx) != null && Access.display(ctx)) }
    if (!paired) {
        PairScreen { paired = true; onPaired() }
        return
    }
    Box(Modifier.fillMaxSize()) {
        Board(onClose = null, tv = true)
        ChatPopup(Modifier.align(Alignment.TopCenter).padding(top = 24.dp))
    }
}

/** Shows a 6-digit code and waits until a parent pairs it from the phone. */
@Composable
private fun PairScreen(onPaired: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                val auth = FirebaseAuth.getInstance()
                if (auth.currentUser == null) auth.signInAnonymously().await()
                val uid = auth.currentUser!!.uid
                val c = (100000..999999).random().toString()
                Access.pairingRef(c).set(mapOf("uid" to uid, "createdAt" to System.currentTimeMillis())).await()
                code = c
            }
        } catch (e: Exception) {
            error = "אין חיבור לאינטרנט או לשרת (${e.message})"
        }
    }
    DisposableEffect(code) {
        val c = code
        var reg: ListenerRegistration? = null
        if (c != null) reg = Access.pairingRef(c).addSnapshotListener { snap, _ ->
            val family = snap?.getString("family") ?: return@addSnapshotListener
            val secure = snap.getBoolean("secure") ?: false
            ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit()
                .putBoolean("display", true).putBoolean("secure", secure).putString("role", Role.VIEWER.key).apply()
            Sync.setFamily(ctx, family)
            Sync.setDeviceName(ctx, "📺 מסך משפחתי")
            Access.load(ctx)
            snap.reference.delete()
            onPaired()
        }
        onDispose { reg?.remove() }
    }
    Column(
        Modifier.fillMaxSize().padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Text("📺 מסך משפחתי", fontSize = 40.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(24.dp))
        Text("באפליקציה בטלפון של הורה:", fontSize = 22.sp)
        Text("הגדרות ← 📺 מסך משפחתי ← מקלידים את הקוד", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
        Box(
            Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 48.dp, vertical = 20.dp)
        ) {
            Text(
                code?.chunked(3)?.joinToString(" ") ?: "…", fontSize = 72.sp, fontWeight = FontWeight.ExtraBold,
                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 18.sp)
        }
    }
}

/** New chat messages and tasks pop up at the top of the TV for a few seconds. */
@Composable
private fun ChatPopup(modifier: Modifier) {
    val msgs by FamilyChat.messages.collectAsState()
    var shown by remember { mutableStateOf<ChatMsg?>(null) }
    var lastId by remember { mutableStateOf<String?>(null) }
    val newest = msgs.lastOrNull { it.kind != "system" }
    LaunchedEffect(newest?.id) {
        val m = newest ?: return@LaunchedEffect
        val first = lastId == null
        lastId = m.id
        if (first || System.currentTimeMillis() - m.at > 5 * 60_000) return@LaunchedEffect
        shown = m
        delay(15_000)
        if (shown?.id == m.id) shown = null
    }
    AnimatedVisibility(shown != null, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        val m = shown ?: return@AnimatedVisibility
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = if (m.isTask) Palette.SoonBg else MaterialTheme.colorScheme.primaryContainer),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp)
        ) {
            Column(Modifier.padding(horizontal = 32.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (m.isTask) "📌 משימה מ${m.from}" else "💬 ${m.from}", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    color = if (m.isTask) Palette.SoonFg else MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    m.text, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold,
                    color = if (m.isTask) Palette.SoonFg else MaterialTheme.colorScheme.onPrimaryContainer
                )
                if (m.isTask) Text(taskState(m), fontSize = 18.sp, color = Palette.SoonFg)
            }
        }
    }
}
