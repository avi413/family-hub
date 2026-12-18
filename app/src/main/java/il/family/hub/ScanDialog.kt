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
import androidx.compose.ui.graphics.asImageBitmap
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
import il.family.hub.sched.ScanLesson
import il.family.hub.sched.ScanParty
import il.family.hub.sched.ScanResult
import il.family.hub.sched.ScanVoucher
import il.family.hub.sched.parseDmy
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.parseScan
import il.family.hub.sched.nextBirthday
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.UUID

/** Saving must outlive the dialog: a scope tied to the dialog is cancelled the moment it closes, half way through. */
private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Photo in, entries out: first say who it is for, then read a timetable or a party invitation and confirm before anything is saved. */
@Composable
fun ScanDialog(initial: Uri?, members: List<Member>, activities: List<Activity>, startVoucher: Boolean = false, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    var picked by remember { mutableStateOf(initial) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var state by remember { mutableStateOf<ScanState>(ScanState.Idle) }
    val kids = remember(members) { members.filter { it.role == "child" }.map { it.name } }
    var who by remember { mutableStateOf(kids.singleOrNull() ?: "") }
    var voucher by remember { mutableStateOf(startVoucher) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) { picked = it; uri = it } }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) { picked = camUri; uri = camUri } }

    LaunchedEffect(uri) {
        val u = uri ?: return@LaunchedEffect
        state = ScanState.Loading
        state = withContext(Dispatchers.IO) {
            if (voucher) {
                // The barcode is read on the phone, the text by Gemini; a voucher with only a barcode is still worth saving.
                val bc = Barcodes.read(ctx, u)
                var st = Vision.analyze(ctx, u, voucher = true)
                if (st is ScanState.Failed && bc != null) {
                    st = ScanState.Done(ScanResult("voucher", "", emptyList(), null, ScanVoucher("", "", "", null, null, "")))
                }
                if (st is ScanState.Done) st = st.copy(barcode = bc)
                st
            } else Vision.analyze(ctx, u)
        }
    }

    when (val s = state) {
        ScanState.Idle -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("סריקת תמונה") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Chips(listOf("📅 מערכת או הזמנה" to "0", "🎟 שובר או קופון" to "1"), if (voucher) "1" else "0") { voucher = it == "1" }
                    if (!voucher) {
                        Text("1. למי זה שייך?", fontWeight = FontWeight.Bold)
                        if (kids.isNotEmpty()) Chips(kids.map { it to it }, who) { who = it }
                        OutlinedTextField(
                            value = who, onValueChange = { who = it }, label = { Text(if (kids.isEmpty()) "שם הילד/ה" else "או שם אחר") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                        )
                        Text("2. התמונה", fontWeight = FontWeight.Bold)
                    }
                    Text(
                        if (voucher) "צלמו את השובר. אקרא את הפרטים ואת הברקוד או ה-QR, כדי שאפשר יהיה להציג אותם בקופה."
                        else "מערכת שעות או הזמנה לאירוע (יום הולדת, בר/בת מצווה). תוכלו לאשר ולתקן לפני השמירה.",
                        fontSize = 14.sp
                    )
                    if (picked != null) {
                        Text("✅ התמונה מוכנה", fontSize = 14.sp)
                        Button(modifier = Modifier.fillMaxWidth(), enabled = voucher || who.isNotBlank(), onClick = { uri = picked }) { Text("קריאת התמונה") }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = voucher || who.isNotBlank(),
                        onClick = {
                            val dir = File(ctx.cacheDir, "scan").also { it.mkdirs() }
                            val f = File(dir, "scan_${System.currentTimeMillis()}.jpg")
                            camUri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            camera.launch(camUri!!)
                        }
                    ) { Text("📷 צילום") }
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = voucher || who.isNotBlank(), onClick = { gallery.launch("image/*") }) { Text("🖼 בחירה מהגלריה") }
                    if (!voucher) OutlinedButton(
                        modifier = Modifier.fillMaxWidth(), enabled = who.isNotBlank(),
                        onClick = {
                            val txt = clip.getText()?.text.orEmpty()
                            state = try {
                                val r = parseScan(txt.substring(txt.indexOf('{').coerceAtLeast(0)))
                                if (r.lessons.isEmpty() && r.party == null) ScanState.Failed("לא מצאתי במה שהועתק מערכת שעות או אירוע.") else ScanState.Done(r)
                            } catch (e: Exception) {
                                ScanState.Failed("הטקסט שהועתק לא נראה כמו מערכת מוכנה. העתיקו שוב את כל ההודעה.")
                            }
                        }
                    ) { Text("📋 הדבקת מערכת מוכנה (מהלוח)") }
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
                r.kind == "party" && r.party != null -> PartyReview(r.party, who.trim(), kids, onDismiss)
                r.kind == "voucher" && r.voucher != null -> VoucherReview(r.voucher, s.barcode, onDismiss)
                else -> AlertDialog(
                    onDismissRequest = onDismiss,
                    shape = MaterialTheme.shapes.extraLarge,
                    title = { Text("לא זיהיתי") },
                    text = { Text("לא מצאתי בתמונה מערכת שעות, הזמנה לאירוע או שובר. נסו תמונה ברורה וישרה יותר.", fontSize = 14.sp) },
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
    // Also lessons saved earlier under the class label from the photo (for example "ח'3") instead of the child's name.
    val old = remember(existing, who) {
        existing.filter { it.kind == SCHOOL && (it.who.trim().equals(who, true) || (r.child.isNotBlank() && it.who.trim().equals(r.child.trim(), true))) }
    }
    var replaceOld by remember { mutableStateOf(old.isNotEmpty()) }
    val chosen = checked.count { it }
    val byDay = remember(r) { r.lessons.withIndex().groupBy { it.value.day }.toSortedMap() }
    val needsBells = r.lessons.any { it.start < 0 }
    val maxPeriod = r.lessons.maxOf { it.period }
    val bells = remember { mutableStateListOf<Int>().apply { Bells.get(ctx).forEach { add(it.first); add(it.second) } } }
    fun st(l: ScanLesson) = if (l.start >= 0) l.start else bells[2 * (l.period - 1).coerceIn(0, bells.size / 2 - 1)]
    fun en(l: ScanLesson) = if (l.start >= 0) l.end else bells[2 * (l.period - 1).coerceIn(0, bells.size / 2 - 1) + 1]
    ReviewFrame(
        title = "מערכת שעות של $who",
        subtitle = "${r.lessons.size} שיעורים ב-${byDay.size} ימים. בדקו שהכל נקרא נכון.",
        confirmText = "שמירת $chosen שיעורים",
        confirmEnabled = chosen > 0,
        onDismiss = onDismiss,
        onConfirm = {
            saveScope.launch {
                var added = 0
                val days = mutableSetOf<Int>()
                val keep = if (replaceOld) emptyList() else existing
                if (replaceOld) {
                    old.forEach { ScheduleActions.deleteActivity(ctx, it) }
                    if (r.child.isNotBlank() && !r.child.trim().equals(who, true)) {
                        AppDb.get(ctx).chores().everything()
                            .filter { it.days != 0 && it.name.trim().equals("הכנת תיק ל${r.child.trim()}", true) }
                            .forEach { HomeActions.deleteChore(ctx, it) }
                    }
                }
                if (needsBells) Bells.set(ctx, bells.chunked(2).map { it[0] to it[1] })
                r.lessons.forEachIndexed { i, l ->
                    if (!checked[i]) return@forEachIndexed
                    days += l.day
                    val dup = keep.any {
                        it.kind == SCHOOL && it.who.trim().equals(who, true) && it.weekday == l.day &&
                            it.startMin == st(l) && it.name.trim() == l.subject
                    }
                    if (dup) return@forEachIndexed
                    ScheduleActions.saveActivity(
                        ctx,
                        Activity(
                            key = UUID.randomUUID().toString(), name = l.subject, who = who, kind = SCHOOL, weekday = l.day,
                            startMin = st(l), endMin = en(l), place = l.room, note = l.note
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
                        "יום ${DAY_NAMES[d]}: ${hm(ls.minOf { st(it) })}–${hm(ls.maxOf { en(it) })} · ${ls.size} שיעורים",
                        fontSize = 14.sp, color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Text(
                    "🔔 תגיע התראה לפני השיעור הראשון ולפני האחרון (אפשר לשנות בהגדרות).",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        if (old.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().clickable { replaceOld = !replaceOld }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = replaceOld, onCheckedChange = { replaceOld = it })
                Column {
                    Text("🔄 להחליף את המערכת הקיימת של $who", fontSize = 14.sp)
                    Text("${old.size} שיעורים שמורים יימחקו ובמקומם ייכנסו אלה", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth().clickable { bagTask = !bagTask }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = bagTask, onCheckedChange = { bagTask = it })
            Column {
                Text("🎒 משימת \"הכנת תיק\" בערב שלפני כל יום לימודים", fontSize = 14.sp)
                Text("משויכת ל$who, עם התראה", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (needsBells) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("🔔 שעות הצלצול", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(
                        "במערכת שבתמונה אין שעות, רק מספרי שיעור. הכנסתי שעות צלצול רגילות, תקנו לפי בית הספר (נשמר לפעם הבאה).",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    for (n in 1..maxPeriod) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("שיעור $n", Modifier.width(64.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onTertiaryContainer)
                            OutlinedButton(onClick = { pickTime(ctx, bells[2 * (n - 1)]) { bells[2 * (n - 1)] = it } }) { Text(hm(bells[2 * (n - 1)])) }
                            Text("–", color = MaterialTheme.colorScheme.onTertiaryContainer)
                            OutlinedButton(onClick = { pickTime(ctx, bells[2 * (n - 1) + 1]) { bells[2 * (n - 1) + 1] = it } }) { Text(hm(bells[2 * (n - 1) + 1])) }
                        }
                    }
                }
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
                                Text(hm(st(l)), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(hm(en(l)), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(l.subject, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                if (l.room.isNotBlank()) Text(l.room, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun PartyReview(p: ScanParty, who: String, kids: List<String>, onDismiss: () -> Unit) {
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
    var invitee by remember { mutableStateOf(who) }
    var eventType by remember { mutableStateOf(p.eventType.ifBlank { "יום הולדת" }) }
    val isBirthday = eventType.contains("הולדת")
    ReviewFrame(
        title = "🎉 הזמנה: $eventType",
        subtitle = "של ${name.ifBlank { "..." }} · משתתפים: $invitee",
        confirmText = "הוספה לשבוע",
        confirmEnabled = name.isNotBlank(),
        onDismiss = onDismiss,
        onConfirm = {
            val d = LocalDate.ofEpochDay(date)
            saveScope.launch {
                ScheduleActions.addNew(
                    ctx, "$eventType של ${name.trim()}".trim(), invitee.trim(), FLEX, 0, start, minOf(start + 120, 23 * 60 + 59),
                    place, "", "", date
                )
                if (alsoBirthday && isBirthday) {
                    HomeActions.saveBirthday(ctx, Birthday(key = UUID.randomUUID().toString(), name = name.trim(), month = d.monthValue, day = d.dayOfMonth))
                }
                withContext(Dispatchers.Main) { toast(ctx, "נוסף לשבוע") }
            }
            onDismiss()
        }
    ) {
        OutlinedTextField(
            value = eventType, onValueChange = { eventType = it }, label = { Text("סוג האירוע") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        Chips(listOf("יום הולדת", "בר מצווה", "בת מצווה", "חתונה").map { it to it }, eventType) { eventType = it }
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("חוגג/ת") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        Text("מי משתתף?", fontWeight = FontWeight.Bold)
        Chips((kids + FAMILY).map { it to it }, invitee) { invitee = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text("📅 ${dayLabel(date)}") }
            OutlinedButton(onClick = { pickTime(ctx, start) { start = it } }) { Text("🕓 ${hm(start)}") }
        }
        OutlinedTextField(
            value = place, onValueChange = { place = it }, label = { Text("מקום") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        if (isBirthday) Row(Modifier.fillMaxWidth().clickable { alsoBirthday = !alsoBirthday }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = alsoBirthday, onCheckedChange = { alsoBirthday = it })
            Text("להוסיף גם ליום ההולדת השנתי (בתאריך הזה)", fontSize = 14.sp)
        }
        Text(
            "האירוע ייכנס לשבוע עם התראה. מי שמסיע ואוסף עוד לא נקבע, ולכן ההורים יקבלו התראה.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun VoucherReview(v: ScanVoucher, barcode: Pair<String, String>?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var store by remember { mutableStateOf(v.store.ifBlank { v.title }.ifBlank { "שובר" }) }
    var code by remember { mutableStateOf(v.code) }
    var amount by remember { mutableStateOf(v.amount?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() } ?: "") }
    var expiry by remember { mutableStateOf<Long?>(v.expiry?.let { it / 86_400_000L }) }
    val bmp = remember(barcode) { barcode?.let { Barcodes.encode(it.first, it.second, 700) } }
    ReviewFrame(
        title = "🎟 שובר חדש",
        subtitle = if (barcode != null) "נקרא גם הברקוד. בדקו שהפרטים נכונים." else "בדקו שהפרטים נכונים.",
        confirmText = "שמירת השובר",
        confirmEnabled = store.isNotBlank() && (code.isNotBlank() || barcode != null),
        onDismiss = onDismiss,
        onConfirm = {
            val raw = listOf(v.title, v.notes, if (code.isNotBlank()) "שובר $code" else "").filter { it.isNotBlank() }.joinToString("\n")
            val exp = expiry?.let { (it + 1) * 86_400_000L - 60_000L }
            saveScope.launch {
                val ok = Actions.addVoucher(
                    ctx, store.trim(), code.trim().ifBlank { null }, amount.replace(',', '.').toDoubleOrNull(), exp,
                    raw.ifBlank { store }, barcode?.first, barcode?.second
                )
                withContext(Dispatchers.Main) { toast(ctx, if (ok) "השובר נשמר" else "השובר הזה כבר שמור") }
            }
            onDismiss()
        }
    ) {
        if (v.title.isNotBlank() && v.title != store) Text(v.title, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = store, onValueChange = { store = it }, label = { Text("שם החנות או סוג השובר") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        OutlinedTextField(
            value = code, onValueChange = { code = it }, label = { Text("מספר השובר") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        OutlinedTextField(
            value = amount, onValueChange = { amount = it }, label = { Text("סכום ב-₪ (אם יש)") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { pickDate(ctx, expiry ?: (System.currentTimeMillis() / 86_400_000L)) { expiry = it } }) {
                Text(expiry?.let { "📅 בתוקף עד ${dayLabel(it)}" } ?: "📅 בחירת תוקף")
            }
            if (expiry != null) TextButton(onClick = { expiry = null }) { Text("ללא") }
        }
        if (v.notes.isNotBlank()) Text(v.notes, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (bmp != null) {
            Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.foundation.Image(bmp.asImageBitmap(), contentDescription = "ברקוד", modifier = Modifier.fillMaxWidth(0.7f))
                    Text(barcode!!.first, fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.DarkGray)
                }
            }
        } else {
            Text("לא נמצא ברקוד או QR בתמונה. אפשר להוסיף אחר כך מכרטיס השובר.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
