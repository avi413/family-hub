package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.ui.draw.clip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import il.family.hub.data.Member
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Birthday
import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import il.family.hub.sched.ChoreOcc
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.DayProgress
import il.family.hub.sched.Habit
import il.family.hub.sched.TaskCat
import il.family.hub.sched.TaskGroup
import il.family.hub.sched.dayProgress
import il.family.hub.sched.habitCount
import il.family.hub.sched.habitKey
import il.family.hub.sched.taskCat
import il.family.hub.sched.taskGroup
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.turning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssigneePicker(title: String, value: String, names: List<String>, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Chips(listOf("לא שויך" to "") + names.map { it to it }, value, onChange)
    }
}

@Composable
private fun ChoreRow(o: ChoreOcc, onToggle: () -> Unit, onClick: () -> Unit) {
    FlatCard(onClick) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CatTile(taskCat("", o.chore.name).let { if (it == TaskCat.OTHER) TaskCat.HOME else it })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    o.chore.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                    textDecoration = if (o.done) TextDecoration.LineThrough else null,
                    color = if (o.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                )
                val by = o.item?.doneBy?.takeIf { it.isNotBlank() }
                Text(
                    if (o.done) "בוצע" + (by?.let { " · $it" } ?: "") else hm(o.chore.timeMin) + " · " + o.assignee.ifBlank { "לא שויך" },
                    fontSize = 13.sp, color = if (!o.done && o.assignee.isBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            RoundCheck(o.done, o.chore.name, onToggle)
        }
    }
}

