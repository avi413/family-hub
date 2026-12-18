package il.family.hub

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.NONE
import il.family.hub.sched.Ride
import il.family.hub.sched.Slot
import il.family.hub.sched.buildDay
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import kotlinx.coroutines.delay
import java.time.LocalDate

/*
 * The family screen on a TV, designed for reading from the couch ("10-foot UI"):
 * light text on a dark background, no pure white, no thin fonts, cool colors (warm/orange is hard to read on TVs),
 * a 48×27 dp safe margin, and everything fits on one screen (no scrolling; long lists end with "+N עוד").
 * Each person has a calm accent color used for a thin bar and their name, never as a background behind text.
 */

private object Tv {
    val bg = Brush.verticalGradient(listOf(Color(0xFF0D1117), Color(0xFF131A24)))
    val card = Color(0xFF1A212C)
    val cardLine = Color(0xFF283141)
    val ink = Color(0xFFF1F3F6)
    val ink2 = Color(0xFFAEB7C4)
    val ink3 = Color(0xFF6F7B8C)
    val warn = Color(0xFFF2C46D)
    val people = listOf(
        Color(0xFF8AB4F8), Color(0xFF6FD3C7), Color(0xFFC3A6FF), Color(0xFF9BD49A),
        Color(0xFFF4A7B9), Color(0xFF7CCBFF), Color(0xFFE0B3FF), Color(0xFFD9C38F)
    )
}

/** Slow, dark color fields for the screensaver: text stays as readable as on the board. */
private val AMBIENT_SKIES = listOf(
    Color(0xFF0B1A33) to Color(0xFF2A1B4A), Color(0xFF062A2E) to Color(0xFF0E1F3A), Color(0xFF2A0F2F) to Color(0xFF101C3A),
    Color(0xFF0D2A1E) to Color(0xFF1A2333), Color(0xFF1E1236) to Color(0xFF0B2A3A), Color(0xFF2B1A12) to Color(0xFF171C2E)
)

/** The board on the TV: browse days with the remote (◀ next day, ▶ previous day, OK today). */
@Composable
fun TvBoard() {
    var offset by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) { } }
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

