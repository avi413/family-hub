package il.family.hub

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.data.Session
import il.family.hub.sched.ALONE
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.FIXED
import il.family.hub.sched.FLEX
import il.family.hub.sched.Occ
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.needsPickup
import il.family.hub.sched.occurrences
import il.family.hub.sched.weekdayOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

private fun pickTime(ctx: Context, min: Int, onPick: (Int) -> Unit) {
    TimePickerDialog(ctx, { _, h, m -> onPick(h * 60 + m) }, min / 60, min % 60, true).show()
}

private fun pickDate(ctx: Context, day: Long, onPick: (Long) -> Unit) {
    val d = LocalDate.ofEpochDay(day)
    DatePickerDialog(ctx, { _, y, m, dd -> onPick(LocalDate.of(y, m + 1, dd).toEpochDay()) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (label, value) ->
            FilterChip(selected = selected == value, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
private fun PersonPicker(title: String, value: String, known: List<String>, onChange: (String) -> Unit) {
    val base = listOf("לא נקבע" to "", "לבד / בלי איסוף" to ALONE, "אבא" to "אבא", "אמא" to "אמא")
    val options = base + known.filter { k -> base.none { it.second == k } }.map { it to it }
    var other by remember { mutableStateOf(if (options.none { it.second == value }) value else "") }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Chips(options, value) { other = ""; onChange(it) }
        OutlinedTextField(
            value = other, onValueChange = { other = it; onChange(it.trim()) },
            label = { Text("אחר (שם)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium
        )
    }
}

@Composable
private fun TimeRow(start: Int, end: Int, onStart: (Int) -> Unit, onEnd: (Int) -> Unit) {
    val ctx = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { pickTime(ctx, start, onStart) }) { Text("התחלה ${hm(start)}") }
        OutlinedButton(onClick = { pickTime(ctx, end, onEnd) }) { Text("סיום ${hm(end)}") }
    }
}

/** Dialog for one occurrence: change its time, who brings and who picks up, cancel it, or reset it. */
@Composable
private fun OccDialog(
    o: Occ, known: List<String>, onDismiss: () -> Unit,
    onSave: (Session) -> Unit, onRemove: (Session?) -> Unit, onEditActivity: () -> Unit
) {
    var start by remember { mutableIntStateOf(o.startMin) }
    var end by remember { mutableIntStateOf(o.endMin) }
    var drop by remember { mutableStateOf(o.dropoff) }
    var pickup by remember { mutableStateOf(o.pickup) }
    var note by remember { mutableStateOf(o.note) }
    var cancelled by remember { mutableStateOf(o.cancelled) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("${o.activity.name} · ${o.activity.who}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(dayLabel(o.date), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TimeRow(start, end, { start = it }, { end = it })
                PersonPicker("מי מביא", drop, known) { drop = it }
                PersonPicker("מי אוסף", pickup, known) { pickup = it }
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text("הערה") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = cancelled, onCheckedChange = { cancelled = it })
                    Text("המופע בוטל")
                }
                Row {
                    TextButton(onClick = onEditActivity) { Text("עריכת החוג") }
                    if (o.activity.kind == FLEX || o.session != null) {
                        TextButton(onClick = { onRemove(o.session) }) {
                            Text(if (o.activity.kind == FLEX) "מחק מופע" else "החזר לברירת מחדל")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    Session(
                        key = o.key, activityKey = o.activity.key, date = o.date, startMin = start, endMin = end,
                        dropoff = drop, pickup = pickup, note = note.trim(), cancelled = cancelled
                    )
                )
            }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

/**
 * Create a new activity (or a new session of a flexible one), or edit an existing activity when [initial] is given.
 */
@Composable
private fun ActivityDialog(
    initial: Activity?, names: List<String>, known: List<String>, onDismiss: () -> Unit,
    onCreate: (name: String, who: String, kind: Int, weekday: Int, start: Int, end: Int, place: String, drop: String, pickup: String, date: Long) -> Unit,
    onUpdate: (Activity) -> Unit, onDelete: (Activity) -> Unit
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var who by remember { mutableStateOf(initial?.who ?: "") }
    var kind by remember { mutableIntStateOf(initial?.kind ?: FIXED) }
    var weekday by remember { mutableIntStateOf(initial?.weekday ?: 0) }
    var start by remember { mutableIntStateOf(initial?.startMin ?: 16 * 60) }
    var end by remember { mutableIntStateOf(initial?.endMin ?: 17 * 60) }
    var place by remember { mutableStateOf(initial?.place ?: "") }
    var drop by remember { mutableStateOf(initial?.defDrop ?: "") }
    var pickup by remember { mutableStateOf(initial?.defPickup ?: "") }
    var date by remember { mutableStateOf(LocalDate.now().toEpochDay()) }
    val editing = initial != null
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (editing) "עריכת חוג" else "חוג חדש") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("שם החוג / הפעילות") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (!editing && names.isNotEmpty()) Chips(names.map { it to it }, name) { name = it }
                OutlinedTextField(
                    value = who, onValueChange = { who = it }, label = { Text("מי משתתף (ילד או הורה)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Chips(known.map { it to it }, who) { who = it }
                if (!editing) {
                    Chips(listOf("קבוע כל שבוע" to "0", "משתנה / חד פעמי" to "1"), kind.toString()) { kind = it.toInt() }
                }
                if (kind == FIXED) {
                    Text("יום בשבוע", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Chips(DAY_NAMES.mapIndexed { i, d -> d to i.toString() }, weekday.toString()) { weekday = it.toInt() }
                } else if (!editing) {
                    OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text(dayLabel(date)) }
                }
                TimeRow(start, end, { start = it }, { end = it })
                OutlinedTextField(
                    value = place, onValueChange = { place = it }, label = { Text("מקום (לא חובה)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                PersonPicker(if (kind == FIXED) "מי מביא (ברירת מחדל)" else "מי מביא", drop, known) { drop = it }
                PersonPicker(if (kind == FIXED) "מי אוסף (ברירת מחדל)" else "מי אוסף", pickup, known) { pickup = it }
                if (editing) {
                    TextButton(onClick = { onDelete(initial!!) }) {
                        Text("מחיקת החוג וכל המופעים", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && who.isNotBlank() && end > start,
                onClick = {
                    if (initial != null) {
                        onUpdate(
                            initial.copy(
                                name = name.trim(), who = who.trim(), weekday = weekday, startMin = start,
                                endMin = end, place = place.trim(), defDrop = drop, defPickup = pickup
                            )
                        )
                    } else {
                        onCreate(name, who, kind, weekday, start, end, place, drop, pickup, date)
                    }
                }
            ) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OccCard(o: Occ, today: Long, onClick: () -> Unit) {
    val a = o.activity
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            StoreAvatar(a.who, size = 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "${a.name} · ${a.who}", fontWeight = FontWeight.Bold,
                    textDecoration = if (o.cancelled) TextDecoration.LineThrough else null
                )
                val where = if (a.place.isNotBlank()) " · ${a.place}" else ""
                Text("${hm(o.startMin)}–${hm(o.endMin)}$where", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (o.cancelled) Pill("בוטל", Palette.SoonBg, Palette.SoonFg)
                    else {
                        when (o.dropoff) {
                            "" -> {}
                            ALONE -> Pill("מגיע/ה לבד", Palette.OkBg, Palette.OkFg)
                            else -> Pill("מביא: ${o.dropoff}", Palette.OkBg, Palette.OkFg)
                        }
                        when (o.pickup) {
                            "" -> Pill(
                                "⚠ אין מי שאוסף",
                                if (o.date >= today) Palette.UrgentBg else Palette.SoonBg,
                                if (o.date >= today) Palette.UrgentFg else Palette.SoonFg
                            )
                            ALONE -> Pill("חוזר/ת לבד", Palette.OkBg, Palette.OkFg)
                            else -> Pill("אוסף: ${o.pickup}", Palette.OkBg, Palette.OkFg)
                        }
                    }
                    if (o.note.isNotBlank()) Pill(o.note, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(hm(o.startMin), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun WeekScreen(activities: List<Activity>, sessions: List<Session>, showAdd: Boolean, onAddDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var offset by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Occ?>(null) }
    var editActivity by remember { mutableStateOf<Activity?>(null) }

    val today = LocalDate.now().toEpochDay()
    val weekStart = today - weekdayOf(today) + offset * 7L
    val occs = remember(activities, sessions, weekStart) { occurrences(activities, sessions, weekStart, weekStart + 6) }
    val people = remember(activities, sessions) {
        (activities.flatMap { listOf(it.who, it.defDrop, it.defPickup) } + sessions.flatMap { listOf(it.dropoff, it.pickup) })
            .map { it.trim() }.filter { it.isNotBlank() && it != ALONE && it != "אבא" && it != "אמא" }.distinct()
    }
    val whoNames = remember(activities) { activities.map { it.who }.filter { it.isNotBlank() }.distinct() }
    val flexNames = remember(activities) { activities.filter { it.kind == FLEX }.map { it.name }.distinct() }
    val missing = occs.count { it.date >= today && it.needsPickup() }
    fun short(d: Long) = LocalDate.ofEpochDay(d).let { "${it.dayOfMonth}/${it.monthValue}" }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            ScreenTitle(
                if (offset == 0) "השבוע" else "שבוע ${short(weekStart)}",
                "${short(weekStart)} – ${short(weekStart + 6)}" + if (missing > 0) " · ⚠ $missing ללא איסוף" else ""
            )
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { offset-- }) { Text("שבוע קודם") }
                if (offset != 0) TextButton(onClick = { offset = 0 }) { Text("היום") }
                TextButton(onClick = { offset++ }) { Text("שבוע הבא") }
            }
        }
        if (activities.isEmpty()) {
            item { EmptyState("📅", "עוד אין חוגים", "לחצו על \"חוג חדש\" כדי להוסיף חוג קבוע או מופע משתנה") }
        }
        for (i in 0..6) {
            val day = weekStart + i
            val list = occs.filter { it.date == day }
            item(key = "h$day") {
                Text(
                    dayLabel(day) + if (day == today) " · היום" else "",
                    fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    color = if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (list.isEmpty()) Text("—", color = MaterialTheme.colorScheme.outline)
            }
            items(list, key = { "o${it.key}" }) { o -> OccCard(o, today) { editing = o } }
        }
    }

    editing?.let { o ->
        OccDialog(
            o, people, onDismiss = { editing = null },
            onSave = { s ->
                scope.launch(Dispatchers.IO) { ScheduleActions.saveSession(ctx, s) }
                editing = null
            },
            onRemove = { s ->
                if (s != null) scope.launch(Dispatchers.IO) { ScheduleActions.deleteSession(ctx, s) }
                editing = null
            },
            onEditActivity = { editActivity = o.activity; editing = null }
        )
    }
    if (showAdd || editActivity != null) {
        ActivityDialog(
            initial = editActivity, names = flexNames, known = (whoNames + people).distinct(),
            onDismiss = { editActivity = null; onAddDone() },
            onCreate = { name, who, kind, weekday, start, end, place, drop, pickup, date ->
                scope.launch(Dispatchers.IO) {
                    ScheduleActions.addNew(ctx, name, who, kind, weekday, start, end, place, drop, pickup, date)
                }
                onAddDone()
            },
            onUpdate = { a ->
                scope.launch(Dispatchers.IO) { ScheduleActions.saveActivity(ctx, a) }
                editActivity = null
            },
            onDelete = { a ->
                scope.launch(Dispatchers.IO) { ScheduleActions.deleteActivity(ctx, a) }
                editActivity = null
            }
        )
    }
}
