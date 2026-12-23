package il.family.hub

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import il.family.hub.data.Member
import il.family.hub.sched.NEAR_IN
import il.family.hub.sched.NEAR_OUT
import il.family.hub.sched.TaskCat
import il.family.hub.sched.dayLabel
import il.family.hub.sched.hm
import il.family.hub.sched.taskCat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** A document attached to a task: kept in voice/{id} like photos and recordings (one Firestore document, ≤ 700 KB). */
object TaskFiles {
    class Picked(val name: String, val mime: String, val bytes: ByteArray)

    /** Only documents people read: nothing that runs or installs. */
    val TYPES = arrayOf(
        "application/pdf", "image/*", "text/plain", "text/csv", "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    )
    private fun allowed(mime: String) = mime.startsWith("image/") || mime in TYPES

    /** The chosen file, or an error line. */
    fun read(ctx: Context, uri: Uri): Pair<Picked?, String?> = try {
        val r = ctx.contentResolver
        val mime = r.getType(uri) ?: "application/octet-stream"
        val name = r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "קובץ"
        val max = Voice.MAX_BYTES.toInt()
        val bytes = r.openInputStream(uri)?.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            while (out.size() <= max) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            out.toByteArray()
        }
        when {
            !allowed(mime) -> null to "אפשר לצרף PDF, תמונה או מסמך"
            bytes == null || bytes.isEmpty() -> null to "לא הצלחתי לקרוא את הקובץ"
            bytes.size > max -> null to "הקובץ גדול מדי (עד 700KB). אפשר להדביק קישור אליו בהערות"
            else -> Picked(name.take(80), mime, bytes) to null
        }
    } catch (_: Exception) { null to "לא הצלחתי לקרוא את הקובץ" }

    /** Downloads the file once and opens it in the phone's app for it. Returns an error line, or null. */
    suspend fun open(ctx: Context, id: String, name: String, mime: String): String? {
        if (!allowed(mime)) return "סוג הקובץ לא נתמך"
        val safe = name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trimStart('.').ifBlank { "file" }
        val f = withContext(Dispatchers.IO) {
            try {
                val dir = File(ctx.cacheDir, "scan/" + id.filter { it.isLetterOrDigit() }).also { it.mkdirs() }
                val f = File(dir, safe)
                if (f.length() == 0L) {
                    val fam = Sync.familyRef(ctx) ?: return@withContext null
                    val data = Photos.blob(fam, id) ?: return@withContext null
                    f.writeBytes(data)
                }
                f
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        } ?: return "הקובץ לא נטען. בדקו חיבור"
        return try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        } catch (_: Exception) { "אין בטלפון אפליקציה שפותחת את הקובץ" }
    }
}

/** One line inside a group of the form: a coloured icon, a title, and what was chosen. */
@Composable
private fun FormRow(icon: ImageVector, color: Color, title: String, value: String, onClear: (() -> Unit)?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconTile(icon, color, 32.dp)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (value.isNotBlank()) Text(value, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onClear != null) IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, contentDescription = "הסרת $title") }
    }
}

@Composable
private fun Line() = HorizontalDivider(Modifier.padding(start = 58.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

@Composable
private fun PlainField(value: String, onChange: (String) -> Unit, hint: String, minLines: Int, big: Boolean = false) = TextField(
    value = value, onValueChange = onChange, placeholder = { Text(hint) }, minLines = minLines, maxLines = 8, modifier = Modifier.fillMaxWidth(),
    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = if (big) 18.sp else 16.sp, fontWeight = if (big) FontWeight.SemiBold else FontWeight.Normal),
    colors = TextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
    )
)