@Composable
private fun TvDashboard(offset: Int, ambient: Boolean) {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val sessions by db.sessions().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val chores by db.chores().all().collectAsState(initial = emptyList())
    val choreItems by db.choreItems().all().collectAsState(initial = emptyList())
    val birthdays by db.birthdays().all().collectAsState(initial = emptyList())
    val chat by FamilyChat.messages.collectAsState()
    val music by TvMusic.now.collectAsState()
    val nowMin = rememberNowMin()
    val today = remember(nowMin) { LocalDate.now().toEpochDay() }
    val day = today + offset
    val isToday = offset == 0
    val board = remember(day, activities, sessions, members) { buildDay(day, activities, sessions, peopleOf(members)) }
    val busy = board.people.filter { board.slots[it].orEmpty().isNotEmpty() }
    val free = board.people.filter { board.slots[it].orEmpty().isEmpty() }
    val colorOf = remember(board.people) { board.people.withIndex().associate { (i, p) -> p to Tv.people[i % Tv.people.size] } }
    val dayChores = remember(day, chores, choreItems) { choreOccurrences(chores, choreItems, day, day).filter { !it.done } }
    val special = board.holidays.map { "🏖 $it" } + birthdays.filter { nextBirthday(it.month, it.day, day) == day }.map { "🎂 ${it.name}" }
    // Late at night the whole screen is dimmer.
    val night = nowMin < 6 * 60 || nowMin >= 22 * 60
    val cardColor = if (ambient) Color.Black.copy(alpha = 0.30f) else Tv.card

    Box(
        Modifier.fillMaxSize().then(if (ambient) Modifier else Modifier.background(Tv.bg))
            .alpha(if (night) 0.78f else 1f)
            .padding(horizontal = 48.dp, vertical = 27.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            // ── Header ─────────────────────────────────────────────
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
                Spacer(Modifier.width(20.dp))
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in special.take(3)) Pill(s, cardColor)
                }
                music?.let { Pill("🎵 ${it.name}", cardColor, maxWidth = 220.dp) }
            }
            Spacer(Modifier.height(14.dp))

            // ── Body ──────────────────────────────────────────────
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // People
                Column(Modifier.weight(2.25f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (busy.isEmpty()) Panel(cardColor, Modifier.fillMaxSize()) {
                        Text(if (board.holidays.isNotEmpty()) "🏖 יום חופש" else "אין לוז ביום הזה", fontSize = 24.sp, color = Tv.ink2)
                    } else {
                        val cols = when (busy.size) { 1, 2, 3 -> busy.size; 4 -> 2; 5, 6 -> 3; else -> 4 }
                        val rows = busy.chunked(cols)
                        val maxLines = if (rows.size == 1) 8 else 4
                        for (row in rows) {
                            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (p in row) PersonCard(
                                    p, colorOf[p] ?: Tv.people[0], board.slots[p].orEmpty().sortedBy { it.start },
                                    if (isToday) nowMin else -1, maxLines, cardColor, Modifier.weight(1f).fillMaxHeight()
                                )
                                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                // Rides, tasks, chat
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val rides = board.rides.filter { it.driver != NONE && (!isToday || it.time >= nowMin - 15) }.sortedBy { it.time }
                    Panel(cardColor, Modifier.fillMaxWidth().weight(1.3f)) {
                        PanelTitle("🚗 הסעות ואיסופים", if (rides.isNotEmpty()) "${rides.size}" else "")
                        if (rides.isEmpty()) Text(if (isToday) "אין עוד הסעות היום" else "אין הסעות", fontSize = 16.sp, color = Tv.ink2)
                        val shown = rides.take(4)
                        for (r in shown) RideLine(r, colorOf[r.who] ?: Tv.ink2)
                        More(rides.size - shown.size)
                    }
                    val tasks = chat.filter { it.kind == "task" && !it.done }
                    val todo = tasks.map { it.text to taskState(it) } + dayChores.map { it.chore.name to it.assignee.ifBlank { "לא נקבע" } }
                    if (todo.isNotEmpty()) Panel(cardColor, Modifier.fillMaxWidth().weight(1f)) {
                        PanelTitle("📌 משימות", "${todo.size}")
                        val shown = todo.take(3)
                        for ((t, who) in shown) TwoLine(t, who, warn = who.startsWith("✋") || who == "לא נקבע")
                        More(todo.size - shown.size)
                    }
                    val msgs = chat.filter { it.kind == "msg" || it.kind == "call" }.takeLast(2)
                    if (msgs.isNotEmpty()) Panel(cardColor, Modifier.fillMaxWidth().weight(0.8f)) {
                        PanelTitle("💬 צ'אט", "")
                        for (m in msgs) Text(
                            "${m.from}: ${m.text}", fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }

            // ── Footer ────────────────────────────────────────────
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (free.isNotEmpty()) Text("בלי לוז: " + free.joinToString(", "), fontSize = 14.sp, color = Tv.ink2, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text(
                    if (ambient) "כל מקש בשלט חוזר ללוח" else "◀ ▶ ימים · OK היום · ▲ מוזיקה · ▼ שומר מסך",
                    fontSize = 13.sp, color = Tv.ink3
                )
            }
        }
    }
}

@Composable
private fun PersonCard(name: String, color: Color, slots: List<Slot>, nowMin: Int, maxLines: Int, bg: Color, modifier: Modifier) {
    val current = if (nowMin >= 0) slots.firstOrNull { nowMin in it.start until it.end } else null
    val next = if (nowMin >= 0) slots.firstOrNull { it.start > nowMin } else null
    val status = when {
        nowMin < 0 -> "מתחיל ב-${hm(slots.first().start)}"
        current != null -> "עכשיו: ${title(current)} · עד ${hm(current.end)}"
        next != null -> "בבית · ${title(next)} ב-${hm(next.start)}"
        else -> "סיים להיום"
    }
    Row(modifier.clip(RoundedCornerShape(18.dp)).background(bg)) {
        Box(Modifier.width(5.dp).fillMaxHeight().background(color))
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(8.dp))
                Text(name, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
            }
            Text(
                status, fontSize = 15.sp, color = if (current != null) Tv.ink else Tv.ink2, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
            )
            // Today: past items are dim, the current one is bright. Up to [maxLines], then "+N".
            val upcoming = if (nowMin >= 0) slots.filter { it.end > nowMin } else slots
            val list = (if (nowMin >= 0 && upcoming.size < maxLines) slots.takeLast(maxLines) else upcoming.take(maxLines))
            for (s in list) {
                val past = nowMin >= 0 && s.end <= nowMin
                val isNow = s === current
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        hm(s.start) + "–" + hm(s.end), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        color = when { isNow -> color; past -> Tv.ink3; else -> Tv.ink2 }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        title(s), fontSize = 15.sp, color = if (past) Tv.ink3 else Tv.ink,
                        fontWeight = if (isNow) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            More(upcoming.size - list.count { nowMin < 0 || it.end > nowMin })
        }
    }
}

private fun title(s: Slot) = (if (s.school) "🏫 " else "") + s.title

@Composable
private fun RideLine(r: Ride, color: Color) {
    val open = r.driver.isBlank()
    Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.Top) {
        Text(hm(r.time), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Tv.ink, modifier = Modifier.width(52.dp))
        Column {
            Text(
                (if (r.pickup) "איסוף " else "הבאה של ") + r.who + " · " + r.title,
                fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                when {
                    open -> "⚠ עוד אין מי שלוקח"
                    r.driver == ALONE -> if (r.pickup) "חוזר/ת לבד" else "הולך/ת לבד"
                    else -> "🚗 " + r.driver
                },
                fontSize = 14.sp, color = if (open) Tv.warn else Tv.ink2, maxLines = 1
            )
        }
    }
}

@Composable
private fun TwoLine(text: String, side: String, warn: Boolean) {
    Column(Modifier.padding(top = 6.dp)) {
        Text(text, fontSize = 15.sp, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(side, fontSize = 13.sp, color = if (warn) Tv.warn else Tv.ink2, maxLines = 1)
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
private fun Pill(t: String, bg: Color, maxWidth: Dp = 300.dp, size: TextUnit = 15.sp) {
    Text(
        t, fontSize = size, color = Tv.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = maxWidth).clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 14.dp, vertical = 6.dp)
    )
}
