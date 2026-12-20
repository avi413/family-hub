package il.family.hub

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.Leave
import il.family.hub.sched.Wx
import il.family.hub.sched.deg
import il.family.hub.sched.tips
import il.family.hub.sched.wxDayLine
import il.family.hub.sched.wxIcon
import il.family.hub.sched.ChoreOcc
import il.family.hub.sched.DayBoard
import il.family.hub.sched.DepRow
import il.family.hub.sched.NONE
import il.family.hub.sched.Slot
import il.family.hub.sched.buildDay
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.dayLabel
import il.family.hub.sched.departures
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.statusText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

/*
 * The family screen on a TV, designed for reading from the couch ("10-foot UI"):
 * light text on a dark background, no pure white, no thin fonts, cool colors (warm/orange is hard to read on TVs),
 * a 48×27 dp safe margin, and everything fits on one screen: long lists turn pages by themselves instead of cutting.
 * Each person has a calm accent color used for a dot and their name, never as a background behind text.
 * Four layouts, chosen in the TV menu: departures board (default), spotlight, timeline and cards.
 */

internal object Tv {
    val bg = Brush.verticalGradient(listOf(Color(0xFF0D1117), Color(0xFF131A24)))
    val card = Color(0xFF1A212C)
    val cardLine = Color(0xFF283141)
    val ink = Color(0xFFF1F3F6)
    val ink2 = Color(0xFFAEB7C4)
    val ink3 = Color(0xFF7D8898)
    val warn = Color(0xFFF2C46D)
    val warnBg = Color(0xFF3A3220)
    val people = listOf(
        Color(0xFF8AB4F8), Color(0xFF6FD3C7), Color(0xFFC3A6FF), Color(0xFF9BD49A),
        Color(0xFFF4A7B9), Color(0xFF7CCBFF), Color(0xFFE0B3FF), Color(0xFFD9C38F)
    )
    val ltr = TextStyle(textDirection = TextDirection.Ltr)
}

/** The TV's chosen layout, kept on the TV. */
object TvPrefs {
    val LAYOUTS = listOf("departures" to "לוח המראות", "spotlight" to "זרקור מתחלף", "timeline" to "ציר זמן", "cards" to "קוביות")
    val layout = MutableStateFlow("departures")
    fun load(ctx: Context) {
        layout.value = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("tv_layout", null) ?: "departures"
    }
    fun set(ctx: Context, v: String) {
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("tv_layout", v).apply()
        layout.value = v
    }
}

/** Slow, dark color fields for the screensaver: text stays as readable as on the board. */
private val AMBIENT_SKIES = listOf(
    Color(0xFF0B1A33) to Color(0xFF2A1B4A), Color(0xFF062A2E) to Color(0xFF0E1F3A), Color(0xFF2A0F2F) to Color(0xFF101C3A),
    Color(0xFF0D2A1E) to Color(0xFF1A2333), Color(0xFF1E1236) to Color(0xFF0B2A3A), Color(0xFF2B1A12) to Color(0xFF171C2E)
)

/** The board on the TV: browse days with the remote (◀ next day, ▶ previous day, OK today). */
@Composable
fun TvBoard(refocus: Int = 0) {
    var offset by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    // Also after a menu or panel closes, so the remote keeps moving between days.
    LaunchedEffect(refocus) { delay(100); try { focus.requestFocus() } catch (_: Exception) { } }
    Box(
        Modifier.fillMaxSize().focusRequester(focus).focusable().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (e.key) {
                Key.DirectionLeft -> { offset = (offset + 1).coerceAtMost(13); true }
                Key.DirectionRight -> { offset = (offset - 1).coerceAtLeast(-7); true }
                Key.DirectionCenter, Key.Enter -> { offset = 0; true }
                else -> false
            }
        }
    ) { TvDashboard(offset, ambient = false) }
}

