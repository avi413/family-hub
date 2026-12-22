package il.family.hub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Member
import il.family.hub.sched.hm
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/** Ask the app to switch to a tab (from a notification). */
object Nav {
    var tab by mutableStateOf<Int?>(null)
}

private val QUICK = listOf("אני בדרך", "הגעתי", "מי אוסף?", "תאספו אותי", "אאחר קצת")

fun timeOf(ms: Long): String {
    val d = Date(ms)
    val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) == SimpleDateFormat("yyyyMMdd", Locale.US).format(d)
    return SimpleDateFormat(if (today) "HH:mm" else "dd/MM HH:mm", Locale.US).format(d)
}

/** The task's line about who has it and its state, for the chat and the today screen. */
fun taskState(m: ChatMsg): String = when {
    m.done -> "✓ בוצע" + if (m.doneBy.isNotBlank()) " ע\"י ${m.doneBy}" else ""
    m.open -> "✋ מחכה שמישהו ייקח"
    else -> "אצל ${m.owner}"
} + if (m.dueAt > 0 && !m.done) " · עד ${timeOf(m.dueAt)}" else ""

@Composable
fun ChatScreen(members: List<Member>) {
    val ctx = LocalContext.current
    val msgs by FamilyChat.messages.collectAsState()
    val me = Sync.deviceName(ctx)
    var text by remember { mutableStateOf("") }
    // The box keeps its own cursor; a text set by the app (a tagged name, a sent message) puts it at the end.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    LaunchedEffect(text) { if (field.text != text) field = androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length)) }
    var taskFrom by remember { mutableStateOf<String?>(null) }
    var calling by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<ChatMsg?>(null) }
    var editing by remember { mutableStateOf<ChatMsg?>(null) }
    var deleting by remember { mutableStateOf<ChatMsg?>(null) }
    var recording by remember { mutableStateOf(false) }
    var attach by remember { mutableStateOf(false) }
    var sendingPhoto by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<ChatMsg?>(null) }
    val scope = rememberCoroutineScope()
    // A photo: made small on this phone, then sent with whatever is typed as its caption.
    fun sendPhoto(uri: android.net.Uri?) {
        if (uri == null) return
        val caption = text
        text = ""
        sendingPhoto = true
        bgScope.launch {
            val jpeg = Photos.shrink(ctx, uri)
            val ok = jpeg != null && FamilyChat.sendPhoto(ctx, jpeg, caption)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                sendingPhoto = false
                if (!ok) toast(ctx, if (jpeg == null) "לא הצלחתי לקרוא את התמונה" else "התמונה לא נשלחה. צריך אינטרנט")
            }
        }
    }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { sendPhoto(it) }
    var camUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val takePhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { ok -> if (ok) sendPhoto(camUri) }
    val list = rememberLazyListState()
    val inFamily = Sync.familyCode(ctx) != null

    DisposableEffect(Unit) {
        FamilyChat.chatOpen = true
        onDispose { FamilyChat.chatOpen = false }
    }
    // The list is drawn from the bottom (newest first, reversed), so it always opens on the last message.
    val shown = remember(msgs) { msgs.filter { !it.hidden }.asReversed() }
    // A new last message (mine or anyone's) is shown whole, not left half under the input row.
    LaunchedEffect(shown.firstOrNull()?.id) {
        if (shown.isNotEmpty()) list.scrollToItem(0)
        FamilyChat.markRead(ctx)
    }
    // Opening the keyboard keeps the last message in view.
    val imeOpen = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    LaunchedEffect(imeOpen) { if (imeOpen && shown.isNotEmpty() && list.firstVisibleItemIndex <= 1) list.scrollToItem(0) }

    fun send(t: String) {
        val clean = t.trim()
        if (clean.isEmpty()) return
        text = ""
        val extra = replyTo?.let { replyFields(it) } ?: emptyMap()
        replyTo = null
        bgScope.launch {
            val ok = FamilyChat.send(ctx, clean, extra = extra)
            if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, "ההודעה לא נשלחה. בדקו חיבור") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) { ScreenTitle("צ'אט משפחה", "לחיצה ארוכה על הודעה: תגובה, עריכה או משימה · @ לתיוג") }
        OfflineBar(onFamily = { Nav.tab = 99 })
        if (!inFamily) {
            EmptyState("💬", "קודם מחברים את המשפחה", "הגדרות ← החשבון שלי")
            return@Column
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = list, reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (msgs.isEmpty()) item { EmptyState("👋", "עוד אין הודעות", "כתבו משהו, או צרו משימה בכפתור 📌") }
            items(shown, key = { it.id }) { m ->
                Bubble(m, me, onQuote = { id ->
                    val i = shown.indexOfFirst { it.id == id }
                    if (i >= 0) scope.launch { list.animateScrollToItem(i) } else toast(ctx, "ההודעה המקורית כבר לא בצ'אט")
                }) { menuFor = m }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (q in QUICK) AssistChip(onClick = { send(q) }, label = { Text(q) })
        }
        replyTo?.let { r ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text("↩️ תגובה ל${r.from}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(r.text, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                IconButton(onClick = { replyTo = null }) { Text("✖", fontSize = 14.sp) }
            }
        }
        // Typing @ suggests the family's names; a tap completes the name (tagging: the person gets a notification).
        val tag = Regex("(^|\\s)@([^\\s@]*)$").find(text)?.groupValues?.get(2)
        if (tag != null) {
            val names = members.map { it.name }.filter { it.isNotBlank() && !it.trim().equals(me.trim(), true) && it.startsWith(tag, true) }
            if (names.isNotEmpty()) Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (n in names) SuggestionChip(onClick = { text = text.dropLast(tag.length) + n + " " }, label = { Text("@$n") })
            }
        }
        if (sendingPhoto) Text("📷 שולח תמונה…", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp))
        if (recording) VoiceRecordBar { recording = false } else Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = field, onValueChange = { field = it; text = it.text }, placeholder = { Text(if (replyTo != null) "התגובה שלך" else "הודעה · @ לתיוג") },
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp), maxLines = 4,
                trailingIcon = { IconButton(onClick = { attach = true }) { Text("📷", fontSize = 18.sp) } }
            )
            IconButton(onClick = { calling = true }) { Text("📣", fontSize = 20.sp) }
            IconButton(onClick = { taskFrom = text }) { Icon(Icons.Rounded.AddTask, contentDescription = "משימה חדשה") }
            // Empty box: the button records a voice message (as in WhatsApp); with text it sends.
            if (text.isBlank()) FilledIconButton(onClick = { recording = true }) { Text("🎤", fontSize = 18.sp) }
            else FilledIconButton(onClick = { send(text) }) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "שליחה")
            }
        }
    }

    if (attach) AlertDialog(
        onDismissRequest = { attach = false },
        title = { Text("לשלוח תמונה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    attach = false
                    val dir = java.io.File(ctx.cacheDir, "scan").also { it.mkdirs() }
                    camUri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(dir, "chat_${System.currentTimeMillis()}.jpg"))
                    takePhoto.launch(camUri!!)
                }) { Text("📷 לצלם עכשיו") }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    attach = false
                    pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("🖼 מהגלריה") }
                if (text.isNotBlank()) Text("מה שכתבת יישלח מתחת לתמונה.", fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { attach = false }) { Text("ביטול") } }
    )
    if (calling) IntercomDialog(members) { calling = false }
    menuFor?.let { m ->
        val mine = FamilyChat.isMine(ctx, m)
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(m.text.take(60), maxLines = 2) },
            text = {
                Column {
                    // Reactions first: the most common thing to do with a message.
                    val myReaction = m.reactions[Sync.deviceName(ctx)]
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        for (e in REACTIONS) Text(
                            e, fontSize = 26.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(if (e == myReaction) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { menuFor = null; bgScope.launch { FamilyChat.react(ctx, m, e) } }.padding(6.dp)
                        )
                    }
                    if (m.kind == "msg" || m.kind == "task") TextButton(onClick = { replyTo = m; menuFor = null }) { Text("↩️ תגובה") }
                    if (mine && !m.isVoice && (m.kind == "msg" || m.kind == "task")) TextButton(onClick = { editing = m; menuFor = null }) { Text("✏️ עריכה") }
                    if (!m.isTask && !m.isVoice) TextButton(onClick = { taskFrom = m.text; menuFor = null }) { Text("📌 להפוך למשימה") }
                    if (!m.isVoice) TextButton(onClick = {
                        (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("msg", m.text))
                        menuFor = null
                    }) { Text("📋 העתקה") }
                    if (mine) TextButton(onClick = { deleting = m; menuFor = null }) { Text("🗑 מחיקה", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text("סגירה") } }
        )
    }
    editing?.let { m ->
        var t by remember(m.id) { mutableStateOf(m.text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (m.isTask) "עריכת משימה" else "עריכת הודעה") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth(), maxLines = 6)
                    Text("כולם יראו ״נערך״ ליד ההודעה.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Button(enabled = t.isNotBlank() && t.trim() != m.text.trim(), onClick = {
                    val id = m.id; val nt = t
                    editing = null
                    bgScope.launch {
                        val ok = FamilyChat.edit(ctx, id, nt)
                        if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, "העריכה לא נשמרה. אולי צריך לפרסם את כללי האבטחה החדשים") }
                    }
                }) { Text("שמירה") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("ביטול") } }
        )
    }
    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("למחוק את ההודעה?") },
            text = { Text("היא תימחק אצל כל בני המשפחה.") },
            confirmButton = {
                Button(onClick = {
                    val id = m.id
                    deleting = null
                    bgScope.launch {
                        val ok = FamilyChat.delete(ctx, id)
                        if (!ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, "המחיקה נכשלה. בדקו חיבור") }
                    }
                }) { Text("מחיקה") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("ביטול") } }
        )
    }
    taskFrom?.let { initial ->
        TaskDialog(members, me, initial, onDismiss = { taskFrom = null }) { body, to, due, place, notes ->
            taskFrom = null
            text = ""
            bgScope.launch {
                val ok = FamilyChat.send(ctx, body, kind = "task", to = to, dueAt = due, extra = taskExtra(place, notes))
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { toast(ctx, if (ok) "המשימה נשלחה" else "המשימה לא נשלחה. בדקו חיבור") }
            }
        }
    }
}

