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
import androidx.compose.foundation.focusable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import il.family.hub.data.AppDb
import il.family.hub.sched.buildDay
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.statusText
import java.time.LocalDate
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
        TvMusic.onStart()
    }

    override fun onStop() {
        TvMusic.onStop()
        if (live) {
            live = false
            Live.release()
        }
        super.onStop()
    }
}

/** The TV stays on for days: it looks for a newer build now and then and offers it with one press. */
@Composable
private fun TvUpdate() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var available by remember { mutableStateOf<Int?>(null) }
    var later by remember { mutableStateOf(0) }
    var progress by remember { mutableIntStateOf(-1) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            val l = Updater.latestBuild()
            if (l != null && l > Updater.current && l != later) available = l
            delay(6 * 60 * 60_000L)
        }
    }
    val v = available ?: return
    val focus = remember { FocusRequester() }
    LaunchedEffect(v) { delay(200); try { focus.requestFocus() } catch (_: Exception) { } }
    AlertDialog(
        onDismissRequest = { later = v; available = null },
        title = { Text("⬆ גרסה חדשה זמינה") },
        text = {
            Text(
                when {
                    msg.isNotBlank() -> msg
                    progress >= 0 -> "מוריד… $progress%"
                    else -> "הגרסה כאן ${Updater.current}, החדשה $v. העדכון שומר את החיבור למשפחה."
                }
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    msg = ""
                    progress = 0
                    scope.launch {
                        val problem = Updater.updateNow(ctx) { progress = it }
                        if (problem != null) { msg = problem; progress = -1 }
                    }
                },
                enabled = progress < 0, modifier = Modifier.focusRequester(focus)
            ) { Text("עדכון") }
        },
        dismissButton = { TextButton(onClick = { later = v; available = null }) { Text("אחר כך") } }
    )
}

@Composable
private fun TvRoot(onPaired: () -> Unit) {
    val ctx = LocalContext.current
    TvUpdate()
    var paired by remember { mutableStateOf(Sync.familyCode(ctx) != null && Access.display(ctx)) }
    if (!paired) {
        PairScreen { paired = true; onPaired() }
        return
    }
    // Screensaver: after a few minutes without the remote (or the Down key), a calm rotating display that keeps moving.
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ambient by remember { mutableStateOf(false) }
    var music by remember { mutableStateOf(false) }
    val playing by TvMusic.now.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            if (!ambient && System.currentTimeMillis() - lastInput > AMBIENT_AFTER_MS) ambient = true
        }
    }
    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            lastInput = System.currentTimeMillis()
            when {
                e.key == Key.MediaPlayPause || e.key == Key.MediaPlay || e.key == Key.MediaPause || e.key == Key.MediaStop -> {
                    if (e.key == Key.MediaPlay && TvMusic.isPlaying()) Unit
                    else if (e.key == Key.MediaStop) TvMusic.stop() else TvMusic.toggle(ctx)
                    true
                }
                ambient -> { ambient = false; true }
                e.key == Key.DirectionDown -> { ambient = true; true }
                e.key == Key.DirectionUp || e.key == Key.Menu -> { music = true; true }
                else -> false
            }
        }
    ) {
        Board(onClose = null, tv = true)
        if (ambient) Ambient()
        else if (playing != null) Text(
            "🎵 ${playing!!.name} · ▲ לשינוי", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomStart).padding(20.dp)
        )
        ChatPopup(Modifier.align(Alignment.TopCenter).padding(top = 24.dp))
    }
    if (music) MusicPanel { music = false; lastInput = System.currentTimeMillis() }
}

private const val AMBIENT_AFTER_MS = 4 * 60_000L

private val DAY_SKIES = listOf(
    Color(0xFF3B1F4A) to Color(0xFFB4532A), Color(0xFF0F3D3E) to Color(0xFF2E7D6B), Color(0xFF1C2B4A) to Color(0xFF5B6FB5),
    Color(0xFF4A2A12) to Color(0xFFC07A2C), Color(0xFF2A1B3D) to Color(0xFF8E4D8C), Color(0xFF13343B) to Color(0xFF3E8E9E)
)
private val NIGHT_SKIES = listOf(
    Color(0xFF0B0B14) to Color(0xFF1B1530), Color(0xFF071A1C) to Color(0xFF0F2A2D), Color(0xFF120A0A) to Color(0xFF2A1410)
)

/** One rotating card of the screensaver: a title and a few lines. */
private data class AmbientCard(val title: String, val lines: List<String>)

