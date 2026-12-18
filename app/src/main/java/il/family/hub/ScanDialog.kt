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

/** Photo in, entries out: reads a timetable or a party invitation and lets the user confirm before anything is saved. */
@Composable
fun ScanDialog(initial: Uri?, members: List<Member>, activities: List<Activity>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var uri by remember { mutableStateOf(initial) }
    var state by remember { mutableStateOf<ScanState>(ScanState.Idle) }
    val kids = remember(members) { members.filter { it.role == "child" }.map { it.name } }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) uri = it }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) uri = camUri }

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
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("צלמו או בחרו מערכת שעות או הזמנה ליום הולדת, ואני אקרא אותה. תוכלו לאשר ולתקן לפני השמירה.", fontSize = 14.sp)
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val dir = File(ctx.cacheDir, "scan").also { it.mkdirs() }
                            val f = File(dir, "scan_${System.currentTimeMillis()}.jpg")
                            camUri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            camera.launch(camUri!!)
                        }
                    ) { Text("📷 צילום") }
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { gallery.launch("image/*") }) { Text("🖼 בחירה מהגלריה") }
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
        )
        is ScanState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("לא הצלחתי") },
            text = { Text(s.message, fontSize = 14.sp) },
            confirmButton = { Button(onClick = { uri = null; state = ScanState.Idle }) { Text("נסו שוב") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
        )
        is ScanState.Done -> {
            val r = s.result
            when {
                r.kind == "timetable" && r.lessons.isNotEmpty() -> TimetableReview(r, kids, activities, onDismiss)
                r.kind == "party" && r.party != null -> PartyReview(r.party, kids, onDismiss)
                else -> AlertDialog(
                    onDismissRequest = onDismiss,
                    shape = MaterialTheme.shapes.extraLarge,
                    title = { Text("לא זיהיתי") },
                    text = { Text("לא מצאתי בתמונה מערכת שעות או הזמנה ליום הולדת. נסו תמונה ברורה וישרה יותר.", fontSize = 14.sp) },
                    confirmButton = { Button(onClick = { uri = null; state = ScanState.Idle }) { Text("נסו שוב") } },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
                )
            }
        }
    }
}

@Composable
private fun TimetableReview(r: ScanResult, kids: List<String>, existing: List<Activity>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var child by remember { mutableStateOf(r.child.ifBlank { kids.firstOrNull() ?: "" }) }
    val checked = remember { mutableStateListOf<Boolean>().apply { addAll(r.lessons.map { true }) } }
    val chosen = checked.count { it }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("מערכת שעות: ${r.lessons.size} שיעורים") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = child, onValueChange = { child = it }, label = { Text("של איזה ילד/ה") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (kids.isNotEmpty()) Chips(kids.map { it to it }, child) { child = it }
                Text("בדקו שהכל נקרא נכון, וסמנו החוצה מה שלא:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                r.lessons.forEachIndexed { i, l ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = checked[i], onCheckedChange = { checked[i] = it })
                        Text(
                            "${DAY_NAMES[l.day]} ${hm(l.start)}–${hm(l.end)} · ${l.subject}" +
                                (if (l.room.isNotBlank()) " · ${l.room}" else "") +
                                (if (l.note.isNotBlank()) " · 🎒 ${l.note}" else ""),
                            fontSize = 14.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = child.isNotBlank() && chosen > 0,
                onClick = {
                    val who = child.trim()
                    scope.launch(Dispatchers.IO) {
                        var added = 0
                        r.lessons.forEachIndexed { i, l ->
                            if (!checked[i]) return@forEachIndexed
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
                        withContext(Dispatchers.Main) { toast(ctx, "נוספו $added שיעורים") }
                    }
                    onDismiss()
                }
            ) { Text("הוספת $chosen שיעורים") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@Composable
private fun PartyReview(p: ScanParty, kids: List<String>, onDismiss: () -> Unit) {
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
    var invitee by remember { mutableStateOf(kids.firstOrNull() ?: "") }
    var alsoBirthday by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("הזמנה ליום הולדת") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("חוגג/ת") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickDate(ctx, date) { date = it } }) { Text(dayLabel(date)) }
                    OutlinedButton(onClick = { pickTime(ctx, start) { start = it } }) { Text(hm(start)) }
                }
                OutlinedTextField(
                    value = place, onValueChange = { place = it }, label = { Text("מקום") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                OutlinedTextField(
                    value = invitee, onValueChange = { invitee = it }, label = { Text("מי מוזמן/ת") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                if (kids.isNotEmpty()) Chips(kids.map { it to it }, invitee) { invitee = it }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Checkbox(checked = alsoBirthday, onCheckedChange = { alsoBirthday = it })
                    Text("להוסיף גם ליום ההולדת השנתי (בתאריך הזה)", fontSize = 14.sp)
                }
                Text(
                    "האירוע ייכנס לשבוע עם התראה. מי שמסיע ואוסף עוד לא נקבע, ולכן ההורים יקבלו התראה.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && invitee.isNotBlank(),
                onClick = {
                    val d = LocalDate.ofEpochDay(date)
                    scope.launch(Dispatchers.IO) {
                        ScheduleActions.addNew(
                            ctx, "יום הולדת של ${name.trim()}", invitee.trim(), FLEX, 0, start, minOf(start + 120, 23 * 60 + 59),
                            place, "", "", date
                        )
                        if (alsoBirthday) {
                            HomeActions.saveBirthday(ctx, Birthday(key = UUID.randomUUID().toString(), name = name.trim(), month = d.monthValue, day = d.dayOfMonth))
                        }
                        withContext(Dispatchers.Main) { toast(ctx, "נוסף לשבוע") }
                    }
                    onDismiss()
                }
            ) { Text("הוספה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