@Composable
private fun ChoreOccDialog(
    o: ChoreOcc, names: List<String>, onDismiss: () -> Unit,
    onSave: (assignee: String, done: Boolean) -> Unit, onRemove: () -> Unit, onEditChore: () -> Unit
) {
    var assignee by remember { mutableStateOf(o.assignee) }
    var done by remember { mutableStateOf(o.done) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(o.chore.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(dayLabel(o.date), color = MaterialTheme.colorScheme.onSurfaceVariant)
                AssigneePicker("מי עושה", assignee, names) { assignee = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = done, onCheckedChange = { done = it })
                    Text("בוצע")
                }
                Row {
                    TextButton(onClick = onEditChore) { Text("עריכת המשימה") }
                    if (o.chore.days == 0 || o.item != null) {
                        TextButton(onClick = onRemove) { Text(if (o.chore.days == 0) "מחק" else "החזר לברירת מחדל") }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(assignee, done) }) { Text("שמירה") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoreDialog(
    initial: Chore?, names: List<String>, onDismiss: () -> Unit,
    onCreate: (name: String, days: Int, timeMin: Int, assignee: String, date: Long) -> Unit,
    onUpdate: (Chore) -> Unit, onDelete: (Chore) -> Unit
) {
    val ctx = LocalContext.current
    val editing = initial != null
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var fixed by remember { mutableStateOf(initial?.let { it.days != 0 } ?: true) }
    var days by remember { mutableIntStateOf(initial?.days ?: 0) }
    var time by remember { mutableIntStateOf(initial?.timeMin ?: 18 * 60) }
    var assignee by remember { mutableStateOf(initial?.assignee ?: "") }
    var date by remember { mutableStateOf(LocalDate.now().toEpochDay()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (editing) "עריכת משימה קבועה" else "משימה קבועה חדשה") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("מה צריך לעשות (הכלב, כביסה, כלים...)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (!editing) {
                    Chips(listOf("קבועה בימים" to "1", "משתנה (משייכים כל פעם)" to "0"), if (fixed) "1" else "0") { fixed = it == "1" }
                }
                if (fixed) {
                    Text("ימים", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DAY_NAMES.forEachIndexed { i, d ->
                            FilterChip(
                                selected = (days and (1 shl i)) != 0,
                                onClick = { days = days xor (1 shl i) },
                                label = { Text(d) }
                            )
                        }
                    }
                } else if (!editing) {
                    OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text(dayLabel(date)) }
                }
                OutlinedButton(onClick = { pickTime(ctx, time) { time = it } }) { Text("שעת תזכורת ${hm(time)}") }
                if (fixed) {
                    // Several people = a rota: each time it comes up, the next one's turn.
                    val picked = assignee.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    Text("מי עושה (בוחרים כמה = תורנות, כל פעם הבא בתור)", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        names.forEach { n ->
                            FilterChip(
                                selected = n in picked,
                                onClick = { assignee = (if (n in picked) picked - n else picked + n).joinToString(",") },
                                label = { Text(if (n in picked && picked.size > 1) "${picked.indexOf(n) + 1}. $n" else n) }
                            )
                        }
                    }
                    if (picked.size > 1) Text("🔁 תורנות: " + picked.joinToString(" ← "), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                } else AssigneePicker("מי עושה", assignee, names) { assignee = it }
                if (editing) {
                    TextButton(onClick = { onDelete(initial!!) }) {
                        Text("מחיקת המשימה", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && (!fixed || days != 0),
                onClick = {
                    if (initial != null) {
                        onUpdate(initial.copy(name = name.trim(), days = if (initial.days == 0) 0 else days, timeMin = time, assignee = assignee))
                    } else onCreate(name, if (fixed) days else 0, time, assignee, date)
                }
            ) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

/** What the tasks screen shows: one-time tasks, repeating ones, or habits. */
private const val VIEW_TODO = 0
private const val VIEW_REPEAT = 1
private const val VIEW_HABITS = 2

@Composable
fun ChoresScreen(
    chores: List<Chore>, items: List<ChoreItem>, names: List<String>, members: List<Member>,
    showAdd: Boolean, onAddDone: () -> Unit, modifier: Modifier
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // One place for everything to do: one-time tasks (sent in the chat), repeating ones and habits.
    val msgs by FamilyChat.messages.collectAsState()
    val me = Sync.deviceName(ctx)
    val role by Access.role.collectAsState()
    val myself = remember(members) { Alerts.meKey(ctx)?.let { k -> members.firstOrNull { it.key == k }?.name } ?: me }
    LaunchedEffect(Unit) { FamilyConfig.load(ctx); MyDay.load(ctx) }
    val off by FamilyConfig.off.collectAsState()
    val allHabits by FamilyConfig.habits.collectAsState()
    val showHabits = Feature.HABITS.id !in off
    val finished by MyDay.doneIds.collectAsState()
    // A child sees their own and what anyone can take; what sits with others is for the parents.
    val kid = Access.secure(ctx) && role == Role.CHILD
    val tasks = remember(msgs, kid) {
        msgs.filter { it.kind == "task" && !it.done && (!kid || it.open || it.mine(me)) }.sortedBy { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE }
    }
    var view by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(VIEW_TODO) }
    if (view == VIEW_HABITS && !showHabits) view = VIEW_TODO
    var onlyMine by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var catId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var newKind by remember { mutableStateOf<String?>(null) }
    var detailId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showAdd) { if (showAdd) newKind = "ask" }
    // From the widget: open this task once the list has it.
    LaunchedEffect(Nav.task, tasks) { Nav.task?.let { id -> if (tasks.any { it.id == id }) { view = VIEW_TODO; detailId = id; Nav.task = null } } }
    var editOcc by remember { mutableStateOf<ChoreOcc?>(null) }
    var editChore by remember { mutableStateOf<Chore?>(null) }
    var editHabit by remember { mutableStateOf<Habit?>(null) }
    val today = LocalDate.now().toEpochDay()
    val occs = remember(chores, items, today) { choreOccurrences(chores, items, today, today + 6) }
    val byKey = remember(items) { items.associateBy { it.key } }
    val family = remember(members) { members.map { it.name.trim() }.filter { it.isNotBlank() } }
    val rows = remember(allHabits, family, today, kid, myself) {
        allHabits.filter { it.on(today) }.flatMap { h -> h.people(family.ifEmpty { listOf(myself) }).map { h to it } }
            .filter { (_, p) -> !kid || p.equals(myself.trim(), true) }
            .sortedBy { (_, p) -> if (p.equals(myself.trim(), true)) 0 else 1 }
    }
    val progress = myProgress(tasks, msgs, occs, rows, byKey, me, myself, finished, today, showHabits)

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item { ScreenTitle("משימות", dayLabel(today)) }
        if (progress.total > 0) item { ProgressCard(progress) }
        item { Segments(if (showHabits) listOf("לעשות", "קבועות", "הרגלים") else listOf("לעשות", "קבועות"), view) { view = it } }
        when (view) {
            VIEW_TODO -> {
                val mine = tasks.filter { !onlyMine || it.open || it.mine(me) }
                val cats = mine.map { it.category() }.distinct().sortedBy { it.ordinal }
                val pick = cats.firstOrNull { it.id == catId }
                if (tasks.size > 3) item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!kid) FilterChip(selected = onlyMine, onClick = { onlyMine = !onlyMine }, label = { Text("שלי ופנויות") })
                        if (cats.size > 1) for (c in cats) FilterChip(selected = pick == c, onClick = { catId = if (pick == c) "" else c.id }, label = { Text(c.label) }, leadingIcon = { CatTile(c, 22.dp) })
                    }
                }
                val now = System.currentTimeMillis()
                val end = endOfToday()
                val groups = mine.filter { pick == null || it.category() == pick }.groupBy { taskGroup(it.dueAt, now, end) }
                if (groups.isEmpty()) item { EmptyState("✨", "אין משימות פתוחות", "משימה חדשה מוסיפים בכפתור למטה") }
                for (g in TaskGroup.entries) {
                    val list = groups[g] ?: continue
                    item(key = "g${g.name}") { GroupLabel(g.title, warn = g == TaskGroup.LATE) }
                    items(list, key = { "t" + it.id }) { t -> TaskCard(t, me, role.canEdit()) { detailId = t.id } }
                }
            }
            VIEW_REPEAT -> {
                if (chores.isEmpty()) item { EmptyState("🔁", "עוד אין משימות קבועות", "כמו הכלב, כלים או זבל. אפשר גם בתורנות") }
                else for (i in 0..6) {
                    val day = today + i
                    val list = occs.filter { it.date == day }
                    if (list.isEmpty() && i != 0) continue
                    item(key = "ch$day") { GroupLabel(if (i == 0) "היום" else if (i == 1) "מחר" else dayLabel(day)) }
                    if (list.isEmpty()) item(key = "none") { Text("אין משימות קבועות להיום", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)) }
                    items(list, key = { "c${it.key}" }) { o ->
                        ChoreRow(o, onToggle = {
                            if (!o.done && o.date == today) Celebrate.now(ctx, "כל הכבוד!")
                            scope.launch(Dispatchers.IO) { HomeActions.toggleDone(ctx, o) }
                        }, onClick = { editOcc = o })
                    }
                }
            }
            else -> {
                if (rows.isEmpty()) item { EmptyState("🌱", if (allHabits.isEmpty()) "עוד אין הרגלים" else "אין הרגלים להיום", "כמו 20 דקות קריאה או 8 כוסות מים ביום") }
                items(rows, key = { (h, p) -> "h" + h.id + p }) { (h, p) ->
                    HabitRow(h, p, habitCount(byKey[habitKey(h.id, today, p)]), !p.equals(myself.trim(), true), if (role.canEdit()) ({ editHabit = h }) else null)
                }
                // Habits of other weekdays stay reachable for a change.
                val rest = allHabits.filter { !it.on(today) }
                if (role.canEdit() && rest.isNotEmpty()) {
                    item(key = "hrest") { GroupLabel("בימים אחרים") }
                    items(rest, key = { "hr" + it.id }) { h -> FlatCard(onClick = { editHabit = h }) { Text(h.name, Modifier.padding(16.dp), fontWeight = FontWeight.Medium) } }
                }
            }
        }
    }

    editOcc?.let { o ->
        ChoreOccDialog(
            o, names, onDismiss = { editOcc = null },
            onSave = { who, done ->
                val base = o.item ?: ChoreItem(key = o.key, choreKey = o.chore.key, date = o.date)
                scope.launch(Dispatchers.IO) {
                    val by = if (done) (Alerts.me(ctx)?.name ?: Sync.deviceName(ctx)) else ""
                    HomeActions.saveItem(ctx, base.copy(assignee = who, done = done, doneBy = if (done) (base.doneBy.ifBlank { by }) else ""))
                }
                editOcc = null
            },
            onRemove = {
                o.item?.let { i -> scope.launch(Dispatchers.IO) { HomeActions.deleteItem(ctx, i) } }
                editOcc = null
            },
            onEditChore = { editChore = o.chore; editOcc = null }
        )
    }
    if (newKind == "ask") AlertDialog(
        onDismissRequest = { newKind = null; onAddDone() },
        title = { Text("מה מוסיפים?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KindRow(Icons.Rounded.TaskAlt, androidx.compose.ui.graphics.Color(0xFF3B82F6), "משימה", "פעם אחת, עם מיקום, קבצים ותזכורת") { newKind = "once" }
                KindRow(Icons.Rounded.Repeat, androidx.compose.ui.graphics.Color(0xFF14B8A6), "משימה קבועה", "כלים כל ערב, זבל בראשון, גם בתורנות") { newKind = "repeat" }
                if (showHabits) KindRow(Icons.Rounded.AutoStories, androidx.compose.ui.graphics.Color(0xFFF59E0B), "הרגל", "קריאה, מים, אימון, עם מונה יומי") { newKind = "habit" }
            }
        },
        confirmButton = { TextButton(onClick = { newKind = null; onAddDone() }) { Text("ביטול") } }
    )
    detailId?.let { id ->
        val t = msgs.firstOrNull { it.id == id }
        if (t == null || t.done) detailId = null else TaskDetailDialog(t, me, role.canEdit()) { detailId = null }
    }
    if (newKind == "once") TaskForm(members, me, "", onDismiss = { newKind = null; onAddDone() }) { view = VIEW_TODO }
    if (newKind == "habit" || editHabit != null) HabitDialog(editHabit, family) { if (newKind == "habit") view = VIEW_HABITS; editHabit = null; newKind = null; onAddDone() }
    if (newKind == "repeat" || editChore != null) {
        ChoreDialog(
            initial = editChore, names = names,
            onDismiss = { editChore = null; newKind = null; onAddDone() },
            onCreate = { name, days, time, who, date ->
                scope.launch(Dispatchers.IO) { HomeActions.addChore(ctx, name, days, time, who, date) }
                view = VIEW_REPEAT; newKind = null; onAddDone()
            },
            onUpdate = { c ->
                scope.launch(Dispatchers.IO) { HomeActions.saveChore(ctx, c) }
                editChore = null
            },
            onDelete = { c ->
                scope.launch(Dispatchers.IO) { HomeActions.deleteChore(ctx, c) }
                editChore = null
            }
        )
    }
}

