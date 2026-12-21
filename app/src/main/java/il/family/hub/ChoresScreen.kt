package il.family.hub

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import il.family.hub.data.AppDb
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
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = o.done, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    o.chore.name, fontWeight = FontWeight.Bold,
                    textDecoration = if (o.done) TextDecoration.LineThrough else null
                )
                when {
                    o.done -> Pill(
                        "בוצע" + (o.item?.doneBy?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                        Palette.OkBg, Palette.OkFg
                    )
                    o.assignee.isBlank() -> Pill("⚠ לא שויך", Palette.UrgentBg, Palette.UrgentFg)
                    else -> Pill("של ${o.assignee}", Palette.SoonBg, Palette.SoonFg)
                }
            }
            Text(hm(o.chore.timeMin), fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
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

/** A one-time task: what, who has it, by when, and the one button that matters now. */
@Composable
private fun TaskCard(t: ChatMsg, me: String, parent: Boolean) {
    val ctx = LocalContext.current
    Card(
        Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(t.text, fontWeight = FontWeight.Bold, maxLines = 3)
                val late = t.dueAt in 1 until System.currentTimeMillis()
                Text(
                    taskState(t) + " · מ${t.from}", fontSize = 12.sp,
                    color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                t.open -> FilledTonalButton(
                    onClick = { bgScope.launch { FamilyChat.claim(ctx, t.id) } },
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Palette.SoonBg, contentColor = Palette.SoonFg)
                ) { Text("אני לוקח") }
                parent || t.mine(me) || t.from.trim().equals(me.trim(), true) -> TextButton(onClick = { bgScope.launch { FamilyChat.done(ctx, t.id) } }) { Text("✓ בוצע") }
            }
        }
    }
}

/** A parcel waiting at a pickup point is a task too: where, until when, the code, and "collected". */
@Composable
private fun ParcelCard(d: il.family.hub.data.Delivery, onCollect: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable { Nav.tab = 4 }, shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("לאסוף חבילה · ${d.carrier}", fontWeight = FontWeight.Bold)
                val left = d.deadline?.let { ((it - System.currentTimeMillis()) / 86_400_000L).toInt() }
                Text(
                    listOfNotNull(d.pickupPoint, d.pickupCode?.let { "קוד $it" }, left?.let { if (it <= 0) "היום אחרון!" else "עוד $it ימים" }).joinToString(" · "),
                    fontSize = 12.sp, maxLines = 2,
                    color = if (left != null && left <= 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onCollect) { Text("✓ נאסף") }
        }
    }
}

