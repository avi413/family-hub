package il.family.hub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.NotificationAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Member
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ask the app to switch to a tab (from a notification). */
object Nav {
    var tab by mutableStateOf<Int?>(null)
}

private val QUICK = listOf("אני בדרך", "הגעתי", "מי אוסף?", "תאספו אותי", "אאחר קצת")

private fun timeOf(ms: Long): String {
    val d = Date(ms)
    val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) == SimpleDateFormat("yyyyMMdd", Locale.US).format(d)
    return SimpleDateFormat(if (today) "HH:mm" else "dd/MM HH:mm", Locale.US).format(d)
}

@Composable
fun ChatScreen(members: List<Member>) {
    val ctx = LocalContext.current
    val msgs by FamilyChat.messages.collectAsState()
    val me = Sync.deviceName(ctx)
    var text by remember { mutableStateOf("") }
    var remind by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val inFamily = Sync.familyCode(ctx) != null

    LaunchedEffect(msgs.size) {
        if (msgs.isNotEmpty()) list.scrollToItem(msgs.size - 1)
        FamilyChat.markRead(ctx)
    }

    fun send(t: String) {
        val clean = t.trim()
        if (clean.isEmpty()) return
        text = ""
        bgScope.launch {
            val ok = FamilyChat.send(ctx, clean)
            if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, "ההודעה לא נשלחה. בדקו חיבור") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) { ScreenTitle("צ'אט משפחה", "הודעות ותזכורות לכל המשפחה") }
        if (!inFamily) {
            EmptyState("💬", "קודם מחברים את המשפחה", "הגדרות ← חשבון והרשאות")
            return@Column
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (msgs.isEmpty()) item { EmptyState("👋", "עוד אין הודעות", "כתבו משהו, או שלחו תזכורת עם הפעמון") }
            items(msgs, key = { it.id }) { m -> Bubble(m, me) }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (q in QUICK) AssistChip(onClick = { send(q) }, label = { Text(q) })
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, placeholder = { Text("הודעה למשפחה") },
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp), maxLines = 4
            )
            IconButton(onClick = { remind = true }) { Icon(Icons.Rounded.NotificationAdd, contentDescription = "תזכורת לבני משפחה") }
            FilledIconButton(onClick = { send(text) }, enabled = text.isNotBlank()) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "שליחה")
            }
        }
    }

    if (remind) RemindDialog(members, me, text, onDismiss = { remind = false }) { body, to ->
        remind = false
        text = ""
        bgScope.launch {
            val ok = FamilyChat.send(ctx, body, kind = "remind", to = to)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, if (ok) "התזכורת נשלחה" else "התזכורת לא נשלחה. בדקו חיבור") }
        }
    }
}

@Composable
private fun Bubble(m: ChatMsg, me: String) {
    val ctx = LocalContext.current
    if (m.kind == "system") {
        Text(
            m.text + " · " + timeOf(m.at), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
        )
        return
    }
    val mine = m.from.trim().equals(me.trim(), true)
    val remind = m.kind == "remind"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = when {
                remind -> Palette.SoonBg
                mine -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
            border = if (remind) BorderStroke(1.dp, Palette.SoonFg.copy(alpha = 0.4f)) else null,
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                val head = when {
                    remind -> "🔔 תזכורת מ${m.from}" + if (m.to.isEmpty()) " לכולם" else " ל" + m.to.joinToString(", ")
                    !mine -> m.from
                    else -> ""
                }
                if (head.isNotBlank()) Text(head, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (remind) Palette.SoonFg else MaterialTheme.colorScheme.primary)
                Text(m.text, color = if (remind) Palette.SoonFg else MaterialTheme.colorScheme.onSurface)
                if (remind) {
                    val who = m.to.ifEmpty { m.acks.keys.toList() }
                    if (who.isNotEmpty()) Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (w in who) {
                            val st = m.acks[w]
                            Text(
                                "$w: " + when (st) { "done" -> "בוצע ✓"; "seen" -> "ראה/תה"; else -> "עוד לא" },
                                fontSize = 11.sp, color = Palette.SoonFg
                            )
                        }
                    }
                    if (m.forMe(me) && m.acks[me] != "done") Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (m.acks[me] == null) TextButton(onClick = { bgScope.launch { FamilyChat.ack(ctx, m.id, "seen") } }) { Text("ראיתי", color = Palette.SoonFg) }
                        TextButton(onClick = { bgScope.launch { FamilyChat.ack(ctx, m.id, "done") } }) { Text("בוצע ✓", color = Palette.SoonFg, fontWeight = FontWeight.Bold) }
                    }
                }
                Text(timeOf(m.at), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemindDialog(members: List<Member>, me: String, initial: String, onDismiss: () -> Unit, onSend: (String, List<String>) -> Unit) {
    var body by remember { mutableStateOf(initial) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    val names = members.map { it.name }.filter { !it.trim().equals(me.trim(), true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("🔔 תזכורת") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = body, onValueChange = { body = it }, label = { Text("מה צריך לעשות") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, minLines = 2
                )
                Text("למי", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = chosen.isEmpty(), onClick = { chosen = emptySet() }, label = { Text("כולם") })
                    for (n in names) FilterChip(
                        selected = n in chosen,
                        onClick = { chosen = if (n in chosen) chosen - n else chosen + n },
                        label = { Text(n) }
                    )
                }
                Text(
                    "מי שמקבל/ת תזכורת יכול/ה לסמן \"ראיתי\" או \"בוצע\", ותראו את זה כאן. ההתראה מגיעה תוך עד רבע שעה.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { Button(enabled = body.isNotBlank(), onClick = { onSend(body.trim(), chosen.toList()) }) { Text("שליחה") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
