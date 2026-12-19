package il.family.hub

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import il.family.hub.data.AppDb
import il.family.hub.sched.SosStatus
import il.family.hub.sched.agoHe
import il.family.hub.sched.bearingDeg
import il.family.hub.sched.directionHe
import il.family.hub.sched.distanceHe
import il.family.hub.sched.distanceM
import il.family.hub.sched.sosStatuses
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val OkBg = Color(0xFF1E4D2B)
private val HelpBg = Color(0xFF7A1C1C)

/** The phone's compass heading in degrees (0 = north), or null without a compass. */
@Composable
private fun rememberHeading(): Float? {
    val ctx = LocalContext.current
    var heading by remember { mutableFloatStateOf(Float.NaN) }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val l = object : SensorEventListener {
            val rot = FloatArray(9); val o = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                SensorManager.getOrientation(rot, o)
                val deg = ((Math.toDegrees(o[0].toDouble()) + 360) % 360).toFloat()
                heading = if (heading.isNaN()) deg else {
                    val d = ((deg - heading + 540) % 360) - 180
                    (heading + d * 0.2f + 360) % 360
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(l) }
    }
    return heading.takeIf { !it.isNaN() }
}

/**
 * Emergency mode: one tap to say "I'm OK" or "I need help", ask where everyone is, and see each family member's
 * last state, distance and direction (an arrow that turns with the phone). Works with internet, by SMS, and
 * between nearby family phones without any network.
 */
