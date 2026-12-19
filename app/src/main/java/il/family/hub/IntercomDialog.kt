package il.family.hub

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Member
import kotlinx.coroutines.launch

/** Call family members: pick who, pick or type a line, and hold the button to talk (or send without voice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntercomDialog(members: List<Member>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val me = Sync.deviceName(ctx)
    val names = members.map { it.name }.filter { !it.trim().equals(me.trim(), true) }
    var who by remember { mutableStateOf(setOf<String>()) }
    // Empty at first: what is sent is exactly what the person wrote (a chip only fills the box).
    var text by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val recorder = remember { VoiceRecorder(ctx) }
    var hasMic by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasMic = it }

    fun send(withVoice: java.io.File?) {
        if (who.isEmpty()) { status = "בחרו למי לקרוא"; return }
        status = "שולח…"
        val to = who.toList()
        bgScope.launch {
            val result = Intercom.call(ctx, to, text.ifBlank { "🎙 הודעה קולית" }, withVoice)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, result) }
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("📣 קריאה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("למי", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Everyone at once, e.g. "good morning, time to get up".
                    val all = names.isNotEmpty() && who.containsAll(names)
                    FilterChip(selected = all, onClick = { who = if (all) emptySet() else names.toSet() }, label = { Text("👨‍👩‍👧‍👦 כולם") })
                    for (n in names) FilterChip(selected = n in who, onClick = { who = if (n in who) who - n else who + n }, label = { Text(n) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in listOf("בוקר טוב, קמים! ☀️", "בוא/י אליי", "לאכול! 🍽", "תרד/י למטה", "לסלון", "לישון 🌙")) {
                        FilterChip(selected = text == t, onClick = { text = t }, label = { Text(t) })
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, label = { Text("מה לבקש") },
                    placeholder = { Text("כתבו כאן, או בחרו למעלה") },
                    trailingIcon = { if (text.isNotEmpty()) TextButton(onClick = { text = "" }) { Text("✕") } },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(120.dp).clip(CircleShape)
                            .background(if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                            .pointerInput(hasMic, who, text) {
                                detectTapGestures(onPress = {
                                    if (!hasMic) { askMic.launch(Manifest.permission.RECORD_AUDIO); return@detectTapGestures }
                                    if (who.isEmpty()) { status = "בחרו למי לקרוא"; return@detectTapGestures }
                                    recording = recorder.start()
                                    status = if (recording) "מקליט… שחררו כדי לשלוח" else "לא ניתן להקליט"
                                    tryAwaitRelease()
                                    if (recording) {
                                        recording = false
                                        val clip = recorder.stop()
                                        if (clip == null) status = "קצר מדי. מחזיקים את הכפתור בזמן הדיבור" else send(clip)
                                    }
                                })
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (recording) "🔴" else "🎙", fontSize = 44.sp)
                    }
                }
                Text(
                    status.ifBlank { "מחזיקים את העיגול ומדברים (עד 15 שניות). הטלפון שלהם יצלצל כמו שעון מעורר וישמיע את ההודעה." },
                    fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { Button(onClick = { send(null) }) { Text("קריאה בלי קול") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