/** The text with every @name in bold and color. */
private fun withMentions(text: String, color: Color): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        var at = 0
        for (r in Regex("(^|\\s)(@[^\\s@.,!?:;]+)").findAll(text)) {
            val g = r.groups[2] ?: continue
            append(text.substring(at, g.range.first))
            withStyle(androidx.compose.ui.text.SpanStyle(color = color, fontWeight = FontWeight.Bold)) { append(g.value) }
            at = g.range.last + 1
        }
        append(text.substring(at))
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: ChatMsg, me: String, onQuote: (String) -> Unit = {}, onMakeTask: () -> Unit) {
    val ctx = LocalContext.current
    if (m.kind == "call") {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "📣 ${m.from} קרא/ה ל" + m.to.joinToString(", ") + ": " + m.text + " · " + timeOf(m.at),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.SoonFg, textAlign = TextAlign.Center
            )
            // The call's recording can be heard again later.
            if (m.voiceId.isNotBlank()) Box(Modifier.widthIn(max = 280.dp)) { VoiceRow(m.voiceId, 0, Palette.SoonFg) }
        }
        return
    }
    if (m.kind == "system") {
        Text(
            m.text + " · " + timeOf(m.at), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
        )
        return
    }
    val mine = m.from.trim().equals(me.trim(), true)
    val task = m.isTask
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
      // Reactions sit on the bubble's lower edge, as in WhatsApp (room is left under the bubble for them).
      Box(Modifier.padding(bottom = if (m.reactions.isNotEmpty()) 16.dp else 0.dp)) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = when {
                task && m.done -> MaterialTheme.colorScheme.tertiaryContainer
                task -> Palette.SoonBg
                mine -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
            border = if (task && !m.done) BorderStroke(1.dp, Palette.SoonFg.copy(alpha = 0.4f)) else null,
            modifier = Modifier.widthIn(max = 300.dp).combinedClickable(onClick = {}, onLongClick = onMakeTask)
        ) {
            val fg = when {
                task && m.done -> MaterialTheme.colorScheme.onTertiaryContainer
                task -> Palette.SoonFg
                else -> MaterialTheme.colorScheme.onSurface
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                val head = when {
                    task -> "📌 משימה מ${m.from}" + if (m.to.isNotEmpty()) " ל" + m.to.joinToString(", ") else ""
                    !mine -> m.from
                    else -> ""
                }
                if (head.isNotBlank()) Text(head, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (task) fg else MaterialTheme.colorScheme.primary)
                // A reply: the answered message as a small quote; a tap jumps to it.
                if (m.replyTo.isNotBlank()) Row(
                    Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).clickable { onQuote(m.replyTo) }
                ) {
                    Box(Modifier.width(3.dp).height(36.dp).background(MaterialTheme.colorScheme.primary))
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) {
                        Text(m.replyFrom, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                        Text(m.replyText, fontSize = 12.sp, color = fg.copy(alpha = 0.8f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                if (m.photoId.isNotBlank()) {
                    PhotoView(m.photoId)
                    if (m.text != "📷 תמונה") Text(m.text, color = fg, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                }
                else if (m.isVoice) {
                    // An emergency recording: who said it (it may have been uploaded by another phone).
                    if (m.sos != null) Text(m.text, fontSize = 12.sp, color = fg)
                    VoiceRow(m.voiceId, m.voiceSec, MaterialTheme.colorScheme.primary)
                }
                else Text(withMentions(m.text, MaterialTheme.colorScheme.primary), color = fg, fontSize = if (task) 16.sp else 15.sp, fontWeight = if (task) FontWeight.SemiBold else FontWeight.Normal)
                if (task) {
                    if (m.kind == "remind") {
                        val who = m.to.ifEmpty { m.acks.keys.toList() }
                        if (who.isNotEmpty()) Text(who.joinToString(" · ") { w -> "$w: " + when (m.acks[w]) { "done" -> "בוצע ✓"; "seen" -> "ראה/תה"; else -> "עוד לא" } }, fontSize = 11.sp, color = fg)
                    } else Text(taskState(m), fontSize = 12.sp, color = fg)
                    if (!m.done) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (m.open) TextButton(onClick = { bgScope.launch { FamilyChat.claim(ctx, m.id) } }) { Text("✋ אני לוקח", color = fg, fontWeight = FontWeight.Bold) }
                        if (m.kind == "task" && (m.mine(me) || m.open || mine)) TextButton(onClick = { bgScope.launch { FamilyChat.done(ctx, m.id) } }) { Text("✓ בוצע", color = fg) }
                        if (m.kind == "remind" && m.forMe(me)) TextButton(onClick = { bgScope.launch { FamilyChat.ack(ctx, m.id, "done") } }) { Text("✓ בוצע", color = fg) }
                    }
                }
                val acks by Sos.acks.collectAsState()
                Text((if (m.via == "agent") "🤖 דרך סוכן AI · " else if (m.via == "mesh") (if (mine) "📡 בלי קליטה · " + deliveryLine(acks[m.id].orEmpty()) + " · " else "📡 נשלח בלי קליטה · ") else "") + timeOf(m.at) + if (m.editedAt > 0) " · נערך" else "", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ReactionsBadge(m, Modifier.align(Alignment.BottomStart).offset(x = 10.dp, y = 12.dp))
      }
    }
}

val REACTIONS = listOf("❤️", "👍", "😂", "😮", "🙏", "✅")

/** "❤️ 2 👍" in a small pill on the bubble's edge; a tap says who reacted. */
@Composable
private fun ReactionsBadge(m: ChatMsg, modifier: Modifier) {
    if (m.reactions.isEmpty()) return
    val ctx = LocalContext.current
    val groups = m.reactions.entries.groupBy({ it.value }, { it.key }).entries.sortedByDescending { it.value.size }
    Surface(
        shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.background),
        modifier = modifier.clickable { toast(ctx, groups.joinToString(" · ") { (e, who) -> e + " " + who.joinToString(", ") }) }
    ) {
        Text(
            groups.joinToString(" ") { (e, who) -> if (who.size > 1) "$e${who.size}" else e },
            fontSize = 14.sp, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

/** The optional place and notes of a new task, as extra fields of its chat doc. */
fun taskExtra(place: String, notes: String): Map<String, Any> =
    buildMap { if (place.isNotBlank()) put("place", place.trim().take(200)); if (notes.isNotBlank()) put("notes", notes.trim().take(1500)) }

/** Create a task: what, for whom (specific people, or whoever takes it first), and by when. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskDialog(members: List<Member>, me: String, initial: String, onDismiss: () -> Unit, onSend: (String, List<String>, Long, String, String) -> Unit) {
    val ctx = LocalContext.current
    var place by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    var body by remember { mutableStateOf(initial) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var dueMin by remember { mutableStateOf<Int?>(null) }
    val names = members.map { it.name }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("📌 משימה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = body, onValueChange = { body = it }, label = { Text("מה צריך לעשות") },
                    placeholder = { Text("להוציא את הכלב") },
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, minLines = 2
                )
                Text("מי", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = chosen.isEmpty(), onClick = { chosen = emptySet() }, label = { Text("✋ מי שלוקח ראשון") })
                    for (n in names) FilterChip(
                        selected = n in chosen,
                        onClick = { chosen = if (n in chosen) chosen - n else chosen + n },
                        label = { Text(if (n.trim().equals(me.trim(), true)) "$n (אני)" else n) }
                    )
                }
                Text("עד מתי", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = dueMin == null, onClick = { dueMin = null }, label = { Text("בלי שעה") })
                    for ((label, min) in listOf("בצהריים" to 13 * 60, "אחה\"צ" to 16 * 60, "בערב" to 19 * 60)) {
                        FilterChip(selected = dueMin == min, onClick = { dueMin = min }, label = { Text(label) })
                    }
                    FilterChip(
                        selected = dueMin != null && dueMin !in listOf(13 * 60, 16 * 60, 19 * 60),
                        onClick = { pickTime(ctx, dueMin ?: (LocalTime.now().hour + 1) * 60) { dueMin = it } },
                        label = { Text(dueMin?.takeIf { it !in listOf(13 * 60, 16 * 60, 19 * 60) }?.let { "בשעה ${hm(it)}" } ?: "שעה אחרת…") }
                    )
                }
                if (!more) TextButton(onClick = { more = true }, contentPadding = PaddingValues(0.dp)) { Text("➕ מיקום, הערות וקישורים") }
                else {
                    OutlinedTextField(
                        value = place, onValueChange = { place = it.take(200) }, label = { Text("📍 מיקום (כתובת, לניווט)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                    )
                    OutlinedTextField(
                        value = notes, onValueChange = { notes = it.take(1500) }, label = { Text("📝 הערות, קישור לזום או לאתר") },
                        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, minLines = 2, maxLines = 6
                    )
                }
                Text(
                    if (chosen.isEmpty()) "כולם יקבלו התראה, ומי שלוחץ \"אני לוקח\" מקבל את המשימה." else "רק מי שבחרתם יקבל התראה. כולם יראו בצ'אט מתי זה בוצע.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(enabled = body.isNotBlank(), onClick = {
                val due = dueMin?.let { m ->
                    val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
                    val day = LocalDate.now().plusDays(if (m <= nowMin) 1 else 0)
                    day.atTime(m / 60, m % 60).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                } ?: 0L
                onSend(body.trim(), chosen.toList(), due, place.trim(), notes.trim())
            }) { Text("שליחה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
