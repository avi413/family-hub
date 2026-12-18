package il.family.hub

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import il.family.hub.data.AppDb
import il.family.hub.data.Chore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import il.family.hub.data.Activity
import il.family.hub.data.Birthday
import il.family.hub.data.Member
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.FLEX
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.ScanParty
import il.family.hub.sched.ScanResult
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.UUID

/** Photo in, entries out: first say who it is for, then read a timetable or a party invitation and confirm before anything is saved. */
@Composable
fun ScanDialog(initial: Uri?, members: List<Member>, activities: List<Activity>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var picked by remember { mutableStateOf(initial) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var state by remember { mutableStateOf<ScanState>(ScanState.Idle) }
    val kids = remember(members) { members.filter { it.role == "child" }.map { it.name } }
    var who by remember { mutableStateOf(kids.singleOrNull() ?: "") }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) { picked = it; uri = it } }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) { picked = camUri; uri = camUri } }

    LaunchedEffect(uri) {
        val u = uri ?: return@LaunchedEffect
        state = ScanState.Loading
        state = withContext(Dispatchers.IO) { Vision.analyze(ctx, u) }
    }

    when (val s = state) {
        ScanState.Idle -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("סריקת תמונה") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. למי זה שייך?", fontWeight = FontWeight.Bold)
                    if (kids.isNotEmpty()) Chips(kids.map { it to it }, who) { who = it }
                    OutlinedTextField(
                        value = who, onValueChange = { who = it }, label = { Text(if (kids.isEmpty()) "שם הילד/ה" else "או שם אחר") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                    )
                    Text("2. התמונה", fontWeight = FontWeight.Bold)
                    Text("מערכת שעות או הזמנה ליום הולדת. תוכלו לאשר ולתקן לפני השמירה.", fontSize = 14.sp)
                    if (picked != null) {
                        Text("✅ התמונה מוכנה", fontSize = 14.sp)
                        Button(modifier = Modifier.fillMaxWidth(), enabled = who.isNotBlank(), onClick = { uri = picked }) { Text("קריאת התמונה") }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = who.isNotBlank(),
                        onClick = {
                            val dir = File(ctx.cacheDir, "scan").also { it.mkdirs() }
                            val f = File(dir, "scan_${System.currentTimeMillis()}.jpg")
                            camUri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            camera.launch(camUri!!)
                        }
                    ) { Text("📷 צילום") }
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = who.isNotBlank(), onClick = { gallery.launch("image/*") }) { Text("🖼 בחירה מהגלריה") }
                    Text(
                        "התמונה נשלחת לשירות Gemini של גוגל לצורך הקריאה.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
        )
        ScanState.Loading -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("קורא את התמונה...") },
            text = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("זה יכול לקחת עד חצי דקה", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
        )
        is ScanState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("לא הצלחתי") },
            text = { Text(s.message, fontSize = 14.sp) },
            confirmButton = { Button(onClick = { picked = uri ?: picked; uri = null; state = ScanState.Idle }) { Text("נסו שוב") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
        )
        is ScanState.Done -> {
            val r = s.result
            when {
                r.kind == "timetable" && r.lessons.isNotEmpty() -> TimetableReview(r, who.trim(), activities, onDismiss)
                r.kind == "party" && r.party != null -> PartyReview(r.party, who.trim(), onDismiss)
                else -> AlertDialog(
                    onDismissRequest = onDismiss,
                    shape = MaterialTheme.shapes.extraLarge,
                    title = { Text("לא זיהיתי") },
                    text = { Text("לא מצאתי בתמונה מערכת שעות או הזמנה ליום הולדת. נסו תמונה ברורה וישרה יותר.", fontSize = 14.sp) },
                    confirmButton = { Button(onClick = { picked = uri ?: picked; uri = null; state = ScanState.Idle }) { Text("נסו שוב") } },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
                )
            }
        }
    }
}

/** Full-width sheet: coloured header, scrolling body, buttons at the bottom. */
@Composable
private fun ReviewFrame(
    title: String, subtitle: String, confirmText: String, confirmEnabled: Boolean,
    onConfirm: () -> Unit, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.92f),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(modifier = Modifier.weight(1f), enabled = confirmEnabled, onClick = onConfirm) { Text(confirmText) }
                    OutlinedButton(onClick = onDismiss) { Text("ביטול") }
                }
            }
        }
    }
}

