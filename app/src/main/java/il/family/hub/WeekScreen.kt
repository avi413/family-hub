package il.family.hub

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.data.Birthday
import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import il.family.hub.data.Member
import il.family.hub.data.Session
import il.family.hub.sched.ALONE
import il.family.hub.sched.wantsRide
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.FIXED
import il.family.hub.sched.whoList
import il.family.hub.sched.EVERYONE
import il.family.hub.sched.FLEX
import il.family.hub.sched.NONE
import il.family.hub.sched.Occ
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.VACATION
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.needsPickup
import il.family.hub.sched.occurrences
import il.family.hub.sched.weekdayOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

fun pickTime(ctx: Context, min: Int, onPick: (Int) -> Unit) {
    TimePickerDialog(ctx, { _, h, m -> onPick(h * 60 + m) }, min / 60, min % 60, true).show()
}

fun pickDate(ctx: Context, day: Long, onPick: (Long) -> Unit) {
    val d = LocalDate.ofEpochDay(day)
    DatePickerDialog(ctx, { _, y, m, dd -> onPick(LocalDate.of(y, m + 1, dd).toEpochDay()) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (label, value) ->
            FilterChip(selected = selected == value, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
fun PersonPicker(title: String, value: String, known: List<String>, parents: List<String>, onChange: (String) -> Unit) {
    val adults = if (parents.isEmpty()) listOf("אבא", "אמא") else parents
    val base = listOf("לא נקבע" to "", "לבד / בלי איסוף" to ALONE, "ללא הסעה (תזכורת בלבד)" to NONE) + adults.map { it to it }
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
fun TimeRow(start: Int, end: Int, onStart: (Int) -> Unit, onEnd: (Int) -> Unit) {
    val ctx = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { pickTime(ctx, start, onStart) }) { Text("התחלה ${hm(start)}") }
        OutlinedButton(onClick = { pickTime(ctx, end, onEnd) }) { Text("סיום ${hm(end)}") }
    }
}

/** Dialog for one occurrence: change its time, who brings and who picks up, cancel it, or reset it. */
@Composable
private fun OccDialog(
    o: Occ, known: List<String>, parents: List<String>, onDismiss: () -> Unit,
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
                // Changing the name, the day or the usual hours is for the activity itself; the rest is this day only.
                OutlinedButton(onClick = onEditActivity, modifier = Modifier.fillMaxWidth()) {
                    Text(if (o.activity.kind == FIXED) "✏️ שם, יום קבוע, שעות ומקום (לכל השבועות)" else "✏️ שם, שעות ומקום")
                }
                Text(
                    "שינוי ל${dayLabel(o.date)} בלבד:", fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
                TimeRow(start, end, { start = it }, { end = it })
                PersonPicker("מי מביא", drop, known, parents) { drop = it }
                PersonPicker("מי אוסף", pickup, known, parents) { pickup = it }
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text("הערה") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = cancelled, onCheckedChange = { cancelled = it })
                    Text("המופע בוטל")
                }
                Row {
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityDialog(
    initial: Activity?, names: List<String>, known: List<String>, parents: List<String>, onDismiss: () -> Unit,
    onCreate: (name: String, who: String, kind: Int, weekday: Int, start: Int, end: Int, place: String, drop: String, pickup: String, date: Long, walk: Boolean) -> Unit,
    onUpdate: (Activity) -> Unit, onDelete: (Activity) -> Unit
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var who by remember { mutableStateOf(initial?.who ?: "") }
    // A new item starts as a one-time event (the common case); a weekly class is one tap away.
    var kind by remember { mutableIntStateOf(initial?.kind ?: FLEX) }
    var otherWho by remember { mutableStateOf(whoList(initial?.who ?: "").any { n -> n != EVERYONE && known.none { it.equals(n, true) } }) }
    var weekday by remember { mutableIntStateOf(initial?.weekday ?: 0) }
    var start by remember { mutableIntStateOf(initial?.startMin ?: 16 * 60) }
    var end by remember { mutableIntStateOf(initial?.endMin ?: 17 * 60) }
    var place by remember { mutableStateOf(initial?.place ?: "") }
    var drop by remember { mutableStateOf(initial?.defDrop ?: "") }
    var pickup by remember { mutableStateOf(initial?.defPickup ?: "") }
    var date by remember { mutableStateOf(LocalDate.now().toEpochDay()) }
    var walk by remember { mutableStateOf(initial?.walk ?: false) }
    val editing = initial != null
    // A parent's own day (work, a workout) needs no ride unless somebody is asked: start from "no ride needed".
    val adults = parents.ifEmpty { listOf("אבא", "אמא") }
    val parentOnly = whoList(who).let { l -> l.isNotEmpty() && who.trim() != EVERYONE && l.all { n -> adults.any { it.equals(n, true) } } }
    var autoNone by remember { mutableStateOf(false) }
    LaunchedEffect(parentOnly) {
        if (parentOnly && !wantsRide(drop) && !wantsRide(pickup)) { drop = NONE; pickup = NONE; walk = false; autoNone = true }
        else if (!parentOnly && autoNone) { drop = ""; pickup = ""; autoNone = false }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (editing) "עריכת פעילות" else "פעילות או אירוע חדש") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Step("1", "מה?")
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, placeholder = { Text("למשל: חוג כדורגל, יום הולדת, רופא") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                // A few suggestions only: while typing, the matching names; otherwise the most used ones.
                if (!editing) {
                    val q = name.trim()
                    val picks = (if (q.isEmpty()) names else names.filter { it.contains(q, true) && !it.equals(q, true) }).take(4)
                    if (picks.isNotEmpty()) Chips(picks.map { it to it }, name) { name = it }
                }

                Step("2", "מי?")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val everyone = who.trim() == EVERYONE
                    val chosen = whoList(who).filter { it != EVERYONE }
                    for (n in known) {
                        val on = chosen.any { it.equals(n, true) }
                        FilterChip(
                            selected = on,
                            onClick = { who = (if (on) chosen.filterNot { it.equals(n, true) } else chosen + n).joinToString(", ") },
                            label = { Text(n) }
                        )
                    }
                    FilterChip(selected = everyone, onClick = { who = if (everyone) "" else EVERYONE }, label = { Text("👨‍👩‍👧‍👦 כולם") })
                    if (!otherWho) AssistChip(onClick = { otherWho = true }, label = { Text("+ מישהו אחר") })
                }
                if (otherWho) OutlinedTextField(
                    value = who, onValueChange = { who = it }, label = { Text("שמות, מופרדים בפסיק") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )

                Step("3", "מתי?")
                if (!editing) {
                    Chips(listOf("פעם אחת" to FLEX.toString(), "כל שבוע" to FIXED.toString()), kind.toString()) { kind = it.toInt() }
                }
                if (kind == FIXED) {
                    Chips(DAY_NAMES.mapIndexed { i, d -> d to i.toString() }, weekday.toString()) { weekday = it.toInt() }
                } else if (!editing) {
                    OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text("📅 " + dayLabel(date)) }
                }
                TimeRow(start, end, { start = it }, { end = it })
                PersonPicker("מי מביא", drop, known, parents) { drop = it }
                PersonPicker("מי אוסף", pickup, known, parents) { pickup = it }
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text("הערה") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = cancelled, onCheckedChange = { cancelled = it })
                    Text("המופע בוטל")
                }
                Row {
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityDialog(
    initial: Activity?, names: List<String>, known: List<String>, parents: List<String>, onDismiss: () -> Unit,
    onCreate: (name: String, who: String, kind: Int, weekday: Int, start: Int, end: Int, place: String, drop: String, pickup: String, date: Long, walk: Boolean) -> Unit,
    onUpdate: (Activity) -> Unit, onDelete: (Activity) -> Unit
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var who by remember { mutableStateOf(initial?.who ?: "") }
    // A new item starts as a one-time event (the common case); a weekly class is one tap away.
    var kind by remember { mutableIntStateOf(initial?.kind ?: FLEX) }
    var otherWho by remember { mutableStateOf(whoList(initial?.who ?: "").any { n -> n != EVERYONE && known.none { it.equals(n, true) } }) }
    var weekday by remember { mutableIntStateOf(initial?.weekday ?: 0) }
    var start by remember { mutableIntStateOf(initial?.startMin ?: 16 * 60) }
    var end by remember { mutableIntStateOf(initial?.endMin ?: 17 * 60) }
    var place by remember { mutableStateOf(initial?.place ?: "") }
    var drop by remember { mutableStateOf(initial?.defDrop ?: "") }
    var pickup by remember { mutableStateOf(initial?.defPickup ?: "") }
    var date by remember { mutableStateOf(LocalDate.now().toEpochDay()) }
    var walk by remember { mutableStateOf(initial?.walk ?: false) }
    val editing = initial != null
    // A parent's own day (work, a workout) needs no ride unless somebody is asked: start from "no ride needed".
    val adults = parents.ifEmpty { listOf("אבא", "אמא") }
    val parentOnly = whoList(who).let { l -> l.isNotEmpty() && who.trim() != EVERYONE && l.all { n -> adults.any { it.equals(n, true) } } }
    var autoNone by remember { mutableStateOf(false) }
    LaunchedEffect(parentOnly) {
        if (parentOnly && !wantsRide(drop) && !wantsRide(pickup)) { drop = NONE; pickup = NONE; walk = false; autoNone = true }
        else if (!parentOnly && autoNone) { drop = ""; pickup = ""; autoNone = false }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (editing) "עריכת פעילות" else "פעילות או אירוע חדש") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("שם (חוג, אירוע, יום הולדת…)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (!editing && names.isNotEmpty()) Chips(names.map { it to it }, name) { name = it }
                OutlinedTextField(
                    value = who, onValueChange = { who = it }, label = { Text("מי משתתף (אפשר לבחור כמה)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val everyone = who.trim() == EVERYONE
                    FilterChip(selected = everyone, onClick = { who = if (everyone) "" else EVERYONE }, label = { Text("👨‍👩‍👧‍👦 כל המשפחה") })
                    val chosen = whoList(who).filter { it != EVERYONE }
                    for (n in known) {
                        val on = chosen.any { it.equals(n, true) }
                        FilterChip(
                            selected = on,
                            onClick = { who = (if (on) chosen.filterNot { it.equals(n, true) } else chosen + n).joinToString(", ") },
                            label = { Text(n) }
                        )
                    }
                }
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
                Step("4", "איך מגיעים?")
                TravelSection(
                    name, place, drop, pickup, known, parents,
                    if (kind == FIXED) "מי מביא (ברירת מחדל)" else "מי מביא", if (kind == FIXED) "מי אוסף (ברירת מחדל)" else "מי אוסף",
                    onPlace = { place = it }, onDrop = { drop = it; autoNone = false }, onPickup = { pickup = it; autoNone = false },
                    parentOnly = parentOnly, walk = walk, onWalk = { walk = it }, showTitle = false
                )
                if (editing) {
                    TextButton(onClick = { onDelete(initial!!) }) {
                        Text("מחיקת הפעילות וכל המופעים שלה", color = MaterialTheme.colorScheme.error)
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
                                endMin = end, place = place.trim(), defDrop = drop, defPickup = pickup, walk = walk
                            )
                        )
                    } else {
                        onCreate(name, who, kind, weekday, start, end, place, drop, pickup, date, walk)
                    }
                }
            ) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

/** A numbered step title in a form, so a long form reads as four short questions. */
@Composable
private fun Step(n: String, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Text(
            n, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape).padding(horizontal = 8.dp, vertical = 2.dp)
        )
        Text("  $title", fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OccCard(o: Occ, today: Long, editable: Boolean = true, onClick: () -> Unit) {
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
                Text("${hm(o.startMin)}-${hm(o.endMin)}$where", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (o.cancelled) Pill("בוטל", Palette.SoonBg, Palette.SoonFg)
                    else {
                        when (o.dropoff) {
                            "" -> {}
                            NONE -> {}
                            ALONE -> Pill("מגיע/ה לבד", Palette.OkBg, Palette.OkFg)
                            else -> Pill("מביא: ${o.dropoff}", Palette.OkBg, Palette.OkFg)
                        }
                        when (o.pickup) {
                            "" -> Pill(
                                "⚠ אין מי שאוסף",
                                if (o.date >= today) Palette.UrgentBg else Palette.SoonBg,
                                if (o.date >= today) Palette.UrgentFg else Palette.SoonFg
                            )
                            NONE -> Pill("תזכורת בלבד", Palette.OkBg, Palette.OkFg)
                            ALONE -> Pill("חוזר/ת לבד", Palette.OkBg, Palette.OkFg)
                            else -> Pill("אוסף: ${o.pickup}", Palette.OkBg, Palette.OkFg)
                        }
                    }
                    if (o.note.isNotBlank()) Pill(o.note, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(hm(o.startMin), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
                if (editable) Text("✏️ עריכה", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LessonDialog(
    initial: Activity?, kids: List<String>, defaultChild: String, onDismiss: () -> Unit,
    onCreate: (who: String, subject: String, days: Set<Int>, start: Int, end: Int, room: String, note: String) -> Unit,
    onUpdate: (Activity) -> Unit, onDelete: (Activity) -> Unit
) {
    var who by remember { mutableStateOf(initial?.who ?: defaultChild) }
    var subject by remember { mutableStateOf(initial?.name ?: "") }
    var days by remember { mutableStateOf(setOf(initial?.weekday ?: 0)) }
    var start by remember { mutableIntStateOf(initial?.startMin ?: 8 * 60) }
    var end by remember { mutableIntStateOf(initial?.endMin ?: 8 * 60 + 45) }
    var room by remember { mutableStateOf(initial?.place ?: "") }
    var note by remember { mutableStateOf(initial?.note ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "שיעור חדש" else "עריכת שיעור") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = who, onValueChange = { who = it }, label = { Text("ילד/ה") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (kids.isNotEmpty()) Chips(kids.map { it to it }, who) { who = it }
                OutlinedTextField(
                    value = subject, onValueChange = { subject = it }, label = { Text("מקצוע") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Text(
                    if (initial == null) "ימים (אפשר כמה ימים לאותו שיעור)" else "יום",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DAY_NAMES.take(6).forEachIndexed { i, d ->
                        FilterChip(
                            selected = i in days,
                            onClick = { days = if (initial != null) setOf(i) else if (i in days) days - i else days + i },
                            label = { Text(d) }
                        )
                    }
                }
                TimeRow(start, end, { start = it }, { end = it })
                OutlinedTextField(
                    value = room, onValueChange = { room = it }, label = { Text("חדר / מורה (לא חובה)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text("ציוד להביא (לא חובה)") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (initial != null) {
                    TextButton(onClick = { onDelete(initial) }) { Text("מחיקת השיעור", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = who.isNotBlank() && subject.isNotBlank() && days.isNotEmpty() && end > start,
                onClick = {
                    if (initial != null) {
                        onUpdate(
                            initial.copy(
                                who = who.trim(), name = subject.trim(), weekday = days.first(), startMin = start,
                                endMin = end, place = room.trim(), note = note.trim()
                            )
                        )
                    } else onCreate(who, subject, days, start, end, room, note)
                }
            ) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LessonCard(l: Activity, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(hm(l.startMin), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(l.name, fontWeight = FontWeight.Bold)
                val room = if (l.place.isNotBlank()) " · ${l.place}" else ""
                Text("${hm(l.startMin)}-${hm(l.endMin)}$room", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (l.note.isNotBlank()) Pill("🎒 ${l.note}", Palette.SoonBg, Palette.SoonFg)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WeekScreen(
    activities: List<Activity>, sessions: List<Session>, members: List<Member>,
    chores: List<Chore>, choreItems: List<ChoreItem>, birthdays: List<Birthday>,
    mode: Int, onMode: (Int) -> Unit, onScan: () -> Unit, showAdd: Boolean, onAddDone: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val canEdit = Access.role.collectAsState().value.canEdit()
    var offset by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Occ?>(null) }
    var editActivity by remember { mutableStateOf<Activity?>(null) }
    var editLesson by remember { mutableStateOf<Activity?>(null) }
    var child by remember { mutableStateOf("") }
    var wakeFor by remember { mutableStateOf<String?>(null) }
    var delNote by remember { mutableStateOf<Activity?>(null) }
    val dayItems = remember(activities) { activities.filter { it.kind == il.family.hub.sched.DAY } }

    val today = LocalDate.now().toEpochDay()
    // From today on (past days of a calendar week are not what anyone looks for); the arrows move a week at a time.
    val weekStart = today + offset * 7L
    val occs = remember(activities, sessions, weekStart) {
        occurrences(activities.filter { !it.key.startsWith("frame-") }, sessions, weekStart, weekStart + 6)
    }
    val parents = remember(members) { members.filter { it.role == "parent" }.map { it.name } }
    val kids = remember(members) { members.filter { it.role == "child" }.map { it.name } }
    val lessons = remember(activities) { activities.filter { it.kind == SCHOOL } }
    val kidNames = remember(kids, lessons) { (kids + lessons.map { it.who }).filter { it.isNotBlank() }.distinct() }
    val selChild = if (child in kidNames) child else (kidNames.firstOrNull() ?: "")
    val people = remember(activities, sessions, parents) {
        (activities.flatMap { listOf(it.who, it.defDrop, it.defPickup) } + sessions.flatMap { listOf(it.dropoff, it.pickup) })
            .map { it.trim() }
            .filter { it.isNotBlank() && it != ALONE && it != NONE && it != "אבא" && it != "אמא" && it !in parents }.distinct()
    }
    val whoNames = remember(activities, kids) {
        (kids + activities.filter { it.kind != SCHOOL }.map { it.who }).filter { it.isNotBlank() }.distinct()
    }
    // Names for quick picks: activities typed in the app (not imported from Google), most used first.
    val flexNames = remember(activities) {
        activities.filter { (it.kind == FLEX || it.kind == FIXED) && !it.key.startsWith("g_") && !it.key.startsWith("frame-") }
            .groupingBy { it.name.trim() }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.filter { it.isNotBlank() }
    }
    // The people to choose from: the family members once each (no "כל המשפחה" twice, no joined names).
    val familyNames = remember(members, whoNames, parents, people) {
        val base = members.sortedBy { if (it.role == "child") 0 else 1 }.map { it.name.trim() }
        (base.ifEmpty { whoNames + parents + people }).map { it.trim() }
            .filter { it.isNotBlank() && it != EVERYONE && !it.contains(',') }
            .distinctBy { it.lowercase() }
    }
    val missing = occs.count { it.date >= today && it.needsPickup() }
    fun short(d: Long) = LocalDate.ofEpochDay(d).let { "${it.dayOfMonth}/${it.monthValue}" }

    val allNames = remember(members, chores, choreItems) {
        (members.map { it.name } + chores.map { it.assignee } + choreItems.map { it.assignee }).filter { it.isNotBlank() }.distinct()
    }
    LaunchedEffect(canEdit, mode) { if (!canEdit && (mode == 4 || mode == 5)) onMode(0) }
    Column(Modifier.fillMaxSize()) {
    FlowRow(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(selected = mode == 0, onClick = { onMode(0) }, label = { Text("פעילויות ואירועים") })
        FilterChip(selected = mode == 1, onClick = { onMode(1) }, label = { Text("מערכת שעות") })
        if (canEdit) FilterChip(selected = mode == 4, onClick = { onMode(4) }, label = { Text("גן וצהרון") })
        if (canEdit) FilterChip(selected = mode == 5, onClick = { onMode(5) }, label = { Text("חופשות") })
        FilterChip(selected = mode == 2, onClick = { onMode(2) }, label = { Text("מטלות") })
        FilterChip(selected = mode == 3, onClick = { onMode(3) }, label = { Text("ימי הולדת") })
        if (canEdit) AssistChip(onClick = onScan, label = { Text("📷 סריקה מתמונה") })
    }
    when (mode) {
    2 -> ChoresScreen(chores, choreItems, allNames, showAdd, onAddDone, Modifier.weight(1f))
    3 -> BirthdaysScreen(birthdays, showAdd, onAddDone, Modifier.weight(1f))
    4 -> FramesScreen(activities, members, showAdd, onAddDone, Modifier.weight(1f))
    5 -> VacationsScreen(activities, members, showAdd, onAddDone, Modifier.weight(1f))
    else -> LazyColumn(
        modifier = Modifier.fillMaxWidth().weight(1f),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (mode == 0) {
            item {
                ScreenTitle(
                    if (offset == 0) "7 הימים הקרובים" else if (offset > 0) "בעוד ${offset * 7} ימים" else "לפני ${-offset * 7} ימים",
                    "${short(weekStart)}-${short(weekStart + 6)}" + if (missing > 0) " · ⚠ $missing ללא איסוף" else ""
                )
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { offset-- }) { Text("7 ימים אחורה") }
                    if (offset != 0) TextButton(onClick = { offset = 0 }) { Text("היום") }
                    TextButton(onClick = { offset++ }) { Text("7 ימים קדימה") }
                }
            }
            if (activities.none { it.kind != SCHOOL && it.kind != VACATION && !it.key.startsWith("frame-") }) {
                item { EmptyState("📅", "עוד אין פעילויות", "לחצו על \"פעילות חדשה\" כדי להוסיף חוג קבוע, אירוע או פעילות חד-פעמית") }
            }
            for (i in 0..6) {
                val day = weekStart + i
                val list = occs.filter { it.date == day }
                val notes = dayItems.filter { day >= it.startMin && day <= it.endMin }
                item(key = "h$day") {
                    Text(
                        dayLabel(day) + if (day == today) " · היום" else "",
                        fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        color = if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    for (n in notes) {
                        val label = il.family.hub.sched.DayNote(n.who, n.name, n.key).label()
                        Card(
                            Modifier.fillMaxWidth().padding(top = 4.dp).then(if (canEdit) Modifier.clickable { delNote = n } else Modifier),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                        ) { Text("📅 $label", Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontWeight = FontWeight.Bold) }
                    }
                    if (list.isEmpty() && notes.isEmpty()) Text("—", color = MaterialTheme.colorScheme.outline)
                }
                items(list, key = { "o${it.key}" }) { o -> OccCard(o, today, canEdit) { editing = o } }
            }
        } else {
            item { ScreenTitle("מערכת שעות", "בית ספר, לפי ילד") }
            if (kidNames.isEmpty()) {
                item { EmptyState("🎒", "עוד אין מערכת", "הוסיפו ילדים בהגדרות, או לחצו על \"שיעור חדש\"") }
            } else {
                item { Chips(kidNames.map { it to it }, selChild) { child = it } }
                item { AssistChip(onClick = { wakeFor = selChild }, label = { Text("⏰ שעון מעורר לפי המערכת") }) }
            }
            for (d in 0..5) {
                val list = lessons.filter { it.who == selChild && it.weekday == d }.sortedBy { it.startMin }
                item(key = "lh$d") {
                    Text(
                        "יום ${DAY_NAMES[d]}", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        color = if (weekdayOf(today) == d) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    if (list.isEmpty()) Text("—", color = MaterialTheme.colorScheme.outline)
                }
                items(list, key = { "l${it.key}" }) { l -> LessonCard(l) { editLesson = l } }
            }
        }
    }
    }
    }

    delNote?.let { n ->
        AlertDialog(
            onDismissRequest = { delNote = null },
            title = { Text("📅 " + n.name) },
            text = { Text("אירוע של יום שלם (בלי שעה)" + if (n.key.startsWith("g_")) ", מ-Google Tasks. מחיקה כאן תסמן אותו כבוצע שם." else ".") },
            confirmButton = { TextButton(onClick = { scope.launch(Dispatchers.IO) { ScheduleActions.deleteActivity(ctx, n) }; delNote = null }) { Text("מחיקה") } },
            dismissButton = { TextButton(onClick = { delNote = null }) { Text("סגירה") } }
        )
    }
    wakeFor?.let { p ->
        WakeDialog(kidNames, p, activities) { wakeFor = null }
    }
    editing?.takeIf { canEdit }?.let { o ->
        OccDialog(
            o, people, parents, onDismiss = { editing = null },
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
    if (canEdit && mode == 0 && (showAdd || editActivity != null)) {
        ActivityDialog(
            initial = editActivity, names = flexNames, known = familyNames, parents = parents,
            onDismiss = { editActivity = null; onAddDone() },
            onCreate = { name, who, kind, weekday, start, end, place, drop, pickup, date, walk ->
                scope.launch(Dispatchers.IO) {
                    ScheduleActions.addNew(ctx, name, who, kind, weekday, start, end, place, drop, pickup, date, walk)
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
    if (canEdit && mode == 1 && (showAdd || editLesson != null)) {
        LessonDialog(
            initial = editLesson, kids = kidNames, defaultChild = selChild,
            onDismiss = { editLesson = null; onAddDone() },
            onCreate = { who, subject, days, start, end, room, note ->
                scope.launch(Dispatchers.IO) { ScheduleActions.addLessons(ctx, who, subject, days, start, end, room, note) }
                child = who.trim()
                onAddDone()
            },
            onUpdate = { a ->
                scope.launch(Dispatchers.IO) { ScheduleActions.saveActivity(ctx, a) }
                editLesson = null
            },
            onDelete = { a ->
                scope.launch(Dispatchers.IO) { ScheduleActions.deleteActivity(ctx, a) }
                editLesson = null
            }
        )
    }
}
