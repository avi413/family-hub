package il.family.hub

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import il.family.hub.sched.hasMore
import il.family.hub.sched.taskLinks
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Small marks for the task card: there is a place, notes or a link behind it. */
fun taskMarks(t: ChatMsg): String = buildString {
    if (t.place.isNotBlank()) append(" 📍")
    if (t.notes.isNotBlank()) append(" 📝")
    if (taskLinks(t.text, t.notes).isNotEmpty()) append(" 🔗")
}

/** True when the card has something more to show than its title. */
fun taskHasMore(t: ChatMsg) = hasMore(t.text, t.place, t.notes) || t.text.length > 60

private fun openUrl(ctx: Context, url: String) {
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { toast(ctx, "אין אפליקציה שפותחת את הקישור") }
}

/** Everything about one task: the full text, notes, place (navigate), links (zoom, sites) and what can be done with it. */
@Composable
fun TaskDetailDialog(t: ChatMsg, me: String, parent: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val links = taskLinks(t.text, t.notes)
    val fmt = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(fmt)
    val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
    val writer = t.fromUid.isNotBlank() && t.fromUid == uid
    var confirmDelete by remember { mutableStateOf(false) }
    val canDone = !t.done && !t.open && (parent || t.mine(me) || t.from.trim().equals(me.trim(), true))
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("📌 משימה") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectionContainer { Text(t.text, fontWeight = FontWeight.Bold, fontSize = 17.sp) }
                if (t.notes.isNotBlank()) SelectionContainer { Text(t.notes, fontSize = 15.sp) }
                Text(
                    listOfNotNull(
                        taskState(t),
                        "נוצרה ע\"י ${t.from}" + (if (t.via == "agent") " 🤖" else "") + " · ${at(t.at)}",
                        "נערכה ${at(t.editedAt)}".takeIf { t.editedAt > 0 }
                    ).joinToString("\n"),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (t.place.isNotBlank()) {
                    Text("📍 ${t.place}", fontSize = 15.sp)
                    FilledTonalButton(onClick = { navigateTo(ctx, t.place) }, modifier = Modifier.fillMaxWidth()) { Text("🧭 ניווט") }
                }
                for (l in links) OutlinedButton(onClick = { openUrl(ctx, l.url) }, modifier = Modifier.fillMaxWidth()) { Text(l.label) }
                if (t.place.isBlank() && t.notes.isBlank() && links.isEmpty()) {
                    Text("אין מיקום או הערות למשימה הזו.", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                }
                if (confirmDelete) {
                    Text("למחוק את המשימה לכולם?", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    Button(onClick = {
                        val id = t.id
                        onDismiss()
                        bgScope.launch {
                            val ok = FamilyChat.delete(ctx, id)
                            if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, "המחיקה נכשלה. בדקו חיבור") }
                        }
                    }) { Text("כן, למחוק") }
                } else if (writer || parent) {
                    TextButton(onClick = { confirmDelete = true }) { Text("🗑 מחיקת המשימה", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            when {
                t.open -> Button(onClick = { bgScope.launch { FamilyChat.claim(ctx, t.id) }; onDismiss() }) { Text("אני לוקח") }
                canDone -> Button(onClick = { bgScope.launch { FamilyChat.done(ctx, t.id) }; onDismiss() }) { Text("✓ בוצע") }
                else -> TextButton(onClick = onDismiss) { Text("סגירה") }
            }
        },
        dismissButton = { if (t.open || canDone) TextButton(onClick = onDismiss) { Text("סגירה") } }
    )
}