@Composable
fun EmergencyScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDb.get(ctx) }
    val members by db.members().all().collectAsState(initial = emptyList())
    val msgs by Sos.msgs.collectAsState()
    val active by Sos.active.collectAsState()
    val peers by Mesh.peers.collectAsState()
    val myLoc by Sos.myLoc.collectAsState()
    val problem by Sos.problem.collectAsState()
    val phones by Sos.phones.collectAsState()
    val chat by FamilyChat.messages.collectAsState()
    val heading = rememberHeading()
    val acks by Sos.acks.collectAsState()
    val seenNearby by Mesh.seen.collectAsState()
    val searching by Mesh.searching.collectAsState()
    val meshError by Mesh.lastError.collectAsState()
    var activeSince by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active) { activeSince = if (active) System.currentTimeMillis() else 0L }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var online by remember { mutableStateOf(Sos.online(ctx)) }
    var text by remember { mutableStateOf("") }
    var askEnd by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf("") }
    var permTick by remember { mutableIntStateOf(0) }
    val me = Sos.me(ctx)

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++; Sos.start(ctx) }
    LaunchedEffect(Unit) {
        Sos.load(ctx)
        Sos.prepare(ctx)
        if (!Sos.active.value) {
            if (Sos.meshAllowed(ctx)) Sos.start(ctx) else ask.launch(Sos.meshPermissions())
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(10_000); now = System.currentTimeMillis(); online = Sos.online(ctx) } }
    LaunchedEffect(chat) { Sos.fromChat(ctx, chat) }

    fun say(kind: String, t: String = "") {
        scope.launch {
            Sos.send(ctx, kind, t)
            sent = when (kind) { "ok" -> "✓ נשלח: אני בסדר"; "help" -> "✓ נשלח: צריך עזרה"; "ask" -> "✓ נשלחה שאלה לכולם"; else -> "✓ נשלח" }
        }
    }

    val statuses = remember(msgs) { sosStatuses(msgs) }
    val people = (members.map { it.name.trim() } + statuses.keys).filter { it.isNotBlank() && !it.equals(me, true) }.distinct()

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🆘 מצב חירום", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("סגירה") }
                }
                // What works right now.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(if (online) "🌐 יש אינטרנט" else "🌐 אין אינטרנט", online)
                    Chip(if (active) "📡 ${peers.size} מכשירים קרובים" else "📡 כבוי", active && peers.isNotEmpty())
                    Chip(myLoc?.let { "📍 ±${it.accuracy.toInt()} מ׳" } ?: "📍 מחפש…", myLoc != null)
                }
                if (problem.isNotBlank()) Text("⚠ $problem", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                // Diagnostics while no phone is connected: what is off, what was seen, the last error.
                if (active && peers.isEmpty() && activeSince > 0 && now - activeSince > 30_000) {
                    val bt = try { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter?.isEnabled == true } catch (_: Exception) { false }
                    val gps = try { androidx.core.location.LocationManagerCompat.isLocationEnabled(ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager) } catch (_: Exception) { false }
                    val wifi = try { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled } catch (_: Exception) { false }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("אבחון: עוד לא נמצא טלפון", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text(
                                (if (bt) "✓" else "✗") + " בלוטות'  ·  " + (if (gps) "✓" else "✗") + " מיקום  ·  " + (if (wifi) "✓" else "–") + " Wi-Fi  ·  " +
                                    (if (searching) "✓ מחפש" else "✗ לא מחפש") + "  ·  נראו: $seenNearby  ·  גרסה ${BuildConfig.VERSION_CODE}",
                                fontSize = 12.sp
                            )
                            if (!bt) Text("❗ צריך להדליק בלוטות' (מצב טיסה מכבה אותו)", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            if (!gps) Text("❗ צריך להדליק מיקום", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            if (seenNearby > 0) Text("טלפון נראה אבל החיבור עוד לא הצליח, מנסה שוב כל 15 שניות", fontSize = 12.sp)
                            if (meshError.isNotBlank()) Text("שגיאה אחרונה: $meshError", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!bt) OutlinedButton(onClick = {
                                    try { ctx.startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                                }) { Text("הדלקת בלוטות'") }
                                OutlinedButton(onClick = { Mesh.restart(ctx)?.let { sent = it }; activeSince = System.currentTimeMillis() }) { Text("🔄 חיפוש מחדש") }
                            }
                        }
                    }
                }
                if (!Sos.meshAllowed(ctx) && permTick > 0) Text(
                    "בלי ההרשאות אין חיבור לטלפונים קרובים. עדיין אפשר לשלוח באינטרנט וב-SMS.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { say("ok") }, modifier = Modifier.weight(1f).height(72.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OkBg, contentColor = Color.White)
                    ) { Text("✅ אני בסדר", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                    Button(
                        onClick = { say("help") }, modifier = Modifier.weight(1f).height(72.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HelpBg, contentColor = Color.White)
                    ) { Text("🆘 צריך עזרה", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                }
                if (sent.isNotEmpty()) Text(sent, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                // Not delivered anywhere yet: offer the ways out (SMS, or plain text through any other app).
                val last = msgs.lastOrNull { it.who.equals(me, true) && it.kind in setOf("ok", "help", "msg") }
                if (last != null && acks[last.id].isNullOrEmpty() && now - last.at > 90_000 && now - last.at < 6 * 3_600_000L) Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("⏳ ההודעה האחרונה עוד לא הגיעה לאף אחד", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                        Text("אפשר לנסות דרך אחרת (ההודעה תצא בלי הצפנה):", fontSize = 13.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { if (!Sos.sms(ctx, last)) sent = "לא נמצאה אפליקציית הודעות" }, modifier = Modifier.weight(1f)) { Text("📩 SMS") }
                            Button(onClick = { if (!Sos.shareOut(ctx, last)) sent = "אין אפליקציה לשיתוף" }, modifier = Modifier.weight(1f)) { Text("📤 אפליקציה אחרת") }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it.take(200) }, placeholder = { Text("הודעה קצרה (איפה אני, מה קורה)") }, modifier = Modifier.weight(1f), maxLines = 3)
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = text.isNotBlank(), onClick = { say("msg", text); text = "" }) { Text("שליחה") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { say("ask") }, modifier = Modifier.weight(1f)) { Text("📍 איפה כולם?") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val m = Sos.mine(ctx, if (text.isNotBlank()) "msg" else "ok", text)
                            if (!Sos.sms(ctx, m)) sent = "לא נמצאה אפליקציית הודעות"
                        }
                    }, modifier = Modifier.weight(1f)) { Text("📩 SMS להורים") }
                }
                if (phones.filterKeys { !it.equals(me, true) }.isEmpty()) Text(
                    "כדי לשלוח SMS, ההורים צריכים לשמור את המספר שלהם: הגדרות ← מצב חירום.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text("המשפחה", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                for (p in people) Person(p, statuses[p] ?: statuses.entries.firstOrNull { it.key.equals(p, true) }?.value, myLoc, heading, now)
                if (heading == null) Text("לטלפון אין מצפן: הכיוון מחושב לפי הצפון.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                val recent = msgs.filter { it.kind != "loc" }.takeLast(8).reversed()
                if (recent.isNotEmpty()) {
                    Text("מה נשלח", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    for (m in recent) {
                        Text(
                            "${m.who}: " + listOf(il.family.hub.sched.sosStateHe(m.kind), m.text).filter { it.isNotBlank() }.joinToString(" · ") + " · " + agoHe(m.at, now),
                            fontSize = 13.sp
                        )
                        if (m.who.equals(me, true)) Text(
                            acks[m.id]?.takeIf { it.isNotEmpty() }?.let { "   ✓ הגיע ל: " + it.joinToString(", ") } ?: "   ⏳ עוד לא אושר שהגיע",
                            fontSize = 12.sp, color = if (acks[m.id].isNullOrEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    "בלי אינטרנט, ההודעות קופצות מטלפון לטלפון בבלוטות' וב-Wi-Fi (עשרות מטרים בין טלפונים). כל טלפון עם האפליקציה מעביר הלאה, גם של שכנים וקרובים שלא במשפחה, בלי לקרוא. כשטלפון אחד חוזר לאינטרנט, הכול עולה לצ'אט.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (active) OutlinedButton(onClick = { askEnd = true }, modifier = Modifier.fillMaxWidth()) { Text("⏹ סיום מצב חירום בטלפון הזה") }
                else Button(onClick = { if (Sos.meshAllowed(ctx)) Sos.start(ctx) else ask.launch(Sos.meshPermissions()) }, modifier = Modifier.fillMaxWidth()) { Text("▶ הפעלת חיבור לטלפונים קרובים") }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
    if (askEnd) AlertDialog(
        onDismissRequest = { askEnd = false },
        title = { Text("לסיים את מצב החירום?") },
        text = { Text("הטלפון יפסיק להעביר הודעות לטלפונים קרובים ולשתף מיקום.") },
        confirmButton = { Button(onClick = { askEnd = false; Sos.stop(ctx) }) { Text("סיום") } },
        dismissButton = { TextButton(onClick = { askEnd = false }) { Text("ביטול") } }
    )
}

@Composable
private fun Chip(text: String, good: Boolean) {
    Text(
        text, fontSize = 12.sp,
        color = if (good) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(12.dp))
            .background(if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun Person(name: String, s: SosStatus?, me: android.location.Location?, heading: Float?, now: Long) {
    val ctx = LocalContext.current
    val bg = when (s?.state) { "help" -> HelpBg; "ok" -> OkBg; else -> MaterialTheme.colorScheme.surfaceVariant }
    val fg = if (s?.state == "help" || s?.state == "ok") Color.White else MaterialTheme.colorScheme.onSurface
    Card(colors = CardDefaults.cardColors(containerColor = bg), shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = fg)
                Text(
                    when (s?.state) { "ok" -> "✅ בסדר · ${agoHe(s.stateAt, now)}"; "help" -> "🆘 צריך/ה עזרה · ${agoHe(s.stateAt, now)}"; else -> "❔ עוד אין עדכון" },
                    fontSize = 14.sp, color = fg
                )
                if (s?.text?.isNotBlank() == true) Text("״${s.text}״", fontSize = 13.sp, color = fg)
                val lat = s?.lat; val lon = s?.lon
                if (lat != null && lon != null) {
                    val where = if (me != null) {
                        val d = distanceM(me.latitude, me.longitude, lat, lon)
                        "${distanceHe(d)}" + (if (d >= 20) " · ${directionHe(bearingDeg(me.latitude, me.longitude, lat, lon))}" else "")
                    } else "יש מיקום"
                    Text("📍 $where · ${agoHe(s.locAt, now)}" + if (s.acc > 0) " (±${s.acc} מ׳)" else "", fontSize = 13.sp, color = fg)
                    TextButton(onClick = { showOnMap(ctx, lat, lon, name) }) { Text("🗺 במפה", color = fg) }
                }
            }
            val lat = s?.lat; val lon = s?.lon
            if (me != null && lat != null && lon != null && distanceM(me.latitude, me.longitude, lat, lon) >= 20) {
                val b = bearingDeg(me.latitude, me.longitude, lat, lon).toFloat()
                Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                    Text("⬆", fontSize = 36.sp, color = fg, modifier = Modifier.rotate(b - (heading ?: 0f)))
                }
            }
        }
    }
}

/** Settings: get ready before an emergency (family key on the phone, permissions, the parents' numbers). */
@Composable
fun EmergencyCard(canEdit: Boolean, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Sos.prepare(ctx) }
    val phones by Sos.phones.collectAsState()
    var number by remember { mutableStateOf(phones[Sos.me(ctx)] ?: "") }
    var msg by remember { mutableStateOf("") }
    val ready = Sos.key(ctx) != null
    SectionCard("מצב חירום", "🆘") {
        Text(
            "כשאין אינטרנט או קליטה: ״אני בסדר״ או ״צריך עזרה״ עם מיקום, ומרחק וכיוון לכל אחד. קופץ מטלפון לטלפון בבלוטות' וב-Wi-Fi דרך כל טלפון עם האפליקציה (גם של שכנים וקרובים), וגם ב-SMS כשיש קליטה בלי אינטרנט.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(if (ready) "✓ הטלפון מוכן (המפתח המשפחתי שמור בו)" else "❗ פתחו את האפליקציה עם אינטרנט כדי להכין את הטלפון", fontSize = 14.sp,
            color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text("בחירום: לחיצה ארוכה על סמל האפליקציה ← 🆘, או הכפתור 🆘 במסך ״היום״.", fontSize = 13.sp)
        if (canEdit) {
            OutlinedTextField(number, { number = it }, label = { Text("המספר שלי, ל-SMS בחירום") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
            OutlinedButton(onClick = { scope.launch { msg = Sos.setPhone(ctx, number) ?: "✓ נשמר" } }) { Text("שמירת המספר") }
            if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp)
        }
        Button(onClick = onOpen) { Text("פתיחת מסך החירום (גם לתרגול)") }
    }
}