/** The screensaver: the same dashboard over slowly changing dark colors, drifting a few pixels against burn-in. */
@Composable
fun TvAmbient() {
    var sky by remember { mutableIntStateOf(0) }
    var dx by remember { mutableStateOf(0.dp) }
    var dy by remember { mutableStateOf(0.dp) }
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            delay(45_000)
            tick++
            sky++
            if (tick % 2 == 0) {
                dx = (-8..8).random().dp
                dy = (-6..6).random().dp
            }
        }
    }
    val (c1, c2) = AMBIENT_SKIES[sky % AMBIENT_SKIES.size]
    val a by animateColorAsState(c1, tween(10_000), label = "a")
    val b by animateColorAsState(c2, tween(10_000), label = "b")
    val ox by animateDpAsState(dx, tween(8_000), label = "x")
    val oy by animateDpAsState(dy, tween(8_000), label = "y")
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(a, b)))) {
        Box(Modifier.fillMaxSize().offset(ox, oy)) { TvDashboard(0, ambient = true) }
    }
}

/** A task line for the TV, most urgent first. */
internal data class TvTask(val text: String, val side: String, val warn: Boolean)

internal fun tvTasks(chat: List<ChatMsg>, chores: List<ChoreOcc>): List<TvTask> {
    val tasks = chat.filter { it.kind == "task" && !it.done }
        .sortedWith(compareBy<ChatMsg>({ !it.open }, { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE }, { -it.at }))
        .map { TvTask(it.text, taskState(it), it.open) }
    return tasks + chores.map { TvTask(it.chore.name, it.assignee.ifBlank { "לא נקבע" }, it.assignee.isBlank()) }
}

internal data class TvData(
    val board: DayBoard,
    val tomorrow: DayBoard,
    val isToday: Boolean,
    /** -1 when the day shown is not today */
    val nowMin: Int,
    val busy: List<String>,
    val free: List<String>,
    val colorOf: Map<String, Color>,
    val todo: List<TvTask>,
    val msgs: List<ChatMsg>,
    val cardColor: Color,
    val wx: Wx? = null,
    /** When to leave, by ride key. */
    val leaves: Map<String, Leave> = emptyMap()
) {
    /** A person's color; for several names ("דנה, מיה") the first one's. */
    fun color(p: String) = colorOf[p] ?: colorOf[p.substringBefore(',').trim()] ?: Tv.ink2
}

