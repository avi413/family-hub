package il.family.hub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private fun copy(ctx: Context, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
    toast(ctx, "הועתק")
}

/**
 * Settings: connect Claude (and Claude Duet, or another agent that speaks MCP) to the family. Shows the connector's
 * address and the family code, with the three steps. The agent then acts with this person's own role.
 */
@Composable
fun AgentsCard() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Agents.pull(ctx) }
    val url by Agents.url.collectAsState()
    val role by Access.role.collectAsState()
    if (url.isBlank()) {
        if (role.isAdmin()) SectionCard("סוכני AI", "🤖") {
            Text("אפשר לחבר את קלוד ו-Claude Duet למשפחה. מגדירים פעם אחת: הגדרות ← ניהול המשפחה ← סוכני AI.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val code = Sync.familyCode(ctx).orEmpty()
    SectionCard("חיבור לקלוד ולסוכני AI", "🤖") {
        Text(
            "קלוד (וגם Claude Duet) יוכל לענות ״מה יש לנו מחר?״, להוסיף משימות ואירועים ולשלוח הודעות לצ'אט, עם ההרשאות שלך בלבד. מיקומים וחירום לא נחשפים.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("1. בקלוד: הגדרות ← מחברים ← הוספת מחבר מותאם, ומדביקים את הכתובת:", fontSize = 14.sp)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(url, fontSize = 12.sp, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { copy(ctx, "connector", url) }) { Text("העתקה") }
        }
        Text("2. לוחצים ״התחברות״ ונכנסים עם חשבון הגוגל שלך.", fontSize = 14.sp)
        Text("3. כשמבקשים קוד משפחה, מדביקים:", fontSize = 14.sp)
        if (code.isNotBlank()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(code, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { copy(ctx, "family", code) }) { Text("העתקה") }
        }
        Text("הקוד לבד לא נותן גישה: רק מי שנכנס עם חשבון גוגל של בן משפחה.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Family management (admin): where the connector lives (its address, once, after it is set up on Cloudflare). */
@Composable
fun AgentsAdminCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Agents.pull(ctx) }
    val url by Agents.url.collectAsState()
    var text by remember(url) { mutableStateOf(url) }
    var msg by remember { mutableStateOf("") }
    SectionCard("סוכני AI (מחבר MCP)", "🤖") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "המחבר רץ ב-Cloudflare (חינם). אחרי ההתקנה מדביקים כאן את הכתובת שלו, וכל בן משפחה יראה בהגדרות איך לחבר את קלוד.",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(text, { text = it.trim() }, label = { Text("כתובת המחבר") }, singleLine = true,
                placeholder = { Text("https://family-hub-mcp.….workers.dev/mcp") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { scope.launch { msg = Agents.save(ctx, text) ?: "✓ נשמר" } }) { Text("שמירה") }
            if (msg.isNotBlank()) Text(msg, fontSize = 13.sp)
        }
    }
}
