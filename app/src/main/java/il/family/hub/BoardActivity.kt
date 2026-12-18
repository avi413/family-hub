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
import androidx.compose.material.icons.rounded.Close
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

    @Synchronized
    fun acquire(ctx: Context) {
        count++
        if (count == 1) {
            val app = ctx.applicationContext
            Access.load(app)
            CoroutineScope(Dispatchers.IO).launch { Access.refresh(app); Sync.start(app); FamilyChat.start(app) }
        }
    }

    @Synchronized
    fun release() {
        count--
        if (count <= 0) {
            count = 0
            Sync.stop()
            FamilyChat.stop()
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
private fun Board(onClose: () -> Unit) {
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
    val board = remember(day, activities, sessions, members) { buildDay(day, activities, sessions, peopleOf(members)) }
    val dayChores = remember(day, chores, choreItems) { choreOccurrences(chores, choreItems, day, day) }
    val bdays = birthdays.filter { nextBirthday(it.month, it.day, day) == day }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
        val wide = maxWidth > 700.dp
        Column(Modifier.fillMaxSize()) {
            // Header: clock, date, day switch, close
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hm(nowMin), fontSize = if (wide) 56.sp else 40.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(dayLabel(day), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (bdays.isNotEmpty()) Text("🎂 " + bdays.joinToString(", ") { "יום הולדת ל${it.name}" }, color = MaterialTheme.colorScheme.primary)
                }
                FilterChip(selected = offset == 0, onClick = { offset = 0 }, label = { Text("היום") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = offset == 1, onClick = { offset = 1 }, label = { Text("מחר") })
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "סגירה") }
            }
            Spacer(Modifier.height(10.dp))
            if (board.people.isEmpty()) {
                EmptyState("📅", "עוד אין לוז", "מוסיפים בני משפחה, חוגים ומערכת שעות באפליקציה")
                return@Column
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Timeline(board, if (offset == 0) nowMin else -1, Modifier.weight(1f).fillMaxHeight(), fit = true)
                    SidePanel(board, if (offset == 0) nowMin else -1, dayChores, chat, Modifier.width(320.dp).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SidePanel(board, if (offset == 0) nowMin else -1, dayChores, chat, Modifier.fillMaxWidth(), compact = true)
                    Timeline(board, if (offset == 0) nowMin else -1, Modifier.fillMaxWidth(), fit = false)
                }
            }
        }
    }
}

@Composable
private fun Timeline(board: DayBoard, nowMin: Int, modifier: Modifier, fit: Boolean) {
    // On a narrow screen only people with something that day get a column.
    val people = if ((!fit && board.people.size > 4) || board.people.size > 8) board.people.filter { board.slots[it].orEmpty().isNotEmpty() }.ifEmpty { board.people } else board.people
    val all = board.slots.values.flatten()
    val startH = ((all.minOfOrNull { it.start } ?: 420) / 60).coerceAtMost(7)
    val endH = (((all.maxOfOrNull { it.end } ?: 1260) + 59) / 60).coerceAtLeast(20).coerceAtMost(24)
    val span = (endH - startH) * 60
    BoxWithConstraints(modifier) {
        val perMin: Dp = if (fit) ((maxHeight - 48.dp) / span).coerceAtLeast(0.5.dp) else 1.1.dp
        Column {
            // Person headers
            Row(Modifier.fillMaxWidth()) {
                Spacer(Modifier.width(44.dp))
                Row(Modifier.weight(1f)) {
                    for (p in people) {
                        val (a, _) = statusText(board.slots[p].orEmpty(), if (nowMin >= 0) nowMin else 0, nowMin >= 0)
                        Column(Modifier.weight(1f).padding(horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PersonDot(p, 22)
                                Spacer(Modifier.width(4.dp))
                                Text(p, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            if (nowMin >= 0) Text(a, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(perMin * span)) {
                // Hour lines and labels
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
                                val h = perMin * (s.end - s.start).coerceAtLeast(20)
                                Box(
                                    Modifier.offset(y = top).height(h).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                        .background(if (s.school) color.copy(alpha = 0.22f) else color.copy(alpha = 0.92f))
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    Column {
                                        Text(
                                            s.title, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                            color = if (s.school) MaterialTheme.colorScheme.onSurface else Color.White
                                        )
                                        if (h > 34.dp) Text(
                                            "${hm(s.start)}–${hm(s.end)}" + if (s.place.isNotBlank()) " · ${s.place}" else "",
                                            fontSize = 11.sp, maxLines = 1,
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
private fun SidePanel(board: DayBoard, nowMin: Int, chores: List<ChoreOcc>, chat: List<ChatMsg>, modifier: Modifier, compact: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Text("🧹 מטלות · ${chores.count { it.done }}/${chores.size}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                for (c in chores) Text(
                    (if (c.done) "✓ " else "• ") + c.chore.name + if (c.assignee.isNotBlank()) " · ${c.assignee}" else "",
                    fontSize = 13.sp, color = if (c.done) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        val recent = chat.filter { it.kind != "system" }.takeLast(if (compact) 2 else 4)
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
