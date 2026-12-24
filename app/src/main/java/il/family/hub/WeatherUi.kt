package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.sched.DayBoard
import il.family.hub.sched.Tip
import il.family.hub.sched.deg
import il.family.hub.sched.rainText
import il.family.hub.sched.tips
import il.family.hub.sched.wxDayLine
import il.family.hub.sched.wxIcon
import il.family.hub.sched.wxText
import kotlinx.coroutines.launch

/**
 * "היום": the weather for the chosen day and up to three suggestions that come from the family's own schedule.
 * Each suggestion says what it is based on and can be closed (it comes back only for another day).
 */
@Composable
fun WeatherBlock(board: DayBoard, offset: Int, nowMin: Int, canEdit: Boolean, maxTips: Int = 3) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { WeatherRepo.refresh(ctx) }
    val wx by WeatherRepo.wx.collectAsState()
    val place by WeatherRepo.place.collectAsState()
    val hidden by WeatherRepo.hidden.collectAsState()
    var pick by remember { mutableStateOf(false) }
    if (pick) PlaceDialog { pick = false }
    val w = wx
    if (w == null) {
        if (place == null && canEdit) OutlinedButton(onClick = { pick = true }, modifier = Modifier.fillMaxWidth()) {
            Text("🌤 להוסיף מזג אוויר והמלצות לפי הלוז")
        }
        return
    }
    val all = remember(w, board, offset, nowMin / 15) { tips(board, w, if (offset == 0) nowMin else -1) }
    val shown = all.filter { it.key !in hidden }.take(maxTips)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (offset == 0) {
                Text(wxIcon(w.nowCode), fontSize = 26.sp)
                Spacer(Modifier.width(6.dp))
                Text(deg(w.nowTemp), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                if (offset == 0) Text(wxText(w.nowCode), fontSize = 14.sp)
                wxDayLine(w, board.day)?.let {
                    Text((if (offset == 0) "היום " else "") + it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                w.place, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(enabled = canEdit) { pick = true }.padding(4.dp)
            )
        }
        for (t in shown) TipCard(t) { WeatherRepo.hide(ctx, t.key) }
    }
}

@Composable
private fun TipCard(t: Tip, onHide: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t.icon, fontSize = 22.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.text, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(t.why, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f))
            }
            IconButton(onClick = onHide) { Icon(Icons.Rounded.Close, contentDescription = "הסתרה להיום", modifier = Modifier.size(18.dp)) }
        }
    }
}

/** Picks the family's town (a parent; saved for the whole family). */
@Composable
fun PlaceDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<WeatherRepo.Place>>(emptyList()) }
    fun search() {
        if (q.trim().length < 2) return
        busy = true; msg = ""
        scope.launch {
            found = try { WeatherRepo.search(q) } catch (_: Exception) { msg = "אין חיבור לאינטרנט"; emptyList() }
            if (found.isEmpty() && msg.isEmpty()) msg = "לא נמצא. נסו שם אחר (למשל בעברית או באנגלית)"
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🌤 העיר של המשפחה") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("לפיה מגיעים מזג האוויר וההמלצות לכל בני המשפחה ולמסך בטלוויזיה. לא נשמר מיקום מדויק.", fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(q, { q = it }, label = { Text("שם העיר") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { search() }, enabled = !busy && q.trim().length >= 2) { Text("חיפוש") }
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                for (pl in found) Column(
                    Modifier.fillMaxWidth().clickable(enabled = !busy) {
                        busy = true
                        scope.launch {
                            val err = WeatherRepo.setPlace(ctx, pl)
                            busy = false
                            if (err == null) onDismiss() else msg = err
                        }
                    }.padding(vertical = 8.dp)
                ) {
                    Text(pl.name, fontWeight = FontWeight.SemiBold)
                    if (pl.area.isNotBlank()) Text(pl.area, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(WeatherRepo.CREDIT, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
    )
}

/** Settings: the family's town for the weather. */
@Composable
fun WeatherCard(canEdit: Boolean) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { WeatherRepo.load(ctx) }
    val place by WeatherRepo.place.collectAsState()
    val wx by WeatherRepo.wx.collectAsState()
    var pick by remember { mutableStateOf(false) }
    SectionCard("מזג אוויר והמלצות", "🌤") {
        Text(
            "מזג האוויר לפי שעות הפעילויות וההסעות: מתי צריך מעיל, מטרייה, מים או קרם הגנה. מופיע במסך ״היום״ ובטלוויזיה.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "מזג האוויר לפי המיקום של הטלפון (אם אישרתם מיקום), אחרת לפי כתובת הבית, ואם אין אז לפי העיר שנבחרה.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            wx?.let { "עכשיו ב${it.place}: ${deg(it.nowTemp)} ${rainText(it.dayOf(java.time.LocalDate.now().toEpochDay())?.rain ?: 0)}" }
                ?: place?.let { p -> "עיר (גיבוי): ${p.name}" } ?: "אין עדיין מיקום. הוסיפו כתובת בית, או בחרו עיר",
            fontSize = 14.sp
        )
        if (canEdit) OutlinedButton(onClick = { pick = true }) { Text(if (place == null) "בחירת עיר (גיבוי)" else "שינוי עיר (גיבוי)") }
        Text(WeatherRepo.CREDIT, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (pick) PlaceDialog { pick = false }
}

/** "היום": the AI-written summary of today, clearly labelled, can be hidden for the day. */
@Composable
fun BriefBlock() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Brief.pull(ctx) }
    val b by Brief.today.collectAsState()
    val prefs = remember { ctx.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE) }
    var hiddenDay by remember { mutableStateOf(prefs.getLong("brief_hidden", -1)) }
    val t = b ?: return
    if (t.day != java.time.LocalDate.now().toEpochDay() || hiddenDay == t.day) return
    Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
            Text("✨", fontSize = 20.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(t.text, fontSize = 15.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text("סיכום שכתב AI מהלוז ומזג האוויר", fontSize = 11.sp, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f))
            }
            IconButton(onClick = { prefs.edit().putLong("brief_hidden", t.day).apply(); hiddenDay = t.day }) {
                Icon(Icons.Rounded.Close, contentDescription = "הסתרה להיום", modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** Settings (admin): turn the morning summary on, with what it sends. */
@Composable
fun BriefCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Brief.on(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val b by Brief.today.collectAsState()
    SectionCard("סיכום בוקר שכותב AI", "✨") {
        Text(
            "כל בוקר נכתבות 2-3 שורות על היום: מה דורש תשומת לב ומה התוכנית. מופיע במסך ״היום״ ובטלוויזיה.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "נשלח ל-Gemini של Google פעם ביום: שמות פרטיים, שעות, שמות פעילויות ומזג האוויר. בלי כתובות, קודים או טלפונים. כל שעה בסיכום נבדקת מול הלוז.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("הפעלה", modifier = Modifier.weight(1f))
            androidx.compose.material3.Switch(on, { on = it; Brief.setOn(ctx, it) })
        }
        if (on) OutlinedButton(enabled = !busy, onClick = {
            busy = true; msg = ""
            scope.launch {
                msg = Brief.generate(ctx, force = true) ?: "✓ נכתב"
                busy = false
            }
        }) { Text(if (busy) "כותב…" else "לכתוב עכשיו") }
        if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp)
        b?.let { Text("היום: ${it.text}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