@Composable
private fun TimetableReview(r: ScanResult, who: String, existing: List<Activity>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val checked = remember { mutableStateListOf<Boolean>().apply { addAll(r.lessons.map { true }) } }
    var bagTask by remember { mutableStateOf(true) }
    val chosen = checked.count { it }
    val byDay = remember(r) { r.lessons.withIndex().groupBy { it.value.day }.toSortedMap() }
    ReviewFrame(
        title = "מערכת שעות של $who",
        subtitle = "${r.lessons.size} שיעורים ב-${byDay.size} ימים. בדקו שהכל נקרא נכון.",
        confirmText = "שמירת $chosen שיעורים",
        confirmEnabled = chosen > 0,
        onDismiss = onDismiss,
        onConfirm = {
            scope.launch(Dispatchers.IO) {
                var added = 0
                val days = mutableSetOf<Int>()
                r.lessons.forEachIndexed { i, l ->
                    if (!checked[i]) return@forEachIndexed
                    days += l.day
                    val dup = existing.any {
                        it.kind == SCHOOL && it.who.trim().equals(who, true) && it.weekday == l.day &&
                            it.startMin == l.start && it.name.trim() == l.subject
                    }
                    if (dup) return@forEachIndexed
                    ScheduleActions.saveActivity(
                        ctx,
                        Activity(
                            key = UUID.randomUUID().toString(), name = l.subject, who = who, kind = SCHOOL, weekday = l.day,
                            startMin = l.start, endMin = l.end, place = l.room, note = l.note
                        )
                    )
                    added++
                }
                if (bagTask && days.isNotEmpty()) {
                    // The evening before each school day: "pack the bag", assigned to the child, with a reminder.
                    val mask = days.fold(0) { acc, d -> acc or (1 shl ((d + 6) % 7)) }
                    val name = "הכנת תיק ל$who"
                    val old = AppDb.get(ctx).chores().everything().firstOrNull { it.days != 0 && it.name.trim().equals(name, true) }
                    if (old == null) {
                        HomeActions.saveChore(ctx, Chore(key = UUID.randomUUID().toString(), name = name, assignee = who, days = mask, timeMin = Alerts.equipMin(ctx)))
                    } else if (old.days or mask != old.days) {
                        HomeActions.saveChore(ctx, old.copy(days = old.days or mask))
                    }
                }
                withContext(Dispatchers.Main) { toast(ctx, "נוספו $added שיעורים") }
            }
            onDismiss()
        }
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("שעות הלימוד", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                byDay.forEach { (d, list) ->
                    val ls = list.map { it.value }
                    Text(
                        "יום ${DAY_NAMES[d]}: ${hm(ls.minOf { it.start })}–${hm(ls.maxOf { it.end })} · ${ls.size} שיעורים",
                        fontSize = 14.sp, color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Text(
                    "🔔 תגיע התראה לפני השיעור הראשון ולפני האחרון (אפשר לשנות בהגדרות).",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        Row(Modifier.fillMaxWidth().clickable { bagTask = !bagTask }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = bagTask, onCheckedChange = { bagTask = it })
            Column {
                Text("🎒 משימת \"הכנת תיק\" בערב שלפני כל יום לימודים", fontSize = 14.sp)
                Text("משויכת ל$who, עם התראה", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        byDay.forEach { (d, list) ->
            val allOn = list.all { checked[it.index] }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("יום ${DAY_NAMES[d]}", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text("${list.count { checked[it.index] }}/${list.size}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Checkbox(checked = allOn, onCheckedChange = { v -> list.forEach { checked[it.index] = v } })
                    }
                    list.forEachIndexed { n, iv ->
                        val l = iv.value
                        if (n > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                        Row(
                            Modifier.fillMaxWidth().clickable { checked[iv.index] = !checked[iv.index] }.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.width(54.dp)) {
                                Text(hm(l.start), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(hm(l.end), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(l.subject, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                if (l.room.isNotBlank()) Text("📍 ${l.room}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (l.note.isNotBlank()) Text("🎒 ${l.note}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Checkbox(checked = checked[iv.index], onCheckedChange = { checked[iv.index] = it })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartyReview(p: ScanParty, invitee: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = LocalDate.now().toEpochDay()
    var name by remember { mutableStateOf(p.celebrant) }
    var date by remember {
        mutableStateOf(
            if (p.year > 0) runCatching { LocalDate.of(p.year, p.month, p.day).toEpochDay() }.getOrElse { nextBirthday(p.month, p.day, today) }
            else nextBirthday(p.month, p.day, today)
        )
    }
    var start by remember { mutableIntStateOf(p.startMin ?: 16 * 60) }
    var place by remember { mutableStateOf(p.place) }
    var alsoBirthday by remember { mutableStateOf(false) }
    ReviewFrame(
        title = "🎂 הזמנה ליום הולדת",
        subtitle = "מוזמן/ת: $invitee",
        confirmText = "הוספה לשבוע",
        confirmEnabled = name.isNotBlank(),
        onDismiss = onDismiss,
        onConfirm = {
            val d = LocalDate.ofEpochDay(date)
            scope.launch(Dispatchers.IO) {
                ScheduleActions.addNew(
                    ctx, "יום הולדת של ${name.trim()}", invitee, FLEX, 0, start, minOf(start + 120, 23 * 60 + 59),
                    place, "", "", date
                )
                if (alsoBirthday) {
                    HomeActions.saveBirthday(ctx, Birthday(key = UUID.randomUUID().toString(), name = name.trim(), month = d.monthValue, day = d.dayOfMonth))
                }
                withContext(Dispatchers.Main) { toast(ctx, "נוסף לשבוע") }
            }
            onDismiss()
        }
    ) {
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("חוגג/ת") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text("📅 ${dayLabel(date)}") }
            OutlinedButton(onClick = { pickTime(ctx, start) { start = it } }) { Text("🕓 ${hm(start)}") }
        }
        OutlinedTextField(
            value = place, onValueChange = { place = it }, label = { Text("מקום") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        Row(Modifier.fillMaxWidth().clickable { alsoBirthday = !alsoBirthday }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = alsoBirthday, onCheckedChange = { alsoBirthday = it })
            Text("להוסיף גם ליום ההולדת השנתי (בתאריך הזה)", fontSize = 14.sp)
        }
        Text(
            "האירוע ייכנס לשבוע עם התראה. מי שמסיע ואוסף עוד לא נקבע, ולכן ההורים יקבלו התראה.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
