package il.family.hub

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role as SemanticRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.DayProgress
import il.family.hub.sched.Habit
import il.family.hub.sched.TaskCat
import il.family.hub.sched.TaskGroup
import il.family.hub.sched.taskCat
import il.family.hub.sched.taskGroup
import il.family.hub.sched.taskLinks
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

// ------------------------------------------------------------------ the clean look: flat cards, one coloured icon each

val HabitGreen = Color(0xFF22A861)

/** A flat card: no shadow, no border, quiet corners. The colour comes only from the icon inside. */
@Composable
fun FlatCard(onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Surface(
        shape = shape, color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth().clip(shape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) { content() }
}

@Composable
fun IconTile(icon: ImageVector, color: Color, size: Dp = 40.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(size * 0.55f)) }
}

/** A quiet heading between groups. */
@Composable
fun GroupLabel(text: String, warn: Boolean = false) {
    Text(
        text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp)
    )
}

/** Two or three views of one screen, as one control. */
@Composable
fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp)) {
        options.forEachIndexed { i, t ->
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                    .background(if (i == selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .clickable(role = SemanticRole.Tab) { onSelect(i) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    t, fontSize = 14.sp, maxLines = 1, fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (i == selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The round tick at the end of a row (a 48 dp touch area). */
@Composable
fun RoundCheck(done: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(role = SemanticRole.Checkbox, onClick = onClick)
            .semantics { contentDescription = if (done) "$label, בוצע" else "$label, לסמן שבוצע" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (done) HabitGreen else Color.Transparent)
                .border(2.dp, if (done) HabitGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center
        ) { if (done) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) }
    }
}

private fun catIcon(c: TaskCat): ImageVector = when (c) {
    TaskCat.HEALTH -> Icons.Rounded.LocalHospital
    TaskCat.SCHOOL -> Icons.Rounded.School
    TaskCat.SHOP -> Icons.Rounded.ShoppingCart
    TaskCat.HOME -> Icons.Rounded.Home
    TaskCat.ERRAND -> Icons.Rounded.Description
    TaskCat.OTHER -> Icons.Rounded.TaskAlt
}

@Composable
fun CatTile(c: TaskCat, size: Dp = 40.dp) = IconTile(catIcon(c), Color(c.color), size)

fun ChatMsg.category(): TaskCat = taskCat(cat, text)

// ------------------------------------------------------------------ one task

fun endOfToday(): Long = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1

/** "היום 19:00", "מחר 08:00", "17/01 20:00". */
fun dueLabel(ms: Long): String {
    val d = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val t = "%02d:%02d".format(d.hour, d.minute)
    return when (d.toLocalDate().toEpochDay() - LocalDate.now().toEpochDay()) {
        0L -> "היום $t"
        1L -> "מחר $t"
        -1L -> "אתמול $t"
        else -> "%d/%d %s".format(d.dayOfMonth, d.monthValue, t)
    }
}

/** Finishing a task from anywhere: saved for everyone, counted in my day, and a small celebration. */
fun completeTask(ctx: Context, t: ChatMsg) {
    MyDay.finished(ctx, t.id)
    Celebrate.now(ctx, "כל הכבוד!")
    bgScope.launch { FamilyChat.done(ctx, t.id) }
}

/**
 * A task as one calm row: what it is about (icon), what to do, when and whose; the action at the end. Details, the
 * place, links and files open with a tap.
 */
@Composable
fun TaskCard(t: ChatMsg, me: String, parent: Boolean, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val late = taskGroup(t.dueAt, System.currentTimeMillis(), endOfToday()) == TaskGroup.LATE
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    FlatCard(onOpen) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CatTile(t.category())
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(t.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val line = listOfNotNull(dueLabel(t.dueAt).takeIf { t.dueAt > 0 }, t.owner.takeIf { it.isNotBlank() && !t.mine(me) }, "עוד לא נלקחה".takeIf { t.open && t.dueAt <= 0 })
                    if (line.isNotEmpty()) Text(line.joinToString(" · "), fontSize = 13.sp, color = if (late) MaterialTheme.colorScheme.error else quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    for (i in marks(t)) Icon(i, contentDescription = null, tint = quiet, modifier = Modifier.size(15.dp))
                }
            }
            when {
                t.open -> Surface(
                    onClick = { bgScope.launch { FamilyChat.claim(ctx, t.id) } }, shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.padding(end = 6.dp)
                ) { Text("אני לוקח", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
                parent || t.mine(me) || t.from.trim().equals(me.trim(), true) -> RoundCheck(false, t.text) { completeTask(ctx, t) }
            }
        }
    }
}

/** Small marks for what waits behind the tap. */
private fun marks(t: ChatMsg): List<ImageVector> = buildList {
    if (t.place.isNotBlank()) add(Icons.Rounded.Place)
    if (taskLinks(t.text, t.notes).isNotEmpty()) add(Icons.Rounded.Link)
    if (t.photoId.isNotBlank()) add(Icons.Rounded.Image)
    if (t.voiceId.isNotBlank()) add(Icons.Rounded.Mic)
    if (t.fileId.isNotBlank()) add(Icons.Rounded.AttachFile)
}

// ------------------------------------------------------------------ my day

/** The tasks finished today on this phone (the family's data keeps who finished a task, not when). */
object MyDay {
    val doneIds = MutableStateFlow<Set<String>>(emptySet())
    private fun p(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
    fun load(ctx: Context) {
        val today = LocalDate.now().toEpochDay()
        doneIds.value = if (p(ctx).getLong("myday", -1) == today) p(ctx).getStringSet("myday_ids", emptySet()).orEmpty().toSet() else emptySet()
    }
    fun finished(ctx: Context, id: String) {
        load(ctx)
        val ids = doneIds.value + id
        p(ctx).edit().putLong("myday", LocalDate.now().toEpochDay()).putStringSet("myday_ids", ids).apply()
        doneIds.value = ids
    }
}

@Composable
fun ProgressCard(p: DayProgress) {
    if (p.total == 0) return
    val part by animateFloatAsState(p.part, tween(600), label = "progress")
    val color = if (p.all) HabitGreen else MaterialTheme.colorScheme.secondary
    FlatCard {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (p.all) "סיימת הכול להיום" else "ההתקדמות שלי היום", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("${p.done} מתוך ${p.total} הושלמו", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { part }, modifier = Modifier.size(56.dp), color = color, trackColor = color.copy(alpha = 0.16f), strokeWidth = 6.dp)
                if (p.all) Icon(Icons.Rounded.Check, contentDescription = null, tint = color) else Text("${(p.part * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ------------------------------------------------------------------ habits

private class HabitLook(val id: String, val icon: ImageVector, val color: Color, val label: String)
private val habitLooks = listOf(
    HabitLook("book", Icons.Rounded.AutoStories, Color(0xFFF59E0B), "קריאה"),
    HabitLook("study", Icons.Rounded.School, Color(0xFF3B82F6), "לימודים"),
    HabitLook("water", Icons.Rounded.WaterDrop, Color(0xFF0EA5E9), "מים"),
    HabitLook("sport", Icons.Rounded.FitnessCenter, HabitGreen, "ספורט"),
    HabitLook("music", Icons.Rounded.MusicNote, Color(0xFFD946EF), "נגינה"),
    HabitLook("home", Icons.Rounded.Home, Color(0xFF14B8A6), "בית"),
    HabitLook("star", Icons.Rounded.Star, Color(0xFF8B5CF6), "אחר")
)
private fun look(id: String) = habitLooks.firstOrNull { it.id == id } ?: habitLooks.last()

/** A habit today: a tick for a simple one, + and - with a bar for one that is counted. */
@Composable
fun HabitRow(h: Habit, person: String, count: Int, showPerson: Boolean, onEdit: (() -> Unit)?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val l = look(h.icon)
    val done = count >= h.target
    fun tap(up: Boolean) {
        scope.launch { if (withContext(kotlinx.coroutines.Dispatchers.IO) { FamilyConfig.count(ctx, h, person, LocalDate.now().toEpochDay(), up) }) Celebrate.now(ctx, "כל הכבוד!") }
    }
    FlatCard(onEdit) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(l.icon, l.color)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(h.name + if (showPerson) " · $person" else "", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (h.target > 1) {
                    Text("$count מתוך ${h.target} ${h.unit}".trim(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val c = if (done) HabitGreen else l.color
                    LinearProgressIndicator(progress = { (count.toFloat() / h.target).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = c, trackColor = c.copy(alpha = 0.16f))
                } else Text(if (done) "בוצע היום" else "עוד לא היום", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (h.target > 1) Row {
                StepButton(Icons.Rounded.Remove, l.color, "פחות ${h.name}", count > 0) { tap(false) }
                StepButton(if (done) Icons.Rounded.Check else Icons.Rounded.Add, if (done) HabitGreen else l.color, "עוד ${h.name}", !done) { tap(true) }
            } else RoundCheck(done, h.name) { tap(!done) }
        }
    }
}

@Composable
private fun StepButton(icon: ImageVector, color: Color, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = SemanticRole.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(20.dp))
        }
    }
}

/** New habit, or a change to one (parents). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HabitDialog(initial: Habit?, names: List<String>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var icon by remember { mutableStateOf(initial?.icon ?: "book") }
    var who by remember { mutableStateOf(initial?.who?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()) }
    var counted by remember { mutableStateOf((initial?.target ?: 1) > 1) }
    var target by remember { mutableStateOf((initial?.target?.takeIf { it > 1 } ?: 20).toString()) }
    var step by remember { mutableStateOf((initial?.step ?: 1).toString()) }
    var unit by remember { mutableStateOf(initial?.unit?.ifBlank { null } ?: "דקות") }
    var days by remember { mutableIntStateOf(initial?.days ?: 0x7F) }
    var sure by remember { mutableStateOf(false) }
    val n = target.toIntOrNull() ?: 0
    fun run(block: suspend () -> String?) {
        onDismiss()
        bgScope.launch { block()?.let { e -> withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, e) } } }
    }
    AlertDialog(
        onDismissRequest = onDismiss, shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "הרגל חדש" else "עריכת הרגל") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("מה עושים (קריאה, שתיית מים)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in habitLooks) Box(
                        Modifier.clip(RoundedCornerShape(16.dp)).border(2.dp, if (l.id == icon) l.color else Color.Transparent, RoundedCornerShape(16.dp))
                            .clickable { icon = l.id }.semantics { contentDescription = l.label }.padding(4.dp)
                    ) { IconTile(l.icon, l.color) }
                }
                Segments(listOf("פעם ביום", "עם מונה"), if (counted) 1 else 0) { counted = it == 1 }
                if (counted) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val num = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number)
                        OutlinedTextField(target, { target = it.filter(Char::isDigit).take(4) }, label = { Text("יעד ליום") }, singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.medium)
                        OutlinedTextField(step, { step = it.filter(Char::isDigit).take(3) }, label = { Text("כל לחיצה") }, singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.medium)
                    }
                    Chips(listOf("דקות", "עמודים", "כוסות", "פעמים").map { it to it }, unit) { unit = it }
                }
                Text("למי (בלי בחירה = לכולם)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in names) FilterChip(selected = p in who, onClick = { who = if (p in who) who - p else who + p }, label = { Text(p) })
                }
                Text("באילו ימים", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DAY_NAMES.forEachIndexed { i, d -> FilterChip(selected = days and (1 shl i) != 0, onClick = { days = days xor (1 shl i) }, label = { Text(d) }) }
                }
                if (initial != null) TextButton(onClick = { if (sure) run { FamilyConfig.deleteHabit(ctx, initial) } else sure = true }) {
                    Text(if (sure) "ללחוץ שוב כדי למחוק לכולם" else "מחיקת ההרגל", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank() && days != 0 && (!counted || n > 1), onClick = {
                val h = Habit(
                    initial?.id ?: "", name.trim(), names.filter { it in who }.joinToString(","), if (counted) n else 1,
                    if (counted) unit else "", if (counted) (step.toIntOrNull() ?: 1).coerceIn(1, n) else 1, days, icon
                )
                run { FamilyConfig.saveHabit(ctx, h) }
            }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

// ------------------------------------------------------------------ celebration

/** A short burst of confetti when something is finished. Off per phone in the settings, and with the phone's animations off. */
object Celebrate {
    val text = MutableStateFlow<Pair<Long, String>?>(null)
    fun on(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean("celebrate", true)
    fun set(ctx: Context, v: Boolean) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putBoolean("celebrate", v).apply()
    fun now(ctx: Context, s: String) { if (on(ctx)) text.value = System.nanoTime() to s }
}

private class Bit(val angle: Float, val speed: Float, val color: Color, val spin: Float, val w: Float)

/** Drawn over the whole app; it takes no touches. */
@Composable
fun CelebrationLayer() {
    val shot by Celebrate.text.collectAsState()
    val s = shot ?: return
    val t = remember(s.first) { Animatable(0f) }
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    val bits = remember(s.first) {
        val colors = listOf(Color(0xFFF25C3B), Color(0xFF14B8A6), Color(0xFFFFB020), Color(0xFF3B82F6), Color(0xFFD946EF), HabitGreen)
        List(42) { Bit(Random.nextFloat() * 6.283f, 0.45f + Random.nextFloat() * 0.55f, colors[it % colors.size], Random.nextFloat() * 720f - 360f, 5f + Random.nextFloat() * 4f) }
    }
    LaunchedEffect(s.first) {
        if (moving) t.animateTo(1f, tween(1300, easing = LinearEasing)) else delay(1200)
        if (Celebrate.text.value == s) Celebrate.text.value = null
    }
    val fade = if (t.value > 0.7f) (1f - t.value) / 0.3f else 1f
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (moving) Canvas(Modifier.fillMaxSize()) {
            val reach = minOf(size.width, size.height) * 0.42f
            val out = 1f - (1f - t.value) * (1f - t.value) * (1f - t.value)
            for (b in bits) {
                val x = center.x + kotlin.math.cos(b.angle) * reach * b.speed * out
                val y = center.y + kotlin.math.sin(b.angle) * reach * b.speed * out + size.height * 0.10f * t.value * t.value
                val w = b.w.dp.toPx()
                rotate(b.spin * t.value, Offset(x, y)) { drawRect(b.color.copy(alpha = fade.coerceIn(0f, 1f)), Offset(x - w / 2, y - w / 4), Size(w, w / 2)) }
            }
        }
        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface.copy(alpha = fade.coerceIn(0f, 1f)), shadowElevation = if (fade > 0.95f) 8.dp else 0.dp) {
            Row(Modifier.padding(start = 10.dp, end = 20.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(HabitGreen.copy(alpha = fade.coerceIn(0f, 1f))), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White) }
                Text(s.second, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = fade.coerceIn(0f, 1f)), textDecoration = TextDecoration.None)
            }
        }
    }
}

// ------------------------------------------------------------------ settings

/** This phone: the celebration switch. */
@Composable
fun CelebrateCard() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Celebrate.on(ctx)) }
    FlatCard {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("חגיגה כשמסיימים משימה", fontWeight = FontWeight.SemiBold)
                Text("אנימציה קצרה, בטלפון הזה בלבד", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = { on = it; Celebrate.set(ctx, it); if (it) Celebrate.now(ctx, "ככה זה נראה") })
        }
    }
}

/** The whole family: which parts of the app are shown. */
@Composable
fun FeaturesCard() {
    val ctx = LocalContext.current
    val off by FamilyConfig.off.collectAsState()
    LaunchedEffect(Unit) { FamilyConfig.load(ctx) }
    FlatCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("מה מופיע באפליקציה", style = MaterialTheme.typography.titleMedium)
            Text("כיבוי רק מסתיר מהמסכים של כל המשפחה. שום דבר לא נמחק, וההתראות ממשיכות.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (f in Feature.entries) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.title, fontWeight = FontWeight.SemiBold)
                    Text(f.about, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = f.id !in off, onCheckedChange = { v ->
                    bgScope.launch { FamilyConfig.show(ctx, f, v)?.let { e -> withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, e) } } }
                })
            }
        }
    }
}
