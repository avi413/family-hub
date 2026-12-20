package il.family.hub

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings → "יומן גוגל" (this phone's person): connect the Google account's calendar, choose which calendars come
 * into the family schedule (parents) and which calendar gets the family's events that concern this person.
 */
@Composable
fun CalendarCard(parent: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { GCal.load(ctx) }
    val on by GCal.connected.collectAsState()
    val cals by GCal.calendars.collectAsState()
    val imports by GCal.imports.collectAsState()
    val export by GCal.export.collectAsState()
    val status by GCal.status.collectAsState()
    var busy by remember { mutableStateOf(false) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        scope.launch { busy = true; GCal.finish(ctx, r.data); busy = false }
    }
    fun connect() = scope.launch {
        busy = true
        try {
            GCal.connect(ctx)?.let { consent.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            GCal.status.value = "החיבור נכשל: ${e.message}"
        }
        busy = false
    }
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    SectionCard("יומן גוגל", "📅") {
        if (!Account.signedIn()) {
            Text("כדי לחבר יומן, קודם מתחברים עם חשבון גוגל ב״החשבון שלי״.", fontSize = 14.sp, color = hint)
            return@SectionCard
        }
        if (!on) {
            Text(
                (if (parent) "אירועים מהיומן שלכם ייכנסו ללוז המשפחה, והאירועים שלכם ושל הילדים יופיעו ביומן."
                else "האירועים שלך מהאפליקציה יופיעו ביומן גוגל שלך.") + " גוגל ישאל פעם אחת אם לאשר.",
                fontSize = 14.sp, color = hint
            )
            Button(onClick = { connect() }, enabled = !busy) { Text("חיבור יומן גוגל") }
            if (status.isNotBlank()) Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            return@SectionCard
        }
        Text("מחובר: ${Account.email().orEmpty()}", fontSize = 14.sp)
        if (parent && cals.isNotEmpty()) {
            Text("להביא ללוז המשפחה", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("אירוע שבכותרת שלו כתוב שם של בן משפחה ישויך אליו. בלי שם: לבעל היומן.", fontSize = 12.sp, color = hint)
            for (c in cals) Row(
                Modifier.fillMaxWidth().clickable { GCal.setImport(ctx, c.id, c.id !in imports) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = c.id in imports, onCheckedChange = { GCal.setImport(ctx, c.id, it) })
                Text(c.name, fontSize = 14.sp)
            }
        }
        val writable = cals.filter { it.writable }
        if (writable.isNotEmpty()) {
            Text("לכתוב ליומן", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(if (parent) "האירועים שלך ושל הילדים, ל-30 הימים הקרובים, עם מי מסיע." else "האירועים שלך ל-30 הימים הקרובים.", fontSize = 12.sp, color = hint)
            Row(Modifier.fillMaxWidth().clickable { GCal.setExport(ctx, "") }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = export.isBlank(), onClick = { GCal.setExport(ctx, "") })
                Text("לא לכתוב", fontSize = 14.sp)
            }
            for (c in writable) Row(Modifier.fillMaxWidth().clickable { GCal.setExport(ctx, c.id) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = export == c.id, onClick = { GCal.setExport(ctx, c.id) })
                Text(c.name, fontSize = 14.sp)
            }
        }
        val tasks by GCal.tasksOn.collectAsState()
        Row(Modifier.fillMaxWidth().clickable { GCal.setTasks(ctx, !tasks) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = tasks, onCheckedChange = { GCal.setTasks(ctx, it) })
            Column {
                Text("משימות (Google Tasks)", fontSize = 14.sp)
                Text(
                    "משימה עם שעה בכותרת (״זום ב-17״) נכנסת ללוז, אחרת היא משימה באפליקציה. ״בוצע״ עובר לשני הכיוונים.",
                    fontSize = 12.sp, color = hint
                )
            }
        }
        if (status.isNotBlank()) Text(status, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { scope.launch { busy = true; GCal.refreshCalendars(ctx); GCal.sync(ctx, force = true); busy = false } }, enabled = !busy) {
                Text(if (busy) "מסנכרן…" else "לסנכרן עכשיו")
            }
            OutlinedButton(onClick = { connect() }, enabled = !busy) { Text("חיבור מחדש") }
        }
        TextButton(onClick = { GCal.disconnect(ctx) }) { Text("ניתוק היומן מהטלפון הזה") }
        Text("השינויים עוברים בערך כל רבע שעה ובכל פתיחה של האפליקציה. אירועים של יום שלם לא נכנסים ללוז.", fontSize = 11.sp, color = hint)
    }
}
