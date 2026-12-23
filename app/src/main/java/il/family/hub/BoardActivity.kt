package il.family.hub

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import il.family.hub.data.AppDb
import il.family.hub.sched.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Live family data while any screen of the app is visible (shared by the main screen and the board). */
object Live {
    private var count = 0
    /** True while any screen of the app is visible. */
    val visible: Boolean get() = count > 0

    @Synchronized
    fun acquire(ctx: Context) {
        count++
        if (count == 1) {
            val app = ctx.applicationContext
            Access.load(app)
            CoroutineScope(Dispatchers.IO).launch { begin(app) }
        }
    }

    /** Starts everything that depends on the family. Also called right after creating or joining one. */
    suspend fun begin(app: Context) {
        Access.refresh(app); Sync.start(app); FamilyChat.start(app); Push.register(app); Push.loadUrl(app); Alerts.share(app); FamilyConfig.start(app)
        if (Access.display(app)) Alerts.pullShared(app)
    }

    @Synchronized
    fun release() {
        count--
        if (count <= 0) {
            count = 0
            Sync.stop()
            FamilyChat.stop()
            FamilyConfig.stop()
        }
    }
}

/**
 * A full-screen board of the family's day, for a tablet on the wall or a phone turned sideways.
 * Keeps the screen on and hides the system bars.
 */
class BoardActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HubTheme { Surface(Modifier.fillMaxSize()) { Board(onClose = { finish() }) } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Live.acquire(this)
    }

    override fun onStop() {
        Live.release()
        super.onStop()
    }
}

private fun personColor(name: String): Color = storeColors(name).first()