@Composable
private fun TvDashboard(offset: Int, ambient: Boolean) {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    LaunchedEffect(Unit) { TvPrefs.load(ctx) }
    val layout by TvPrefs.layout.collectAsState()
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val sessions by db.sessions().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val chores by db.chores().all().collectAsState(initial = emptyList())
    val choreItems by db.choreItems().all().collectAsState(initial = emptyList())
    val birthdays by db.birthdays().all().collectAsState(initial = emptyList())
    val chat by FamilyChat.messages.collectAsState()
    val music by TvMusic.now.collectAsState()
    val wx by WeatherRepo.wx.collectAsState()
    val hidden by WeatherRepo.hidden.collectAsState()
    LaunchedEffect(Unit) { while (true) { WeatherRepo.refresh(ctx); Brief.pull(ctx); delay(30 * 60_000L) } }
    val brief by Brief.today.collectAsState()
    val allLeaves by Routes.leaves.collectAsState()
    val nowMin = rememberNowMin()
    val today = remember(nowMin) { LocalDate.now().toEpochDay() }
    val day = today + offset
    val isToday = offset == 0
    LaunchedEffect(Unit) { while (true) { Places.pull(ctx); delay(30 * 60_000L) } }
    val book by Places.book.collectAsState()
    val board = remember(day, activities, sessions, members, book) { buildDay(day, activities, sessions, peopleOf(members), book.school) }
    val tomorrow = remember(day, activities, sessions, members, book) { buildDay(day + 1, activities, sessions, peopleOf(members), book.school) }
    val busy = board.people.filter { board.slots[it].orEmpty().isNotEmpty() }
    val free = board.people.filter { board.slots[it].orEmpty().isEmpty() }
    val colorOf = remember(board.people) { board.people.withIndex().associate { (i, p) -> p to Tv.people[i % Tv.people.size] } }
    val dayChores = remember(day, chores, choreItems) { choreOccurrences(chores, choreItems, day, day).filter { !it.done } }
    val todo = remember(chat, dayChores) { tvTasks(chat, dayChores) }
    val msgs = chat.filter { (it.kind == "msg" || it.kind == "call") && !it.hidden }.takeLast(2)
    val special = board.holidays.map { "🏖 $it" } + board.events.map { "📅 ${it.label()}" } + birthdays.filter { nextBirthday(it.month, it.day, day) == day }.map { "🎂 ${it.name}" }
    val night = nowMin < 6 * 60 || nowMin >= 22 * 60
    val cardColor = if (ambient) Color.Black.copy(alpha = 0.30f) else Tv.card
    LaunchedEffect(day, board.rides, nowMin / 10) { Routes.refresh(ctx, day, board.rides, if (isToday) nowMin else -1) }
    val rideLeaves = board.rides.mapNotNull { r -> allLeaves[Routes.id(day, r)]?.let { r.key to it } }.toMap()
    val data = TvData(board, tomorrow, isToday, if (isToday) nowMin else -1, busy, free, colorOf, todo, msgs, cardColor, wx, rideLeaves)
    val tipList = remember(wx, board, nowMin / 15, isToday) { wx?.let { tips(board, it, if (isToday) nowMin else -1) }.orEmpty() }.filter { it.key !in hidden }

    Box(
        Modifier.fillMaxSize().then(if (ambient) Modifier else Modifier.background(Tv.bg))
            .alpha(if (night) 0.78f else 1f)
            .padding(horizontal = 48.dp, vertical = 27.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hm(nowMin), fontSize = 50.sp, fontWeight = FontWeight.SemiBold, color = Tv.ink)
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(dayLabel(day), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Tv.ink)
                    Text(
                        when (offset) { 0 -> "היום"; 1 -> "מחר"; -1 -> "אתמול"; else -> if (offset > 0) "בעוד $offset ימים" else "לפני ${-offset} ימים" },
                        fontSize = 16.sp, color = if (isToday) Tv.ink2 else Tv.warn
                    )
                }
                wx?.let { w ->
                    Spacer(Modifier.width(24.dp))
                    if (isToday) {
                        Text(wxIcon(w.nowCode), fontSize = 34.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(deg(w.nowTemp), fontSize = 34.sp, fontWeight = FontWeight.SemiBold, color = Tv.ink)
                        Spacer(Modifier.width(12.dp))
                    }
                    wxDayLine(w, day)?.let { Text(it, fontSize = 16.sp, color = Tv.ink2) }
                }
                Spacer(Modifier.width(20.dp))
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in special.take(3)) TvPill(s, cardColor)
                }
                music?.let { TvPill("🎵 ${it.name}", cardColor, maxWidth = 220.dp) }
            }
            val briefText = brief?.takeIf { isToday && it.day == day }?.text
            if (briefText != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "✨ $briefText", fontSize = 17.sp, color = Tv.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(cardColor).padding(horizontal = 12.dp, vertical = 6.dp)
                )
            } else if (tipList.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (t in tipList.take(2)) Text(
                        "${t.icon} ${t.text}", fontSize = 16.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).clip(RoundedCornerShape(10.dp)).background(cardColor)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (layout) {
                    "spotlight" -> SpotlightBody(data)
                    "timeline" -> TimelineBody(data)
                    "cards" -> CardsBody(data)
                    else -> DeparturesBody(data)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (free.isNotEmpty() && layout != "departures") Text("בלי לוז: " + free.joinToString(", "), fontSize = 14.sp, color = Tv.ink2, maxLines = 1)
                Spacer(Modifier.weight(1f))
                if (wx != null) Text(WeatherRepo.CREDIT + "  ·  ", fontSize = 13.sp, color = Tv.ink3)
                Text(
                    if (ambient) "כל מקש בשלט חוזר ללוח" else "◀ ▶ ימים · OK היום · ▲ תפריט · ▼ שומר מסך",
                    fontSize = 13.sp, color = Tv.ink3
                )
            }
        }
    }
}

