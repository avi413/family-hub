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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🚗 חיבור TomTom") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("פעם אחת, לכל המשפחה:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("1. פותחים את האתר ונרשמים (חינם, בלי כרטיס אשראי).", fontSize = 14.sp)
                Text("2. נכנסים ל-Dashboard ← Keys ומעתיקים את המפתח.", fontSize = 14.sp)
                Text("3. מדביקים כאן ולוחצים ״בדיקה ושמירה״.", fontSize = 14.sp)
                Text("את המפתח לא שולחים לאף אחד בצ׳אט. הוא נשמר רק בתוך המשפחה.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = {
                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Routes.SIGNUP)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                }) { Text("פתיחת האתר של TomTom") }
                OutlinedTextField(
                    key, { key = it }, label = { Text("המפתח") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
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
