package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Who is close enough to talk to with no network right now (heard in the last 3 minutes, or connected). */
fun nearNow(now: Long = System.currentTimeMillis()): List<String> =
    (Shout.heard.value.filterValues { now - it < 3 * 60_000L }.keys + Mesh.peers.value.values.map { it.substringAfter('|').trim() })
        .filter { it.isNotBlank() }.distinct()

/** One plain line about the connection: is there internet, and if not, who carries the messages. */
fun linkLine(online: Boolean, near: List<String>) = when {
    online -> "🌐 יש אינטרנט: הכול עובד רגיל"
    near.isNotEmpty() -> "📡 אין אינטרנט: ההודעות עוברות דרך " + near.joinToString(", ")
    else -> "📡 אין אינטרנט ואין עכשיו טלפון קרוב: ההודעות ייצאו כשיהיה"
}

/** Where one of my messages got, in plain words (for the chat bubble). */
fun deliveryLine(acks: Set<String>): String {
    val people = acks.filter { it != "אינטרנט" }
    return when {
        "אינטרנט" in acks && people.isNotEmpty() -> "✓ הגיע לצ'אט ול" + people.joinToString(", ")
        "אינטרנט" in acks -> "✓ הגיע לצ'אט"
        people.isNotEmpty() -> "✓ הגיע ל" + people.joinToString(", ")
        else -> "⏳ עוד לא הגיע לאף טלפון"
    }
}

/**
 * At the top of the chat, only when there is no internet: what happens to messages now, and the three quick
 * updates. The chat itself keeps working (messages go through nearby phones).
 */
@Composable
fun OfflineBar(onFamily: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var online by remember { mutableStateOf(true) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sent by remember { mutableStateOf("") }
    val heard by Shout.heard.collectAsState()
    val peers by Mesh.peers.collectAsState()
    LaunchedEffect(Unit) { while (true) { online = Sos.online(ctx); now = System.currentTimeMillis(); delay(3_000) } }
    if (online) return
    val near = remember(heard, peers, now) { nearNow(now) }
    var open by remember { mutableStateOf(false) }
    // One slim line by default (the chat needs the room); a tap opens the quick buttons.
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1F3A5A)), shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).clickable { open = !open }
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(linkLine(false, near), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
                Text(if (sent.isNotEmpty()) sent else if (open) "▴" else "▾", color = Color.White, fontSize = 13.sp)
            }
            if (open) {
                Text("כותבים כרגיל. מתחת לכל הודעה כתוב לאן היא הגיעה.", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for ((kind, label) in listOf("ok" to "✅ אני בסדר", "help" to "🆘 צריך עזרה", "ask" to "📍 איפה כולם")) {
                        TextButton(onClick = {
                            sent = "✓ נשלח"
                            scope.launch { if (Sos.mode.value == "off") { Sos.autoRun = true; Sos.start(ctx, full = false) }; Sos.send(ctx, kind) }
                        }) { Text(label, color = Color.White, fontSize = 13.sp) }
                    }
                    TextButton(onClick = onFamily) { Text("👨‍👩‍👧 איפה כל אחד", color = Color.White, fontSize = 13.sp) }
                }
            }
        }
    }
}