// ───────────────────────────── Departures board ─────────────────────────────

@Composable
private fun DeparturesBody(d: TvData) {
    val rows = remember(d.board) { departures(d.board) }
    val past = if (d.isToday) rows.filter { it.doneAt <= d.nowMin } else emptyList()
    val upcoming = if (d.isToday) rows.filter { it.doneAt > d.nowMin } else rows
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel(d.cardColor, Modifier.weight(2.5f).fillMaxHeight()) {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Head("שעה", Modifier.width(64.dp))
                Head("מי", Modifier.width(86.dp))
                Head("מה", Modifier.weight(1f))
                Head("הסעה", Modifier.width(168.dp))
            }
            if (past.isNotEmpty()) Text(
                "${past.size} דברים כבר הסתיימו היום", fontSize = 14.sp, color = Tv.ink3,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
            if (d.isToday) Row(Modifier.padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "עכשיו ${hm(d.nowMin)}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF10151D),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Tv.ink).padding(horizontal = 8.dp, vertical = 1.dp)
                )
                Box(Modifier.weight(1f).height(2.dp).background(Tv.ink))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val per = maxOf(1, (maxHeight / 52.dp).toInt())
                val (page, idx, pages) = rememberPages(upcoming, per, 12_000)
                Column {
                    if (upcoming.isEmpty()) Text(
                        if (d.isToday) "אין עוד דברים היום" else "אין לוז ביום הזה", fontSize = 18.sp, color = Tv.ink2,
                        modifier = Modifier.padding(10.dp)
                    )
                    for ((i, r) in page.withIndex()) DepLine(
                        r, d.color(r.who), first = d.isToday && idx == 0 && i == 0, nowMin = d.nowMin,
                        wet = d.wx?.hourAt(d.board.day, r.time)?.takeIf { it.rain >= 50 }?.let { "☔ ${it.rain}%" }.orEmpty(),
                        leave = d.leaves[r.rideKey]?.let { "🚗 יציאה ${hm(it.leaveMin)}" }.orEmpty()
                    )
                }
                if (pages > 1) PageDots(idx, pages, Modifier.align(Alignment.BottomEnd))
            }
            if (d.isToday) {
                val t = d.tomorrow
                val first = t.slots.values.flatten().minOfOrNull { it.start }
                val open = t.rides.count { it.driver.isBlank() }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF151B24)).padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("מחר", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Tv.ink)
                    Spacer(Modifier.width(10.dp))
                    Text(if (first == null) "אין לוז" else "מתחילים ב-${hm(first)}", fontSize = 15.sp, color = Tv.ink2)
                    Spacer(Modifier.weight(1f))
                    if (open > 0) Text(
                        if (open == 1) "הסעה אחת בלי נהג" else "$open הסעות בלי נהג",
                        fontSize = 15.sp, color = Tv.warn, fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (d.todo.isNotEmpty()) TasksPanel(d, Modifier.fillMaxWidth().weight(1.25f))
            if (d.msgs.isNotEmpty()) ChatPanel(d, Modifier.fillMaxWidth().weight(0.75f))
            if (d.todo.isEmpty() && d.msgs.isEmpty()) RidesPanel(d, 4, Modifier.fillMaxWidth().weight(1f))
            if (d.free.isNotEmpty()) Text("בלי לוז: " + d.free.joinToString(", "), fontSize = 14.sp, color = Tv.ink2, maxLines = 1)
        }
    }
}