@Composable
fun ChoresScreen(
    chores: List<Chore>, items: List<ChoreItem>, names: List<String>, members: List<Member>,
    showAdd: Boolean, onAddDone: () -> Unit, modifier: Modifier
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // One place for everything to do: one-time tasks (sent in the chat), parcels to collect, and repeating chores.
    val msgs by FamilyChat.messages.collectAsState()
    val me = Sync.deviceName(ctx)
    val role by Access.role.collectAsState()
    val tasks = remember(msgs) { msgs.filter { it.kind == "task" && !it.done }.sortedBy { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE } }
    val mineT = tasks.filter { it.mine(me) }
    val openT = tasks.filter { it.open }
    // A child sees their own and what anyone can take; what sits with others is for the parents.
    val kid = Access.secure(ctx) && role == Role.CHILD
    val othersT = if (kid) emptyList() else tasks.filter { !it.mine(me) && !it.open }
    val parcels by AppDb.get(ctx).deliveries().all().collectAsState(initial = emptyList())
    val waiting = if (!Access.secure(ctx) || role.canSeeMoney()) parcels.filter { !it.collected } else emptyList()
    var newKind by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showAdd) { if (showAdd) newKind = "ask" }
    var editOcc by remember { mutableStateOf<ChoreOcc?>(null) }
    var editChore by remember { mutableStateOf<Chore?>(null) }
    val today = LocalDate.now().toEpochDay()
    val occs = remember(chores, items, today) { choreOccurrences(chores, items, today, today + 6) }
    val open = occs.count { it.date == today && !it.done }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item { ScreenTitle("משימות", listOfNotNull(
            "${mineT.size} שלי".takeIf { mineT.isNotEmpty() }, "${openT.size} מחכות שמישהו ייקח".takeIf { openT.isNotEmpty() },
            "$open קבועות להיום".takeIf { open > 0 }
        ).joinToString(" · ").ifBlank { "אין משימות פתוחות" }) }
        fun section(title: String, list: List<ChatMsg>) {
            if (list.isEmpty()) return
            item(key = "h$title") { Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
            items(list, key = { "t" + it.id }) { t -> TaskCard(t, me, role.canEdit()) }
        }
        section("📌 שלי", mineT)
        section("✋ מחכות שמישהו ייקח", openT)
        if (waiting.isNotEmpty()) {
            item(key = "hparcels") { Text("📦 חבילות לאסוף", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
            items(waiting, key = { "p" + it.id }) { d -> ParcelCard(d) { scope.launch(Dispatchers.IO) { Actions.collect(ctx, d) } } }
        }
        if (!Access.secure(ctx) || role.canSeeMoney()) item(key = "allparcels") {
            TextButton(onClick = { Nav.tab = 4 }) { Text("📦 כל החבילות (גם שנאספו) ←") }
        }
        section("👀 אצל אחרים", othersT)
        item(key = "hrepeat") { Text("🔁 משימות קבועות", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp)) }
        if (chores.isEmpty()) {
            item { EmptyState("🧹", "עוד אין משימות קבועות", "לחצו על \"משימה חדשה\" ובחרו \"חוזרת\": כמו הכלב, כלים או זבל") }
        }
        for (i in 0..6) {
            val day = today + i
            val list = occs.filter { it.date == day }
            if (list.isEmpty() && i != 0) continue
            item(key = "ch$day") {
                Text(
                    dayLabel(day) + if (i == 0) " · היום" else "",
                    fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    color = if (i == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (list.isEmpty()) Text("—", color = MaterialTheme.colorScheme.outline)
            }
            items(list, key = { "c${it.key}" }) { o ->
                ChoreRow(o, onToggle = { scope.launch(Dispatchers.IO) { HomeActions.toggleDone(ctx, o) } }, onClick = { editOcc = o })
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
        title = { Text("משימה חדשה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { newKind = "once" }, modifier = Modifier.fillMaxWidth()) { Text("📌 פעם אחת (תביא חלב, תתקשר לסבתא)") }
                OutlinedButton(onClick = { newKind = "repeat" }, modifier = Modifier.fillMaxWidth()) { Text("🔁 חוזרת (כלים כל ערב, זבל בראשון)") }
            }
        },
        confirmButton = { TextButton(onClick = { newKind = null; onAddDone() }) { Text("ביטול") } }
    )
    if (newKind == "once") TaskDialog(members, me, "", onDismiss = { newKind = null; onAddDone() }) { body, to, due ->
        newKind = null; onAddDone()
        bgScope.launch {
            val ok = FamilyChat.send(ctx, body, kind = "task", to = to, dueAt = due)
            kotlinx.coroutines.withContext(Dispatchers.Main) { toast(ctx, if (ok) "המשימה נשלחה לכולם" else "המשימה לא נשלחה. בדקו חיבור") }
        }
    }
    if (newKind == "repeat" || editChore != null) {
        ChoreDialog(
            initial = editChore, names = names,
            onDismiss = { editChore = null; newKind = null; onAddDone() },
            onCreate = { name, days, time, who, date ->
                scope.launch(Dispatchers.IO) { HomeActions.addChore(ctx, name, days, time, who, date) }
                newKind = null; onAddDone()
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