/**
 * A new one-time task on a screen of its own: what first, then who, when, where and attachments, each optional. The place
 * can be a saved one (which can also remind when arriving or leaving) or any address typed by hand (navigation only).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskForm(members: List<Member>, me: String, initial: String, onDismiss: () -> Unit, onSent: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val canEdit = Access.role.collectAsState().value.canEdit()
    var body by remember { mutableStateOf(initial) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var day by remember { mutableStateOf<Long?>(null) }
    var min by remember { mutableStateOf<Int?>(null) }
    var cat by remember { mutableStateOf("") }
    var place by remember { mutableStateOf("") }
    var near by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var file by remember { mutableStateOf<TaskFiles.Picked?>(null) }
    var voice by remember { mutableStateOf<Pair<File, Int>?>(null) }
    var recording by remember { mutableStateOf(false) }
    var recMs by remember { mutableLongStateOf(0L) }
    var newPlace by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val today = LocalDate.now().toEpochDay()
    val book by Places.book.collectAsState()
    val home by Routes.home.collectAsState()
    LaunchedEffect(Unit) { Places.load(ctx); Routes.load(ctx); Nearby.load(ctx); Places.pullIfOld(ctx) }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) scope.launch { photo = withContext(Dispatchers.IO) { Photos.shrink(ctx, u) }; if (photo == null) toast(ctx, "לא הצלחתי לקרוא את התמונה") }
    }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = camUri
        if (ok && u != null) scope.launch { photo = withContext(Dispatchers.IO) { Photos.shrink(ctx, u) } }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) scope.launch {
            val (f, err) = withContext(Dispatchers.IO) { TaskFiles.read(ctx, u) }
            if (f != null) file = f
            if (err != null) toast(ctx, err)
        }
    }
    val rec = remember { VoiceRecorder(ctx, Voice.MAX_MS, Voice.BIT_RATE) }
    fun stopRec() {
        val sec = ((rec.elapsed().coerceAtMost(Voice.MAX_MS.toLong()) + 500) / 1000).toInt().coerceAtLeast(1)
        recording = false
        val f = rec.stop()
        if (f == null) toast(ctx, "קצר מדי. מקליטים לפחות שנייה") else voice = f to sec
    }
    fun startRec() { Voice.stop(); if (rec.start()) recording = true else toast(ctx, "המיקרופון תפוס או לא זמין") }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startRec() }
    LaunchedEffect(recording) { while (recording) { recMs = rec.elapsed(); if (recMs >= Voice.MAX_MS) { stopRec(); break }; delay(250) } }
    DisposableEffect(Unit) { onDispose { rec.cancel() } }

    fun send() {
        if (recording) stopRec()
        val dueDay = day ?: if (min != null) today else null
        // A day without an hour is due in the evening of that day.
        val due = dueDay?.let { LocalDate.ofEpochDay(it).atTime((min ?: (20 * 60)) / 60, (min ?: 0) % 60).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() } ?: 0L
        sending = true
        scope.launch {
            val extra = HashMap<String, Any>()
            if (place.isNotBlank()) extra["place"] = place.trim().take(200)
            if (near.isNotBlank() && Nearby.spot(ctx, place) != null) extra["near"] = near
            if (notes.isNotBlank()) extra["notes"] = notes.trim().take(1500)
            if (cat.isNotBlank()) extra["cat"] = cat
            var ok = true
            photo?.let { p ->
                val id = FamilyChat.upload(ctx, p, "image/jpeg")
                if (id == null) ok = false else { withContext(Dispatchers.IO) { Photos.cached(ctx, id).writeBytes(p) }; extra["photoId"] = id }
            }
            if (ok) voice?.let { (f, sec) ->
                val id = FamilyChat.upload(ctx, withContext(Dispatchers.IO) { f.readBytes() }, "audio/mp4")
                if (id == null) ok = false
                else { withContext(Dispatchers.IO) { f.copyTo(Voice.cached(ctx, id), overwrite = true) }; extra["voiceId"] = id; extra["voiceSec"] = sec }
            }
            if (ok) file?.let { f ->
                val id = FamilyChat.upload(ctx, f.bytes, f.mime)
                if (id == null) ok = false else { extra["fileId"] = id; extra["fileName"] = f.name; extra["fileMime"] = f.mime }
            }
            if (!ok) { sending = false; toast(ctx, "הקבצים לא נשלחו. בדקו חיבור ונסו שוב"); return@launch }
            if (FamilyChat.send(ctx, body.trim(), kind = "task", to = chosen.toList(), dueAt = due, extra = extra)) {
                toast(ctx, "המשימה נשלחה")
                onSent(); onDismiss()
            } else { sending = false; toast(ctx, "המשימה לא נשלחה. בדקו חיבור") }
        }
    }

    Dialog(onDismissRequest = { if (!sending) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !sending, onClick = onDismiss) { Text("ביטול") }
                    Text("משימה חדשה", fontWeight = FontWeight.Bold, fontSize = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                    Button(enabled = body.isNotBlank() && !sending, onClick = { send() }) { Text(if (sending) "שולח…" else "שליחה") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlatCard { PlainField(body, { body = it.take(1000) }, "מה צריך לעשות?", 2, big = true) }
                    val guess = taskCat("", body)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (c in TaskCat.entries) {
                            val on = if (cat.isBlank()) body.isNotBlank() && c == guess else cat == c.id
                            FilterChip(selected = on, onClick = { cat = if (cat == c.id) "" else c.id }, label = { Text(c.label) }, leadingIcon = { CatTile(c, 24.dp) })
                        }
                    }

                    GroupLabel("מי עושה")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = chosen.isEmpty(), onClick = { chosen = emptySet() }, label = { Text("מי שלוקח ראשון") })
                        for (n in members.map { it.name }) FilterChip(
                            selected = n in chosen, onClick = { chosen = if (n in chosen) chosen - n else chosen + n },
                            label = { Text(if (n.trim().equals(me.trim(), true)) "$n (אני)" else n) }
                        )
                    }

                    GroupLabel("עד מתי")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = day == null && min == null, onClick = { day = null; min = null }, label = { Text("בלי תאריך") })
                        FilterChip(selected = day == today || (day == null && min != null), onClick = { day = today }, label = { Text("היום") })
                        FilterChip(selected = day == today + 1, onClick = { day = today + 1 }, label = { Text("מחר") })
                        val other = day != null && day!! > today + 1
                        FilterChip(selected = other, onClick = { pickDate(ctx, day ?: (today + 2)) { day = maxOf(it, today) } }, label = { Text(if (other) dayLabel(day!!) else "תאריך…") })
                        FilterChip(selected = min != null, onClick = { pickTime(ctx, min ?: ((LocalTime.now().hour + 1) % 24 * 60)) { min = it } }, label = { Text(min?.let { "בשעה ${hm(it)}" } ?: "שעה…") })
                    }

                    GroupLabel("איפה")
                    FlatCard {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            val spots = buildList { if (home != null && book.find(Nearby.HOME) == null) add(Nearby.HOME); addAll(book.spots.map { it.name }) }
                            if (spots.isNotEmpty() || canEdit) FlowRow(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (s in spots.take(12)) FilterChip(selected = place == s, onClick = { place = if (place == s) "" else s; if (place.isBlank()) near = "" }, label = { Text(s) })
                                if (canEdit) FilterChip(selected = false, onClick = { newPlace = true }, label = { Text("מקום חדש…") })
                            }
                            PlainField(place, { place = it.take(200) }, "או כתובת אחרת", 1)
                            if (Nearby.spot(ctx, place) != null) Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("להזכיר", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Segments(listOf("בלי", "כשמגיעים", "כשיוצאים"), when (near) { NEAR_IN -> 1; NEAR_OUT -> 2; else -> 0 }) { near = listOf("", NEAR_IN, NEAR_OUT)[it] }
                            }
                        }
                    }
                    if (near.isNotBlank() && Nearby.spot(ctx, place) != null) {
                        val wasReady = remember { Nearby.on.value && Nearby.ready(ctx) }
                        if (!wasReady) NearbyCard()
                        Text("מזכיר למי שהמשימה אצלו, בטלפון שבו הופעלו תזכורות לפי מקום.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
                    }

                    GroupLabel("פרטים וקבצים")
                    FlatCard {
                        Column {
                            PlainField(notes, { notes = it.take(1500) }, "הערות, קישור לזום או לאתר", 2)
                            photo?.let { p ->
                                val img = remember(p) { try { android.graphics.BitmapFactory.decodeByteArray(p, 0, p.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap() } catch (_: Exception) { null } }
                                if (img != null) Image(img, contentDescription = "התמונה שצורפה", contentScale = ContentScale.Crop, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).size(96.dp).clip(RoundedCornerShape(12.dp)))
                            }
                            Line()
                            FormRow(Icons.Rounded.PhotoCamera, Color(0xFF8B5CF6), "לצלם עכשיו", "", null) {
                                val dir = File(ctx.cacheDir, "scan").also { it.mkdirs() }
                                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(dir, "task_${System.currentTimeMillis()}.jpg"))
                                camUri = u
                                try { takePhoto.launch(u) } catch (_: Exception) { toast(ctx, "אין אפליקציית מצלמה") }
                            }
                            Line()
                            FormRow(Icons.Rounded.Image, Color(0xFF3B82F6), "תמונה מהגלריה", if (photo != null) "תמונה אחת צורפה" else "", if (photo != null) ({ photo = null }) else null) {
                                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            Line()
                            FormRow(
                                if (recording) Icons.Rounded.Stop else Icons.Rounded.Mic, if (recording) MaterialTheme.colorScheme.error else Color(0xFFF25C3B),
                                if (recording) "מקליט… לחיצה לסיום" else "הקלטה קולית",
                                if (recording) Voice.len((recMs / 1000).toInt()) else voice?.let { "הקלטה של ${Voice.len(it.second)}" }.orEmpty(),
                                if (voice != null && !recording) ({ voice = null }) else null
                            ) {
                                if (recording) stopRec()
                                else if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRec()
                                else askMic.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            Line()
                            FormRow(Icons.Rounded.AttachFile, Color(0xFF14B8A6), "קובץ", file?.name ?: "PDF או מסמך, עד 700KB", if (file != null) ({ file = null }) else null) {
                                try { pickFile.launch(TaskFiles.TYPES) } catch (_: Exception) { toast(ctx, "אין אפליקציית קבצים") }
                            }
                        }
                    }
                    Text(
                        if (chosen.isEmpty()) "כולם יקבלו התראה, ומי שלוחץ \"אני לוקח\" מקבל את המשימה." else "רק מי שבחרתם יקבל התראה.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 24.dp)
                    )
                }
            }
        }
        if (newPlace) PlaceEditDialog(null, "", onDismiss = { newPlace = false }) { s -> newPlace = false; place = s.name }
    }
}