@Composable
private fun DepLine(r: DepRow, color: Color, first: Boolean, nowMin: Int, wet: String = "", leave: String = "") {
    Row(
        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp))
            .background(if (first) Color(0xFF222A36) else Color.Transparent).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.width(64.dp)) {
            Text(hm(r.time), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Tv.ink)
            if (first && r.time > nowMin) {
                val m = r.time - nowMin
                Text(if (m < 60) "בעוד $m דק׳" else "בעוד ${m / 60}:${"%02d".format(m % 60)}", fontSize = 11.sp, color = Tv.ink2)
            }
        }
        Row(Modifier.width(86.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(6.dp))
            Text(r.who, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f)) {
            Text(r.what, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = listOf(r.sub, r.where, wet).filter { it.isNotBlank() }.joinToString(" · ")
            if (second.isNotBlank()) Text(second, fontSize = 14.sp, color = Tv.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.width(168.dp)) {
            if (r.warn) Text(
                "⚠ " + r.ride, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Tv.warn, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Tv.warnBg).padding(horizontal = 8.dp, vertical = 3.dp)
            ) else if (r.ride.isNotBlank()) Text(
                r.ride, fontSize = 15.sp, color = Tv.ink2, maxLines = if (leave.isBlank()) 2 else 1, overflow = TextOverflow.Ellipsis
            )
            if (leave.isNotBlank()) Text(leave, fontSize = 13.sp, color = Tv.ink, maxLines = 1)
        }
    }
}

@Composable
private fun Head(t: String, modifier: Modifier) {
    Text(t, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Tv.ink3, modifier = modifier)
}

// ───────────────────────────── Spotlight ─────────────────────────────