@Composable
private fun Ambient() {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val sessions by db.sessions().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val birthdays by db.birthdays().all().collectAsState(initial = emptyList())
    val chat by FamilyChat.messages.collectAsState()
    val nowMin = rememberNowMin()
    val today = remember(nowMin) { LocalDate.now().toEpochDay() }
    val board = remember(today, activities, sessions, members) { buildDay(today, activities, sessions, peopleOf(members)) }
    val night = nowMin < 6 * 60 || nowMin >= 22 * 60
    val playingNow by TvMusic.now.collectAsState()

    val cards = remember(board, chat, nowMin, birthdays) {
        buildList {
            val who = board.people.mapNotNull { p ->
                val (a, b) = statusText(board.slots[p].orEmpty(), nowMin, true)
                if (a == "אין לוז היום") null else "$p · $a" + if (b.isNotBlank()) " · $b" else ""
            }
            if (who.isNotEmpty()) add(AmbientCard("מי איפה", who.take(7)))
            val rides = board.rides.filter { it.time >= nowMin - 5 }.take(4)
                .map { "${hm(it.time)} · ${rideText(it)} · ${driverLabel(it)}" }
            if (rides.isNotEmpty()) add(AmbientCard("🚗 הסעות", rides))
            val tasks = chat.filter { it.kind == "task" && !it.done }.take(4).map { "${it.text} · ${taskState(it)}" }
            if (tasks.isNotEmpty()) add(AmbientCard("📌 משימות", tasks))
            val msgs = chat.filter { it.kind == "msg" }.takeLast(3).map { "${it.from}: ${it.text}" }
            if (msgs.isNotEmpty()) add(AmbientCard("💬 בצ'אט", msgs))
            val special = board.holidays.map { "🏖 $it" } + birthdays.filter { nextBirthday(it.month, it.day, today) == today }.map { "🎂 יום הולדת ל${it.name}" }
            if (special.isNotEmpty()) add(AmbientCard("היום", special))
            if (isEmpty()) add(AmbientCard("יום רגוע", listOf("אין אירועים מיוחדים")))
        }
    }
    // Rotation of cards, backgrounds and position (against screen burn-in).
    var cardIndex by remember { mutableIntStateOf(0) }
    var skyIndex by remember { mutableIntStateOf(0) }
    var dx by remember { mutableStateOf(0.dp) }
    var dy by remember { mutableStateOf(0.dp) }
    var clockTop by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            delay(12_000)
            tick++
            cardIndex++
            if (tick % 4 == 0) skyIndex++
            if (tick % 5 == 0) {
                dx = (-120..120).random().dp
                dy = (-70..70).random().dp
            }
            if (tick % 25 == 0) clockTop = !clockTop
        }
    }
    val skies = if (night) NIGHT_SKIES else DAY_SKIES
    val (c1, c2) = skies[skyIndex % skies.size]
    val a by animateColorAsState(c1, tween(5000), label = "sky1")
    val b by animateColorAsState(c2, tween(5000), label = "sky2")
    val ox by animateDpAsState(dx, tween(4000), label = "dx")
    val oy by animateDpAsState(dy, tween(4000), label = "dy")
    val ink = Color.White.copy(alpha = if (night) 0.75f else 0.95f)
    val card = cards[cardIndex % cards.size]

    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(a, b)))) {
        Column(
            Modifier.align(if (clockTop) Alignment.TopCenter else Alignment.BottomCenter).offset(x = ox, y = oy).padding(48.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(hm(nowMin), fontSize = 120.sp, fontWeight = FontWeight.Light, color = ink)
            Text(dayLabel(today), fontSize = 28.sp, color = ink.copy(alpha = 0.8f))
            playingNow?.let { Text("🎵 ${it.name}", fontSize = 20.sp, color = ink.copy(alpha = 0.7f), modifier = Modifier.padding(top = 6.dp)) }
        }
        Crossfade(
            targetState = card, animationSpec = tween(1200), label = "card",
            modifier = Modifier.align(if (clockTop) Alignment.BottomCenter else Alignment.TopCenter).offset(x = -ox, y = -oy).padding(56.dp)
        ) { c ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(c.title, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = ink)
                Spacer(Modifier.height(10.dp))
                for (l in c.lines) Text(l, fontSize = 24.sp, color = ink.copy(alpha = 0.9f), maxLines = 1)
            }
        }
        Text(
            "כל מקש בשלט חוזר ללוח", fontSize = 14.sp, color = ink.copy(alpha = 0.4f),
            modifier = Modifier.align(Alignment.BottomStart).padding(16.dp)
        )
    }
}

/** Shows a 6-digit code and waits until a parent pairs it from the phone. */
@Composable
private fun PairScreen(onPaired: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        code = null
        error = ""
        status = ""
        try {
            withContext(Dispatchers.IO) {
                val auth = FirebaseAuth.getInstance()
                if (auth.currentUser == null) auth.signInAnonymously().await()
                val uid = auth.currentUser!!.uid
                val c = (100000..999999).random().toString()
                val ref = Access.pairingRef(c)
                ref.set(mapOf("uid" to uid, "createdAt" to System.currentTimeMillis())).await()
                // Make sure the server really has it before showing the code.
                val ok = ref.get(com.google.firebase.firestore.Source.SERVER).await().exists()
                val project = com.google.firebase.FirebaseApp.getInstance().options.projectId
                status = (if (ok) "✓ הקוד מוכן" else "⚠ הקוד לא נשמר בשרת, לחצו OK לקוד חדש") + " · $project · מסך ${uid.take(5)}"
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
        onDispose {
            reg?.remove()
            // A code that was not used is removed when it is replaced or the screen closes.
            if (c != null && !Access.display(ctx)) bgScope.launch { try { Access.pairingRef(c).delete().await() } catch (_: Exception) { } }
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) { } }
    Column(
        Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionCenter || e.key == Key.Enter)) {
                attempt++
                true
            } else false
        }.padding(48.dp),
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
                // Left-to-right on purpose: in the Hebrew (right-to-left) layout "123 456" was shown as "456 123".
                code?.chunked(3)?.joinToString(" ") ?: "…", fontSize = 72.sp, fontWeight = FontWeight.ExtraBold,
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Spacer(Modifier.height(16.dp))
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 18.sp)
        else if (status.isNotBlank()) Text(status, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("OK בשלט = קוד חדש", fontSize = 15.sp, color = MaterialTheme.colorScheme.outline)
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
