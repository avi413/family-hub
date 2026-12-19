package il.family.hub

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Settings: home address and the TomTom connection for "when to leave" (parents only). */
@Composable
fun RouteCard() {
    val ctx = LocalContext.current
    val db = remember { il.family.hub.data.AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    LaunchedEffect(Unit) { Routes.load(ctx); Routes.pull(ctx) }
    val home by Routes.home.collectAsState()
    val hasKey by Routes.hasKey.collectAsState()
    val problem by Routes.problem.collectAsState()
    val leaves by Routes.leaves.collectAsState()
    var homeOpen by remember { mutableStateOf(false) }
    var keyOpen by remember { mutableStateOf(false) }
    var redo by remember { mutableIntStateOf(0) }
    SectionCard("מתי לצאת", "🚗") {
        Text(
            "מחשב לכל הסעה מתי לצאת מהבית, לפי עומסי התנועה הצפויים באותה שעה, ושולח לנהג תזכורת. מופיע במסך ״היום״ ובטלוויזיה.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(if (home == null) "1. כתובת הבית: עוד לא הוגדרה" else "1. בית: ${home!!.address}", fontSize = 14.sp)
        OutlinedButton(onClick = { homeOpen = true }) { Text(if (home == null) "הגדרת כתובת הבית" else "שינוי כתובת הבית") }
        Text(if (hasKey) "2. TomTom מחובר ✓" else "2. חיבור ל-TomTom (חינם, בלי כרטיס אשראי)", fontSize = 14.sp)
        OutlinedButton(onClick = { keyOpen = true }, enabled = home != null) { Text(if (hasKey) "החלפת מפתח" else "חיבור TomTom") }
        if (problem.isNotBlank()) Text("⚠ $problem", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        if (home != null && hasKey) {
            // How the places of the activities were found, so a wrong match can be fixed in the activity.
            val places = remember(activities, leaves, redo) {
                activities.filter { it.kind != il.family.hub.sched.VACATION && it.place.isNotBlank() }.map { it.place.trim() }.distinct().take(12)
            }
            if (places.isNotEmpty()) {
                Text("מקומות הפעילויות:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                for (pl in places) {
                    val found = Routes.placeLabel(ctx, pl)
                    Text(
                        when (found) { null -> "📍 $pl: יחושב בהסעה הקרובה"; "" -> "❗ $pl: לא נמצא. כדאי לכתוב בפעילות כתובת מלאה"; else -> "📍 $pl → $found" },
                        fontSize = 13.sp, color = if (found == "") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { Routes.forgetPlaces(ctx); redo++ }) { Text("לחפש את המקומות מחדש") }
            }
        }
        Text(Routes.CREDIT, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (homeOpen) HomeDialog { homeOpen = false }
    if (keyOpen) KeyDialog { keyOpen = false }
}

@Composable
private fun HomeDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var ok by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🏠 כתובת הבית") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ממנה מחושבת הנסיעה. נשמרת רק בתוך המשפחה.", fontSize = 13.sp)
                OutlinedTextField(text, { text = it; ok = false }, label = { Text("רחוב, מספר ועיר") }, singleLine = true)
                if (busy) CircularProgressIndicator()
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (ok) Button(onClick = onDismiss) { Text("סיום") }
            else Button(enabled = !busy && text.trim().length >= 3, onClick = {
                busy = true; msg = ""
                scope.launch {
                    val r = Routes.setHome(ctx, text)
                    busy = false
                    ok = !r.startsWith("!")
                    msg = if (ok) "✓ נמצא ונשמר: $r\nאם זה לא המקום, כתבו כתובת מדויקת יותר." else r.removePrefix("!")
                }
            }) { Text("חיפוש ושמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@Composable
private fun KeyDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    // Shown by default: it is not a password, and seeing it helps to check that the whole key was pasted.
    var show by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🚗 חיבור TomTom") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("פעם אחת, לכל המשפחה:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("1. פותחים את האתר ונרשמים (חינם, בלי כרטיס אשראי).", fontSize = 14.sp)
                Text("2. בתפריט: Keys ← API & SDK Keys.", fontSize = 14.sp)
                Text("3. נוגעים פעם אחת במפתח המוסתר (עמודה Key). הוא מועתק לבד, גם אם לא רואים הודעה.", fontSize = 14.sp)
                Text("4. חוזרים לכאן ולוחצים ״📋 הדבקה״, ואז ״בדיקה ושמירה״.", fontSize = 14.sp)
                Text("את המפתח לא שולחים לאף אחד בצ׳אט. הוא נשמר רק בתוך המשפחה.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = {
                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Routes.SIGNUP)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                }) { Text("פתיחת האתר של TomTom") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val clip = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                        // Takes the key even from a copied link ("...key=XXXX...") or with spaces around it.
                        val found = Regex("[A-Za-z0-9]{20,}").find(clip.substringAfter("key=", clip))?.value
                        if (found != null) { key = found; msg = "" } else msg = "לא נמצא מפתח בהעתקה. נגעו שוב במפתח באתר ונסו שוב"
                    }) { Text("📋 הדבקה") }
                    TextButton(onClick = { show = !show }) { Text(if (show) "הסתרה" else "הצגה") }
                }
                OutlinedTextField(
                    key, { v -> key = Regex("[A-Za-z0-9]{20,}").find(v.substringAfter("key=", v))?.value ?: v.trim() },
                    label = { Text("המפתח") }, singleLine = true,
                    visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
                )
                if (key.isNotEmpty()) Text("${key.length} תווים", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) CircularProgressIndicator()
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(enabled = !busy && key.trim().length >= 10, onClick = {
                busy = true; msg = ""
                scope.launch {
                    val err = Routes.setKey(ctx, key)
                    busy = false
                    if (err == null) onDismiss() else msg = err
                }
            }) { Text("בדיקה ושמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

/** Settings: reminders by place on this phone (opt-in; explains before asking for location). */
@Composable
fun NearbyCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Nearby.load(ctx) }
    val on by Nearby.on.collectAsState()
    var ready by remember { mutableStateOf(Nearby.ready(ctx)) }
    var step by remember { mutableIntStateOf(0) } // 1 = explain, 2 = ask for "all the time"
    var tick by remember { mutableIntStateOf(0) }
    val askBackground = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { tick++ }
    val askFine = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { tick++; if (Nearby.hasForeground(ctx) && !Nearby.hasBackground(ctx)) step = 2 }
    // Comes back from the phone's settings: check again.
    LaunchedEffect(tick, on) {
        while (true) {
            ready = Nearby.ready(ctx)
            if (ready && !on && tick > 0) { Nearby.setOn(ctx, true); break }
            if (ready && on) { Nearby.sync(ctx, force = true); break }
            if (!on && tick == 0) break
            kotlinx.coroutines.delay(1500)
        }
    }
    SectionCard("תזכורות כשעוברים ליד", "📍") {
        Text(
            "כשעוברים ליד נקודת איסוף של משלוח שמחכה, הטלפון מזכיר עם הקוד. מופעל בכל טלפון בנפרד.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        when {
            on && ready -> {
                Text("✓ פועל בטלפון הזה · ${Nearby.watched(ctx)} נקודות איסוף במעקב", fontSize = 14.sp)
                OutlinedButton(onClick = { scope.launch { Nearby.setOn(ctx, false) } }) { Text("כיבוי") }
            }
            on -> {
                Text("⚠ חסרה הרשאת מיקום ״${Nearby.allTheTimeLabel(ctx)}״", fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
                Button(onClick = { step = 1 }) { Text("השלמת ההרשאה") }
                OutlinedButton(onClick = { scope.launch { Nearby.setOn(ctx, false) } }) { Text("כיבוי") }
            }
            else -> Button(onClick = { step = 1 }) { Text("הפעלה בטלפון הזה") }
        }
    }
    if (step == 1) AlertDialog(
        onDismissRequest = { step = 0 },
        title = { Text("📍 מיקום, רק בשביל התזכורת") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("כדי להזכיר כשעוברים ליד נקודת איסוף, הטלפון צריך לדעת שמתקרבים אליה, גם כשהאפליקציה סגורה.", fontSize = 14.sp)
                Text("• המיקום נשאר בטלפון. הוא לא נשמר ולא נשלח לאף אחד, גם לא לבני המשפחה.", fontSize = 14.sp)
                Text("• הטלפון עצמו בודק את האזורים, בלי לרוקן את הסוללה.", fontSize = 14.sp)
                Text("• אפשר לכבות כאן בכל רגע.", fontSize = 14.sp)
                Text("בשלב השני בוחרים ״${Nearby.allTheTimeLabel(ctx)}״.", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        confirmButton = {
            Button(onClick = {
                if (Nearby.hasForeground(ctx)) step = 2
                else { step = 0; askFine.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) }
            }) { Text("המשך") }
        },
        dismissButton = { TextButton(onClick = { step = 0 }) { Text("לא עכשיו") } }
    )
    if (step == 2) AlertDialog(
        onDismissRequest = { step = 0 },
        title = { Text("עוד שלב אחד") },
        text = { Text("במסך שייפתח בוחרים ״${Nearby.allTheTimeLabel(ctx)}״ וחוזרים לאפליקציה.", fontSize = 14.sp) },
        confirmButton = {
            Button(onClick = {
                step = 0
                if (android.os.Build.VERSION.SDK_INT >= 29) askBackground.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) else tick++
            }) { Text("פתיחה") }
        },
        dismissButton = { TextButton(onClick = { step = 0 }) { Text("ביטול") } }
    )
}
