package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.data.Member
import il.family.hub.sched.*
import kotlinx.coroutines.launch
import java.util.UUID

/** A daily frame (kindergarten, daycare, after-school): one fixed activity per weekday, keys "frame-<group>-<weekday>". */
data class Frame(val group: String, val days: List<Activity>) {
    val first get() = days.first()
}

fun framesOf(activities: List<Activity>): List<Frame> =
    activities.filter { it.key.startsWith("frame-") }
        .groupBy { it.key.substringAfter("frame-").substringBeforeLast("-") }
        .map { (g, list) -> Frame(g, list.sortedBy { it.weekday }) }
        .sortedBy { it.first.who }

private val SHORT_DAYS = listOf("א׳", "ב׳", "ג׳", "ד׳", "ה׳", "ו׳", "ש׳")

private fun daysSummary(f: Frame): String =
    f.days.groupBy { it.startMin to it.endMin }.entries.joinToString(" · ") { (t, l) ->
        l.joinToString(",") { SHORT_DAYS[it.weekday] } + " ${hm(t.first)}-${hm(t.second)}"
    }

private fun who(v: String) = when (v) { "" -> "לא נקבע"; ALONE -> "לבד"; NONE -> "בלי הסעה"; else -> v }

@Composable
fun FramesScreen(activities: List<Activity>, members: List<Member>, showAdd: Boolean, onAddDone: () -> Unit, modifier: Modifier) {
    val canEdit = Access.role.collectAsState().value.canEdit()
    val frames = remember(activities) { framesOf(activities) }
    var editing by remember { mutableStateOf<Frame?>(null) }
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { ScreenTitle("גן, מעון וצהרון", "מסגרת קבועה כל יום, עם מי מביא ומי אוסף") }
        if (frames.isEmpty()) item {
            EmptyState("🧸", "עוד אין מסגרות", "לוחצים \"גן / צהרון חדש\", בוחרים ימים ושעות פעם אחת, וכל יום יופיע במסך היום עם הבאה ואיסוף")
        }
        items(frames, key = { it.group }) { f ->
            Card(
                Modifier.fillMaxWidth().clickable(enabled = canEdit) { editing = f },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    PersonDot(f.first.who, 40)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${f.first.name} · ${f.first.who}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        if (f.first.place.isNotBlank()) Text(f.first.place, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(daysSummary(f), fontSize = 13.sp)
                        Text("מביא: ${who(f.first.defDrop)} · אוסף: ${who(f.first.defPickup)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        if (frames.isNotEmpty()) item {
            Text(
                "שינוי ליום אחד (למשל מי אוסף היום) עושים במסך \"היום\" בלחיצה על השורה של ההסעה.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (canEdit && (showAdd || editing != null)) {
        FrameDialog(editing, members, onDismiss = { editing = null; onAddDone() })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrameDialog(initial: Frame?, members: List<Member>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val kids = members.filter { it.role == "child" }.map { it.name }
    val parents = members.filter { it.role == "parent" }.map { it.name }
    val f = initial?.first
    var who by remember { mutableStateOf(f?.who ?: kids.singleOrNull().orEmpty()) }
    var name by remember { mutableStateOf(f?.name ?: "גן") }
    var place by remember { mutableStateOf(f?.place.orEmpty()) }
    var days by remember { mutableStateOf(initial?.days?.map { it.weekday }?.toSet() ?: setOf(0, 1, 2, 3, 4)) }
    val normal = initial?.days?.firstOrNull { it.weekday != 5 } ?: f
    var start by remember { mutableIntStateOf(normal?.startMin ?: (7 * 60 + 30)) }
    var end by remember { mutableIntStateOf(normal?.endMin ?: (16 * 60)) }
    val fri = initial?.days?.firstOrNull { it.weekday == 5 }
    var friStart by remember { mutableIntStateOf(fri?.startMin ?: (7 * 60 + 30)) }
    var friEnd by remember { mutableIntStateOf(fri?.endMin ?: (12 * 60 + 30)) }
    var drop by remember { mutableStateOf(f?.defDrop.orEmpty()) }
    var pickup by remember { mutableStateOf(f?.defPickup.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "🧸 מסגרת חדשה" else "עריכת ${f!!.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("למי", fontWeight = FontWeight.Bold)
                if (kids.isNotEmpty()) Chips(kids.map { it to it }, who) { who = it }
                OutlinedTextField(value = who, onValueChange = { who = it }, singleLine = true, label = { Text("שם הילד/ה") }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
                Text("סוג", fontWeight = FontWeight.Bold)
                Chips(listOf("גן" to "גן", "מעון" to "מעון", "צהרון" to "צהרון", "בית ספר" to "בית ספר"), name) { name = it }
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("שם (למשל גן שקד)") }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
                OutlinedTextField(value = place, onValueChange = { place = it }, singleLine = true, label = { Text("כתובת או מקום") }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
                Text("ימים", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (d in 0..5) FilterChip(
                        selected = d in days, onClick = { days = if (d in days) days - d else days + d },
                        label = { Text(SHORT_DAYS[d]) }
                    )
                }
                Text("שעות", fontWeight = FontWeight.Bold)
                TimeRow(start, end, { start = it }, { end = it })
                if (5 in days) {
                    Text("יום שישי", fontWeight = FontWeight.Bold)
                    TimeRow(friStart, friEnd, { friStart = it }, { friEnd = it })
                }
                PersonPicker("מי מביא בבוקר (קבוע)", drop, members.map { it.name }, parents) { drop = it }
                PersonPicker("מי אוסף (קבוע)", pickup, members.map { it.name }, parents) { pickup = it }
                if (initial != null) TextButton(onClick = { confirmDelete = true }) { Text("מחיקת המסגרת", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = who.isNotBlank() && name.isNotBlank() && days.isNotEmpty(), onClick = {
                val group = initial?.group ?: UUID.randomUUID().toString().take(8)
                val old = initial?.days.orEmpty()
                bgScope.launch {
                    for (d in days) {
                        val (s, e) = if (d == 5) friStart to friEnd else start to end
                        val existing = old.firstOrNull { it.weekday == d }
                        ScheduleActions.saveActivity(
                            ctx,
                            (existing ?: Activity(key = "frame-$group-$d", name = "", who = "", kind = FIXED, weekday = d)).copy(
                                name = name.trim(), who = who.trim(), place = place.trim(), startMin = s, endMin = e,
                                defDrop = drop, defPickup = pickup
                            )
                        )
                    }
                    old.filter { it.weekday !in days }.forEach { ScheduleActions.deleteActivity(ctx, it) }
                }
                onDismiss()
            }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
    if (confirmDelete && initial != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("למחוק את ${f!!.name} של ${f.who}?") },
            text = { Text("כל הימים של המסגרת יימחקו מהלוז.") },
            confirmButton = {
                Button(onClick = {
                    confirmDelete = false
                    bgScope.launch { initial.days.forEach { ScheduleActions.deleteActivity(ctx, it) } }
                    onDismiss()
                }) { Text("מחיקה") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("ביטול") } }
        )
    }
}