@Composable
fun Board(onClose: (() -> Unit)?, tv: Boolean = false) {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val sessions by db.sessions().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val chores by db.chores().all().collectAsState(initial = emptyList())
    val choreItems by db.choreItems().all().collectAsState(initial = emptyList())
    val birthdays by db.birthdays().all().collectAsState(initial = emptyList())
    val chat by FamilyChat.messages.collectAsState()
    val nowMin = rememberNowMin()
    val today = remember(nowMin) { LocalDate.now().toEpochDay() }
    var offset by remember { mutableIntStateOf(0) }
    val day = today + offset
    val isToday = offset == 0
    LaunchedEffect(Unit) { Places.pullIfOld(ctx) }
    val book by Places.book.collectAsState()
    val board = remember(day, activities, sessions, members, book) { buildDay(day, activities, sessions, peopleOf(members), book.school) }
    val busy = board.people.filter { board.slots[it].orEmpty().isNotEmpty() }
    val free = board.people.filter { board.slots[it].orEmpty().isEmpty() }
    val dayChores = remember(day, chores, choreItems) { choreOccurrences(chores, choreItems, day, day) }
    val bdays = birthdays.filter { nextBirthday(it.month, it.day, day) == day }
    var drag by remember { mutableFloatStateOf(0f) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (tv) LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) { } }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(if (tv) 32.dp else 16.dp)
            // TV remote: left = next day (right-to-left layout), right = previous day, OK = today.
            .then(
                if (!tv) Modifier else Modifier.focusRequester(focus).focusable().onKeyEvent { e ->
                    if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        androidx.compose.ui.input.key.Key.DirectionLeft -> { offset = (offset + 1).coerceAtMost(13); true }
                        androidx.compose.ui.input.key.Key.DirectionRight -> { offset = (offset - 1).coerceAtLeast(-7); true }
                        androidx.compose.ui.input.key.Key.DirectionCenter, androidx.compose.ui.input.key.Key.Enter -> { offset = 0; true }
                        else -> false
                    }
                }
            )
            // Swipe between days: in a right-to-left layout the next day comes from the left.
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (drag > 120f) offset = (offset + 1).coerceAtMost(13)
                        if (drag < -120f) offset = (offset - 1).coerceAtLeast(-7)
                        drag = 0f
                    }
                ) { _, d -> drag += d }
            }
    ) {
        val wide = maxWidth > 700.dp
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hm(nowMin), fontSize = if (wide) 52.sp else 38.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(dayLabel(day), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (bdays.isNotEmpty()) Text("🎂 " + bdays.joinToString(", ") { "יום הולדת ל${it.name}" }, color = MaterialTheme.colorScheme.primary)
                }
                if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "סגירה") }
                else Text("◀ ▶ ימים · OK היום · ▲ מוזיקה · ▼ שומר מסך", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
            }
            // Day navigation: arrows, a strip of the coming week, and swiping
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { offset = (offset - 1).coerceAtLeast(-7) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "היום הקודם") }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 0..6) {
                        val d = LocalDate.ofEpochDay(today + i)
                        val label = when (i) { 0 -> "היום"; 1 -> "מחר"; else -> "${DAY_NAMES[weekdayOf(today + i)]} ${d.dayOfMonth}/${d.monthValue}" }
                        FilterChip(selected = offset == i, onClick = { offset = i }, label = { Text(label) })
                    }
                }
                IconButton(onClick = { offset = (offset + 1).coerceAtMost(13) }) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "היום הבא") }
            }
            Spacer(Modifier.height(8.dp))
            if (board.people.isEmpty()) {
                EmptyState("📅", "עוד אין לוז", "מוסיפים בני משפחה, חוגים ומערכת שעות באפליקציה")
                return@Column
            }
            val timeline: @Composable (Modifier, Boolean) -> Unit = { m, fit ->
                if (busy.isEmpty()) {
                    Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyState("🌤", "יום פנוי", "לאף אחד אין חוגים או בית ספר ביום הזה")
                    }
                } else Column(m) {
                    Timeline(board, busy, if (isToday) nowMin else -1, Modifier.weight(1f, fill = fit).fillMaxWidth(), fit)
                    if (free.isNotEmpty()) Text("בלי לוז ביום הזה: " + free.joinToString(", "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    Text(
                        "כל צבע הוא בן משפחה · בלוק בהיר = בית ספר" + if (isToday) " · הקו האדום = עכשיו" else "",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    timeline(Modifier.weight(1f).fillMaxHeight(), true)
                    SidePanel(board, if (isToday) nowMin else -1, dayChores, chat, Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
                }
            } else {
                // A phone held upright: one clear card per person instead of a cramped grid.
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (busy.isEmpty()) EmptyState("🌤", "יום פנוי", "לאף אחד אין חוגים או בית ספר ביום הזה")
                    for (p in busy) PersonDay(p, board.slots[p].orEmpty(), if (isToday) nowMin else -1)
                    if (free.isNotEmpty()) Text("בלי לוז ביום הזה: " + free.joinToString(", "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SidePanel(board, if (isToday) nowMin else -1, dayChores, chat, Modifier.fillMaxWidth(), compact = true, agenda = false)
                    Text("💡 סובבו את הטלפון לרוחב כדי לראות את כל המשפחה על ציר זמן", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

@Composable
private fun Timeline(board: DayBoard, people: List<String>, nowMin: Int, modifier: Modifier, fit: Boolean) {
    val all = people.flatMap { board.slots[it].orEmpty() }
    var first = all.minOf { it.start }
    var last = all.maxOf { it.end }
    if (nowMin >= 0) { first = minOf(first, nowMin); last = maxOf(last, nowMin) }
    val startH = (first / 60).coerceIn(0, 23)
    var endH = ((last + 59) / 60).coerceIn(startH + 1, 24)
    if (endH - startH < 4) endH = (startH + 4).coerceAtMost(24)
    val span = (endH - startH) * 60
    BoxWithConstraints(modifier) {
        val perMin: Dp = if (fit) ((maxHeight - 70.dp) / span).coerceIn(0.6.dp, 3.dp) else 1.2.dp
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 44.dp)) {
                for (p in people) {
                    val now = if (nowMin >= 0) nowAndNext(board.slots[p].orEmpty(), nowMin).first else null
                    Column(Modifier.weight(1f).padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        PersonDot(p, 30)
                        Text(p, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            now?.let { "עכשיו: ${it.title}" } ?: " ", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(perMin * span)) {
                for (h in startH..endH) {
                    val y = perMin * ((h - startH) * 60)
                    Row(Modifier.offset(y = y).fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Text("%02d:00".format(h), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp))
                        HorizontalDivider(Modifier.padding(top = 7.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
                Row(Modifier.fillMaxSize().padding(start = 44.dp)) {
                    for (p in people) {
                        val color = personColor(p)
                        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 3.dp)) {
                            for (s in board.slots[p].orEmpty()) {
                                val top = perMin * (s.start - startH * 60).coerceAtLeast(0)
                                val h = perMin * (s.end - s.start).coerceAtLeast(25)
                                Box(
                                    Modifier.offset(y = top).height(h).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                        .background(if (s.school) color.copy(alpha = 0.3f) else color)
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    Column {
                                        Text(
                                            (if (s.school) "🏫 " else "") + s.title, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                                            overflow = TextOverflow.Ellipsis, color = if (s.school) MaterialTheme.colorScheme.onSurface else Color.White
                                        )
                                        if (h > 40.dp) Text(
                                            "${hm(s.start)}-${hm(s.end)}" + if (s.place.isNotBlank()) " · ${s.place}" else "",
                                            fontSize = 11.sp, maxLines = 2,
                                            color = if (s.school) MaterialTheme.colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.9f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (nowMin in (startH * 60)..(endH * 60)) {
                    Box(
                        Modifier.offset(y = perMin * (nowMin - startH * 60)).padding(start = 40.dp).fillMaxWidth().height(2.dp)
                            .background(MaterialTheme.colorScheme.error)
                    )
                }
            }
        }
    }
}

@Composable
private fun SidePanel(board: DayBoard, nowMin: Int, chores: List<ChoreOcc>, chat: List<ChatMsg>, modifier: Modifier, compact: Boolean = false, agenda: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val list = board.slots.values.flatten().distinctBy { it.who + it.title + it.start }.sortedBy { it.start }
        if (agenda && list.isNotEmpty()) Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("📋 סדר היום", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                for (a in list) {
                    val past = nowMin >= 0 && a.end <= nowMin
                    Text(
                        "${hm(a.start)}-${hm(a.end)} · ${a.who} · ${a.title}" + if (a.place.isNotBlank()) " (${a.place})" else "",
                        fontSize = 13.sp, color = if (past) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("🚗 הסעות ואיסופים", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (board.rides.isEmpty()) Text("אין הסעות", color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (r in board.rides) {
                    val past = nowMin >= 0 && r.time < nowMin
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.then(if (past) Modifier.background(Color.Transparent) else Modifier)) {
                        Text(hm(r.time), fontWeight = FontWeight.Bold, modifier = Modifier.width(48.dp), color = if (past) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                        Text(rideText(r), modifier = Modifier.weight(1f), fontSize = 13.sp, maxLines = 2, color = if (past) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                        when {
                            r.open -> Pill("לא נקבע", Palette.SoonBg, Palette.SoonFg)
                            r.driver == ALONE -> Pill(driverLabel(r), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                            else -> Pill(r.driver, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
                for (c in board.clashes) Text("⚠️ $c", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
        }
        if (chores.isNotEmpty()) Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("🔁 משימות קבועות · ${chores.count { it.done }}/${chores.size}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                for (c in chores) Text(
                    (if (c.done) "✓ " else "• ") + c.chore.name + if (c.assignee.isNotBlank()) " · ${c.assignee}" else "",
                    fontSize = 13.sp, color = if (c.done) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        val tasks = chat.filter { it.kind == "task" && !it.done }.sortedBy { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE }
        if (tasks.isNotEmpty()) Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("📌 משימות", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                for (t in tasks.take(if (compact) 3 else 6)) {
                    Text(t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    Text(taskState(t), fontSize = 12.sp, color = if (t.open) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val recent = chat.filter { it.kind != "system" && it.kind != "task" }.takeLast(if (compact) 2 else 4)
        if (recent.isNotEmpty()) Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("💬 צ'אט", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                for (m in recent) Text(
                    (if (m.kind == "remind") "🔔 " else "") + "${m.from}: ${m.text}", fontSize = 13.sp, maxLines = 2
                )
            }
        }
    }
}

/** One person's day as a card: what, when, and where; the current item stands out. */
@Composable
private fun PersonDay(name: String, slots: List<Slot>, nowMin: Int) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PersonDot(name, 32)
                Spacer(Modifier.width(10.dp))
                Text(name, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                val now = if (nowMin >= 0) nowAndNext(slots, nowMin).first else null
                if (now != null) Pill("עכשיו: ${now.title}", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            }
            for (s in slots) {
                val past = nowMin >= 0 && s.end <= nowMin
                val current = nowMin >= 0 && nowMin >= s.start && nowMin < s.end
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(4.dp).height(36.dp).clip(RoundedCornerShape(2.dp)).background(personColor(name).copy(alpha = if (past) 0.3f else 1f)))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "${hm(s.start)}-${hm(s.end)}", fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.width(96.dp),
                        color = if (past) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (s.school) "🏫 " else "") + s.title, fontSize = 15.sp,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                            color = when { current -> MaterialTheme.colorScheme.primary; past -> MaterialTheme.colorScheme.outline; else -> MaterialTheme.colorScheme.onSurface }
                        )
                        if (s.place.isNotBlank()) Text(s.place, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