@Composable
private fun SpotlightBody(d: TvData) {
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(d.busy) {
        idx = 0
        while (d.busy.size > 1) {
            delay(10_000)
            idx = (idx + 1) % d.busy.size
        }
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel(d.cardColor, Modifier.weight(1.75f).fillMaxHeight()) {
            if (d.busy.isEmpty()) {
                Text("אין לוז ביום הזה", fontSize = 24.sp, color = Tv.ink2)
            } else {
                val p = d.busy[idx % d.busy.size]
                val color = d.color(p)
                val slots = d.board.slots[p].orEmpty().sortedBy { it.start }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(10.dp))
                    Text(p, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = color)
                    Spacer(Modifier.width(14.dp))
                    Text(status(slots, d.nowMin), fontSize = 18.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (s in slots.take(5)) SpotLine(d, p, s, color)
                    More(slots.size - 5)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((i, q) in d.busy.withIndex()) {
                        val on = i == idx % d.busy.size
                        Text(
                            q, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) Color(0xFF10151D) else d.color(q),
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) d.color(q) else Color(0xFF18202C))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(d.cardColor, Modifier.fillMaxWidth()) {
                PanelTitle(if (d.isToday) "כולם עכשיו" else "כולם", "")
                for (p in d.busy.take(6)) Row(Modifier.padding(top = 5.dp)) {
                    Text(p, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = d.color(p), modifier = Modifier.width(72.dp), maxLines = 1)
                    Text(
                        status(d.board.slots[p].orEmpty().sortedBy { it.start }, d.nowMin), fontSize = 15.sp, color = Tv.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            RidesPanel(d, 3, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun SpotLine(d: TvData, p: String, s: Slot, color: Color) {
    val past = d.nowMin >= 0 && s.end <= d.nowMin
    val occKey = s.occ?.key
    val rides = if (occKey == null) emptyList() else d.board.rides.filter { r -> r.occ.key == occKey && r.driver != NONE }
    Row(Modifier.alpha(if (past) 0.5f else 1f)) {
        Text(
            range(s), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (past) Tv.ink2 else color,
            style = Tv.ltr, modifier = Modifier.width(120.dp)
        )
        Column(Modifier.weight(1f)) {
            Text(s.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Tv.ink)
            if (s.place.isNotBlank()) Text(s.place, fontSize = 15.sp, color = Tv.ink2)
            if (rides.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                for (r in rides) {
                    val open = r.driver.isBlank()
                    val who = when { open -> "עוד אין מי שלוקח"; r.driver == ALONE -> "לבד"; else -> r.driver }
                    Text(
                        "${hm(r.time)} ${if (r.pickup) "איסוף" else "הבאה"}: $who", fontSize = 14.sp,
                        fontWeight = if (open) FontWeight.Bold else FontWeight.Normal, color = if (open) Tv.warn else Tv.ink,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (open) Tv.warnBg else Color(0xFF232B37))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

private fun range(s: Slot) = hm(s.start) + "-" + hm(s.end)

private fun status(slots: List<Slot>, nowMin: Int): String =
    if (nowMin < 0) (slots.firstOrNull()?.let { "מתחיל ב-${hm(it.start)}" } ?: "אין לוז")
    else statusText(slots, nowMin, true).let { (a, b) -> if (b.isBlank()) a else "$a · $b" }

// ───────────────────────────── Timeline ─────────────────────────────

@Composable
private fun TimelineBody(d: TvData) {
    val all = d.busy.flatMap { d.board.slots[it].orEmpty() }
    val startH = ((all.minOfOrNull { it.start } ?: (8 * 60)) / 60).coerceIn(5, 12)
    val endH = maxOf(startH + 8, ((all.maxOfOrNull { it.end } ?: (18 * 60)) + 59) / 60).coerceAtMost(24)
    val span = (endH - startH) * 60f
    // The time line gets the full height (lanes need room for their words); rides, tasks and chat sit beside it.
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel(d.cardColor, Modifier.weight(2.3f).fillMaxHeight()) {
            if (d.busy.isEmpty()) {
                Text("אין לוז ביום הזה", fontSize = 24.sp, color = Tv.ink2)
            } else BoxWithConstraints(Modifier.fillMaxSize()) {
                val nameW = 84.dp
                val track = maxWidth - nameW - 10.dp
                fun x(min: Int): Dp = track * ((min - startH * 60) / span).coerceIn(0f, 1f)
                val laneH = ((maxHeight - 30.dp) / d.busy.size - 10.dp).coerceIn(30.dp, 64.dp)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row {
                        Spacer(Modifier.width(nameW + 10.dp))
                        Box(Modifier.width(track).height(20.dp)) {
                            for (h in startH..endH step (if (endH - startH > 12) 2 else 1)) Text(
                                "%02d".format(h % 24), fontSize = 13.sp, color = Tv.ink3,
                                modifier = Modifier.offset(x = x(h * 60) - 9.dp)
                            )
                        }
                    }
                    for (p in d.busy) Lane(d, p, nameW, track, laneH, ::x)
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RidesPanel(d, 3, Modifier.fillMaxWidth().weight(1.3f))
            if (d.todo.isNotEmpty()) TasksPanel(d, Modifier.fillMaxWidth().weight(1f), per = 2)
            if (d.msgs.isNotEmpty()) ChatPanel(d, Modifier.fillMaxWidth().weight(0.8f))
        }
    }
}

@Composable
private fun Lane(d: TvData, p: String, nameW: Dp, track: Dp, laneH: Dp, x: (Int) -> Dp) {
    val color = d.color(p)
    val twoLines = laneH >= 48.dp
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(p, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, modifier = Modifier.width(nameW))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(track).height(laneH).clip(RoundedCornerShape(10.dp)).background(Color(0xFF151B24))) {
            for (s in d.board.slots[p].orEmpty()) {
                val w = (x(s.end) - x(s.start)).coerceAtLeast(6.dp)
                val inside = w >= 90.dp
                Box(
                    Modifier.offset(x = x(s.start)).width(w).fillMaxHeight().padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.16f))
                        .border(1.dp, color.copy(alpha = 0.9f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (inside) Column(Modifier.padding(horizontal = 8.dp)) {
                        Text(s.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (twoLines) Text(range(s), fontSize = 12.sp, color = Tv.ink2, style = Tv.ltr, maxLines = 1)
                    }
                }
                // A short block gets its label beside it instead of a cut one inside.
                if (!inside) Text(
                    "${s.title} ${hm(s.start)}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterStart).offset(x = x(s.start) + w + 6.dp)
                )
            }
            // Rides: a small dot at the bottom edge (amber = nobody is driving yet).
            for (r in d.board.rides.filter { r -> r.driver != NONE && il.family.hub.sched.whoList(r.who).any { it.equals(p.trim(), true) } }) Box(
                Modifier.align(Alignment.BottomStart).offset(x = x(r.time) - 5.dp).size(10.dp).clip(CircleShape)
                    .background(if (r.driver.isBlank()) Tv.warn else Tv.ink2)
            )
            if (d.nowMin >= 0) {
                Box(Modifier.width(x(d.nowMin)).fillMaxHeight().background(Color.Black.copy(alpha = 0.35f)))
                Box(Modifier.offset(x = x(d.nowMin)).width(2.dp).fillMaxHeight().background(Tv.ink))
            }
        }
    }
}

// ───────────────────────────── Cards ─────────────────────────────

@Composable
private fun CardsBody(d: TvData) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(2.25f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (d.busy.isEmpty()) {
                Panel(d.cardColor, Modifier.fillMaxSize()) { Text("אין לוז ביום הזה", fontSize = 24.sp, color = Tv.ink2) }
            } else {
                val cols = when (d.busy.size) { 1, 2, 3 -> d.busy.size; 4 -> 2; 5, 6 -> 3; else -> 4 }
                val rows = d.busy.chunked(cols)
                val maxLines = if (rows.size == 1) 6 else 2
                for (row in rows) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (p in row) PersonCard(
                            p, d.color(p), d.board.slots[p].orEmpty().sortedBy { it.start }, d.nowMin, maxLines, d.cardColor,
                            Modifier.weight(1f).fillMaxHeight()
                        )
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RidesPanel(d, 3, Modifier.fillMaxWidth().weight(1.3f))
            if (d.todo.isNotEmpty()) TasksPanel(d, Modifier.fillMaxWidth().weight(1f), per = 2)
            if (d.msgs.isNotEmpty()) ChatPanel(d, Modifier.fillMaxWidth().weight(0.8f))
        }
    }
}

@Composable
private fun PersonCard(name: String, color: Color, slots: List<Slot>, nowMin: Int, maxLines: Int, bg: Color, modifier: Modifier) {
    val current = if (nowMin >= 0) slots.firstOrNull { nowMin in it.start until it.end } else null
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(bg).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(name, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
        }
        Text(
            status(slots, nowMin), fontSize = 15.sp, color = if (current != null) Tv.ink else Tv.ink2, maxLines = 2,
            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
        )
        val upcoming = if (nowMin >= 0) slots.filter { it.end > nowMin } else slots
        for (s in upcoming.take(maxLines)) {
            Text(
                range(s), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (s === current) color else Tv.ink2,
                style = Tv.ltr, modifier = Modifier.padding(top = 4.dp)
            )
            Text(s.title, fontSize = 16.sp, color = Tv.ink, maxLines = 2, fontWeight = if (s === current) FontWeight.Bold else FontWeight.Normal)
        }
        More(upcoming.size - maxLines)
    }
}

// ───────────────────────────── Shared panels ─────────────────────────────

@Composable
private fun RidesPanel(d: TvData, max: Int, modifier: Modifier) {
    val rides = d.board.rides.filter { it.driver != NONE && (d.nowMin < 0 || it.time >= d.nowMin - 15) }.sortedBy { it.time }
    Panel(d.cardColor, modifier) {
        PanelTitle("🚗 הסעות", if (rides.isNotEmpty()) "${rides.size}" else "")
        if (rides.isEmpty()) Text(if (d.isToday) "אין עוד הסעות היום" else "אין הסעות", fontSize = 15.sp, color = Tv.ink2)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val per = minOf(max, maxOf(1, (maxHeight / 46.dp).toInt()))
            val (page, idx, pages) = rememberPages(rides, per, 9_000)
            Column {
                for (r in page) {
                    val open = r.driver.isBlank()
                    Row(Modifier.padding(top = 6.dp)) {
                        Text(hm(r.time), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Tv.ink, modifier = Modifier.width(52.dp))
                        Column {
                            Text(
                                (if (r.pickup) "איסוף " else "הבאה של ") + r.who + " · " + r.title, fontSize = 15.sp, color = Tv.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                when { open -> "⚠ עוד אין מי שלוקח"; r.driver == ALONE -> if (r.pickup) "חוזר/ת לבד" else "הולך/ת לבד"; else -> (if (r.walk) "👣 " else "🚗 ") + r.driver },
                                fontSize = 13.sp, color = if (open) Tv.warn else Tv.ink2, maxLines = 1
                            )
                        }
                    }
                }
            }
            if (pages > 1) PageDots(idx, pages, Modifier.align(Alignment.BottomEnd))
        }
    }
}

/** Tasks: the most urgent first; when there are more than fit, they turn pages by themselves. */
@Composable
private fun TasksPanel(d: TvData, modifier: Modifier, per: Int = 3) {
    Panel(d.cardColor, modifier) {
        PanelTitle("📌 משימות", "${d.todo.size}")
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val fit = minOf(per, maxOf(1, (maxHeight / 44.dp).toInt()))
            val (page, idx, pages) = rememberPages(d.todo, fit, 8_000)
            Column {
                for (t in page) Column(Modifier.padding(top = 6.dp)) {
                    Text(t.text, fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t.side, fontSize = 13.sp, color = if (t.warn) Tv.warn else Tv.ink2, maxLines = 1)
                }
            }
            if (pages > 1) PageDots(idx, pages, Modifier.align(Alignment.BottomEnd))
        }
    }
}

@Composable
private fun ChatPanel(d: TvData, modifier: Modifier) {
    Panel(d.cardColor, modifier) {
        PanelTitle("💬 צ'אט", "")
        for (m in d.msgs) Text(
            "${m.from}: ${m.text}", fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

/** Splits [items] into pages of [per] and turns them every [periodMs]. Returns (this page, its index, page count). */
@Composable
private fun <T> rememberPages(items: List<T>, per: Int, periodMs: Long): Triple<List<T>, Int, Int> {
    val pages = maxOf(1, (items.size + per - 1) / per)
    var page by remember { mutableIntStateOf(0) }
    LaunchedEffect(pages, per) {
        page = 0
        while (pages > 1) {
            delay(periodMs)
            page = (page + 1) % pages
        }
    }
    val p = page.coerceAtMost(pages - 1)
    return Triple(items.drop(p * per).take(per), p, pages)
}

@Composable
private fun PageDots(idx: Int, pages: Int, modifier: Modifier) {
    Row(modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until pages) Box(
            Modifier.width(if (i == idx) 18.dp else 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp))
                .background(if (i == idx) Tv.ink else Color(0xFF4A5465))
        )
    }
}

@Composable
private fun Panel(bg: Color, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(bg)
            .border(1.dp, if (bg == Tv.card) Tv.cardLine else Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        content = content
    )
}

@Composable
private fun PanelTitle(t: String, count: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(t, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Tv.ink)
        if (count.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(count, fontSize = 14.sp, color = Tv.ink2)
        }
    }
}

@Composable
private fun More(n: Int) {
    if (n > 0) Text("+$n עוד", fontSize = 14.sp, color = Tv.ink2, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun TvPill(t: String, bg: Color, maxWidth: Dp = 300.dp) {
    Text(
        t, fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = maxWidth).clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 14.dp, vertical = 6.dp)
    )
}
