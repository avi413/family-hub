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
import il.family.hub.sched.VACATION
import il.family.hub.sched.dayLabel
import il.family.hub.sched.isVacation
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

private fun range(v: Activity): String {
    val a = v.startMin.toLong(); val b = v.endMin.toLong()
    return if (a == b) dayLabel(a) else "${dayLabel(a)} – ${dayLabel(b)}"
}

private fun scope(v: Activity): String = buildList {
    add("אין בית ספר")
    if (v.note.contains("frames")) add("הגן והצהרון סגורים")
    if (v.note.contains("activities")) add("אין חוגים")
}.joinToString(" · ") + if (v.who.isBlank()) " · לכל הילדים" else " · ל" + v.who.replace(",", ", ")

@Composable
fun VacationsScreen(activities: List<Activity>, members: List<Member>, showAdd: Boolean, onAddDone: () -> Unit, modifier: Modifier) {
    val canEdit = Access.role.collectAsState().value.canEdit()
    val today = LocalDate.now().toEpochDay()
    val list = remember(activities) { activities.filter { it.isVacation() }.sortedBy { it.startMin } }
    val upcoming = list.filter { it.endMin >= today }
    val past = list.filter { it.endMin < today }
    var editing by remember { mutableStateOf<Activity?>(null) }
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { ScreenTitle("חופשות", "בימים האלה אין בית ספר, ואפשר לבטל גם גן וחוגים") }
        if (list.isEmpty()) item {
            EmptyState("🏖", "עוד אין חופשות", "מוסיפים חופשה (חנוכה, פסח, קיץ…) והלוז, ההסעות והתזכורות יתעלמו מבית הספר באותם ימים")
        }
        items(upcoming + past, key = { it.key }) { v ->
            val now = today >= v.startMin && today <= v.endMin
            Card(
                Modifier.fillMaxWidth().clickable(enabled = canEdit) { editing = v },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = if (now) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(14.dp).then(if (v.endMin < today) Modifier else Modifier)) {
                    Text("🏖 ${v.name}" + if (now) " · עכשיו" else if (v.endMin < today) " · עבר" else "", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(range(v), fontSize = 14.sp)
                    Text(scope(v), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (canEdit && (showAdd || editing != null)) {
        VacationDialog(editing, members) { editing = null; onAddDone() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VacationDialog(initial: Activity?, members: List<Member>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val kids = members.filter { it.role == "child" }.map { it.name }
    val today = LocalDate.now().toEpochDay()
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var from by remember { mutableStateOf(initial?.startMin?.toLong() ?: today) }
    var to by remember { mutableStateOf(initial?.endMin?.toLong() ?: today) }
    var who by remember { mutableStateOf(initial?.who?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() }?.toSet() ?: emptySet()) }
    var frames by remember { mutableStateOf(initial?.note?.contains("frames") ?: true) }
    var acts by remember { mutableStateOf(initial?.note?.contains("activities") ?: false) }
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "🏖 חופשה חדשה" else "עריכת חופשה") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in listOf("חנוכה", "פסח", "סוכות", "פורים", "חופש גדול", "יום חופש")) {
                        FilterChip(selected = name == n, onClick = { name = n }, label = { Text(n) })
                    }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true, label = { Text("שם") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickDate(ctx, from) { from = it; if (to < it) to = it } }) { Text("מ: ${dayLabel(from)}") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickDate(ctx, to) { to = maxOf(it, from) } }) { Text("עד: ${dayLabel(to)}") }
                }
                Text("למי", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = who.isEmpty(), onClick = { who = emptySet() }, label = { Text("כל הילדים") })
                    for (k in kids) FilterChip(selected = k in who, onClick = { who = if (k in who) who - k else who + k }, label = { Text(k) })
                }
                Text("🏫 אין בית ספר (תמיד)", fontSize = 14.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = frames, onCheckedChange = { frames = it })
                    Text("גם הגן / הצהרון סגורים")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = acts, onCheckedChange = { acts = it })
                    Text("גם החוגים הקבועים לא מתקיימים")
                }
                Text(
                    "שעון מעורר שהוגדר בשעון של הטלפון לא יודע על חופשות. בחופשה כדאי לכבות אותו בשעון.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (initial != null) TextButton(onClick = { confirmDelete = true }) { Text("מחיקת החופשה", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                val v = (initial ?: Activity(key = "vac-" + UUID.randomUUID().toString().take(8), name = "", who = "", kind = VACATION)).copy(
                    name = name.trim(), who = who.joinToString(","), kind = VACATION,
                    startMin = from.toInt(), endMin = to.toInt(),
                    note = listOfNotNull("frames".takeIf { frames }, "activities".takeIf { acts }).joinToString(",")
                )
                bgScope.launch { ScheduleActions.saveActivity(ctx, v) }
                onDismiss()
            }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
    if (confirmDelete && initial != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("למחוק את ${initial.name}?") },
            confirmButton = {
                Button(onClick = {
                    confirmDelete = false
                    bgScope.launch { ScheduleActions.deleteActivity(ctx, initial) }
                    onDismiss()
                }) { Text("מחיקה") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("ביטול") } }
        )
    }
}