/** My day so far, for the ring: my repeating tasks and habits of today, my tasks due by tonight, and what I finished today. */
fun myProgress(
    open: List<ChatMsg>, all: List<ChatMsg>, occs: List<ChoreOcc>, habits: List<Pair<Habit, String>>, items: Map<String, ChoreItem>,
    me: String, myself: String, finished: Set<String>, today: Long, withHabits: Boolean
): DayProgress {
    val end = endOfToday()
    return dayProgress(
        occs.filter { it.date == today && it.assignee.trim().equals(myself.trim(), true) }.map { it.done },
        if (!withHabits) emptyList() else habits.filter { it.second.trim().equals(myself.trim(), true) }.map { (h, p) -> habitCount(items[habitKey(h.id, today, p)]) >= h.target },
        open.count { it.mine(me) && it.dueAt in 1..end && it.id !in finished },
        all.count { it.id in finished }
    )
}

@Composable
private fun KindRow(icon: androidx.compose.ui.graphics.vector.ImageVector, color: androidx.compose.ui.graphics.Color, title: String, about: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconTile(icon, color)
        Column {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(about, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BirthdayDialog(initial: Birthday?, onDismiss: () -> Unit, onSave: (Birthday) -> Unit, onDelete: (Birthday) -> Unit) {
    val ctx = LocalContext.current
    val t = LocalDate.now()
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var month by remember { mutableIntStateOf(initial?.month ?: t.monthValue) }
    var day by remember { mutableIntStateOf(initial?.day ?: t.dayOfMonth) }
    var year by remember { mutableIntStateOf(initial?.year ?: 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "יום הולדת חדש" else "עריכת יום הולדת") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("שם") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                OutlinedButton(onClick = {
                    val start = LocalDate.of(if (year > 0) year else 2016, month, day).toEpochDay()
                    pickDate(ctx, start) {
                        val d = LocalDate.ofEpochDay(it)
                        month = d.monthValue; day = d.dayOfMonth
                        if (year > 0 || initial == null) year = d.year
                    }
                }) { Text("$day/$month" + if (year > 0) "/$year" else "") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = year == 0, onCheckedChange = { year = if (it) 0 else t.year })
                    Text("בלי שנת לידה")
                }
                if (initial != null) {
                    TextButton(onClick = { onDelete(initial) }) { Text("מחיקה", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(
                        Birthday(
                            key = initial?.key ?: UUID.randomUUID().toString(), name = name.trim(),
                            month = month, day = day, year = year
                        )
                    )
                }
            ) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@Composable
fun BirthdaysScreen(birthdays: List<Birthday>, showAdd: Boolean, onAddDone: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var edit by remember { mutableStateOf<Birthday?>(null) }
    val today = LocalDate.now().toEpochDay()
    val sorted = remember(birthdays, today) { birthdays.sortedBy { nextBirthday(it.month, it.day, today) } }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item { ScreenTitle("ימי הולדת", "הקרובים ראשונים") }
        if (birthdays.isEmpty()) item { EmptyState("🎂", "עוד אין ימי הולדת", "לחצו על \"יום הולדת\" כדי להוסיף") }
        items(sorted, key = { "b${it.key}" }) { b ->
            val next = nextBirthday(b.month, b.day, today)
            val left = (next - today).toInt()
            val age = turning(b.year, next)
            Card(
                modifier = Modifier.fillMaxWidth().clickable { edit = b },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StoreAvatar(b.name, size = 40.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(b.name, fontWeight = FontWeight.Bold)
                        Text(
                            "${b.day}/${b.month}" + (age?.let { " · גיל $it" } ?: ""),
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    when {
                        left == 0 -> Pill("היום 🎂", Palette.UrgentBg, Palette.UrgentFg)
                        left == 1 -> Pill("מחר", Palette.SoonBg, Palette.SoonFg)
                        left <= 14 -> Pill("בעוד $left ימים", Palette.SoonBg, Palette.SoonFg)
                        else -> Pill("בעוד $left ימים", Palette.OkBg, Palette.OkFg)
                    }
                }
            }
        }
    }
    if (showAdd || edit != null) {
        BirthdayDialog(
            initial = edit,
            onDismiss = { edit = null; onAddDone() },
            onSave = { b ->
                scope.launch(Dispatchers.IO) { HomeActions.saveBirthday(ctx, b) }
                edit = null
                onAddDone()
            },
            onDelete = { b ->
                scope.launch(Dispatchers.IO) { HomeActions.deleteBirthday(ctx, b) }
                edit = null
            }
        )
    }
}
