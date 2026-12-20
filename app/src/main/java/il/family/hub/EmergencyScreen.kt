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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Switch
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
    val mode by Sos.mode.collectAsState()
    val standbyOn by Sos.standby.collectAsState()
    val canEdit = Access.role.collectAsState().value.canEdit()
    var askAll by remember { mutableStateOf(false) }
    val outingUntil by Sos.outingUntil.collectAsState()
    var meetName by remember { mutableStateOf("") }
    val peers by Mesh.peers.collectAsState()
    val myLoc by Sos.myLoc.collectAsState()
    val problem by Sos.problem.collectAsState()
    val phones by Sos.phones.collectAsState()
    val chat by FamilyChat.messages.collectAsState()
    val heading = rememberHeading()
    val acks by Sos.acks.collectAsState()
    val seenNearby by Mesh.seen.collectAsState()
    val searching by Mesh.searching.collectAsState()
    val shoutHeard by Shout.heard.collectAsState()
    val shoutSending by Shout.sending.collectAsState()
    val shoutOthers by Shout.others.collectAsState()
    val shoutAble by Shout.able.collectAsState()
    val meshError by Mesh.lastError.collectAsState()
    var activeSince by remember { mutableLongStateOf(0L) }
    LaunchedEffect(active) { activeSince = if (active) System.currentTimeMillis() else 0L }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var online by remember { mutableStateOf(Sos.online(ctx)) }
    var text by remember { mutableStateOf("") }
    var askEnd by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf("") }
    var permTick by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var rangeTest by remember { mutableStateOf(false) }
    if (rangeTest) RangeTestScreen { rangeTest = false }
    val me = Sos.me(ctx)

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++; Sos.autoCheck(ctx, bg = false) }
    LaunchedEffect(Unit) {
        Sos.load(ctx)
        Sos.prepare(ctx)
        // Opening the screen does not switch anything on: with internet everything goes through the cloud. Without
        // it, the phone listens quietly to nearby phones (as it does by itself when the internet goes away).
        if (!Sos.meshAllowed(ctx)) ask.launch(Sos.meshPermissions())
        else if (Sos.mode.value == "off" && !Sos.online(ctx)) { Sos.autoRun = true; Sos.start(ctx, full = false) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3_000)
            now = System.currentTimeMillis(); online = Sos.online(ctx)
            if (Sos.active.value && Mesh.peers.value.isEmpty() && Mesh.lastError.value.contains("8007") && Radios.read(ctx).ok) {
                Mesh.restart(ctx)
            }
        }
    }
    LaunchedEffect(chat) { Sos.fromChat(ctx, chat) }
    DisposableEffect(Unit) { Sos.screenOpen = true; onDispose { Sos.screenOpen = false } }

    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // A button locks for a few seconds after a tap and says what happened, so nobody taps again not knowing.
    var locks by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(locks) {
        while (locks.values.any { it > System.currentTimeMillis() }) { delay(400); tick = System.currentTimeMillis() }
        tick = System.currentTimeMillis()
    }
    fun locked(kind: String) = (locks[kind] ?: 0L) > tick
    fun say(kind: String, t: String = "") {
        if (locked(kind)) return
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        locks = locks + (kind to System.currentTimeMillis() + 5_000)
        tick = System.currentTimeMillis()
        sent = when (kind) { "ok" -> "✓ נשלח: אני בסדר"; "help" -> "✓ נשלח: צריך עזרה"; "ask" -> "✓ נשלחה שאלה: איפה כולם?"; "start" -> "✓ נשלח לכל המשפחה"; else -> "✓ נשלח" }
        scope.launch { Sos.send(ctx, kind, t) }
    }

    val statuses = remember(msgs) { sosStatuses(msgs) }
    val people = (members.map { it.name.trim() } + statuses.keys).filter { it.isNotBlank() && !it.equals(me, true) }.distinct()

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📡 קשר בלי קליטה", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("סגירה") }
                }
                val radios = remember(now, permTick) { Radios.read(ctx) }
                val allowedNow = remember(now, permTick) { Sos.meshAllowed(ctx) }
                // One plain line: is there internet, and if not, who carries the messages. The details are under "עוד".
                val near = remember(shoutHeard, peers, now) { nearNow(now) }
                Card(colors = CardDefaults.cardColors(containerColor = if (online || near.isNotEmpty()) Color(0xFF1E4D2B) else Color(0xFF1F3A5A)), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(linkLine(online, near), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("לדבר: בצ'אט הרגיל, גם בלי אינטרנט. כאן: עדכון מהיר, ואיפה כל אחד.", fontSize = 13.sp, color = Color.White)
                    }
                }
                // The meeting point (works without any network: GPS and the compass).
                il.family.hub.sched.latestMeet(msgs, now)?.let { mp ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("📍 נקודת המפגש: ${mp.text}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                val ml = myLoc
                                if (ml != null) {
                                    val d = distanceM(ml.latitude, ml.longitude, mp.lat!!, mp.lon!!)
                                    Text(distanceHe(d) + if (d >= 20) " · " + directionHe(bearingDeg(ml.latitude, ml.longitude, mp.lat, mp.lon)) else "", fontSize = 14.sp)
                                }
                                Text("נקבעה ע״י ${mp.who} · ${agoHe(mp.at, now)}", fontSize = 12.sp)
                                TextButton(onClick = { showOnMap(ctx, mp.lat!!, mp.lon!!, mp.text) }) { Text("🗺 במפה") }
                            }
                            val ml = myLoc
                            if (ml != null && distanceM(ml.latitude, ml.longitude, mp.lat!!, mp.lon!!) >= 20) {
                                val b = bearingDeg(ml.latitude, ml.longitude, mp.lat, mp.lon).toFloat()
                                Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                                    Text("⬆", fontSize = 36.sp, modifier = Modifier.rotate(b - (heading ?: 0f)))
                                }
                            }
                        }
                    }
                }
                if (Sos.noSim(ctx)) Text(
                    "📵 בטלפון הזה אין סים: הוא מתקשר רק דרך טלפונים קרובים או Wi-Fi (גם נקודה חמה של הורה).", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // What the nearby connection needs, checked live, with a one-tap fix for each. Since late 2026 Nearby
                // Connections no longer turns Bluetooth or Wi-Fi on by itself (code 8007 when they are off).
                if (!radios.bt || !allowedNow) Card(
                    colors = CardDefaults.cardColors(containerColor = if (radios.ok && active) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            when {
                                !radios.ok -> "כדי להתחבר לטלפונים קרובים בלי אינטרנט צריך:"
                                !active -> "החיבור לטלפונים קרובים כבוי"
                                else -> "החיבור לטלפונים קרובים לא פעיל"
                            },
                            fontWeight = FontWeight.Bold, fontSize = 14.sp
                        )
                        Text("צריך שיהיה פעיל בכל טלפון שמשתתף: שלך, של הילדים, ושל כל טלפון בדרך.", fontSize = 12.sp)
                        if (!radios.bt) FixRow("✗ בלוטות' כבוי (מצב טיסה מכבה אותו)", "הדלקה") { Radios.bluetooth(ctx) }
                        if (!radios.wifi) FixRow("✗ Wi-Fi כבוי (מספיק דלוק, לא צריך רשת)", "הדלקה") { Radios.wifi(ctx) }
                        if (!radios.gps) FixRow("✗ מיקום כבוי", "הדלקה") { Radios.location(ctx) }
                        if (!Sos.meshAllowed(ctx)) FixRow("✗ חסרות הרשאות", "אישור") { ask.launch(Sos.meshPermissions()) }
                        if (meshError.isNotBlank() && active) Text("שגיאה אחרונה: $meshError", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        if (seenNearby > 0 && active) Text("טלפון נראה והחיבור עוד לא הצליח. מנסה שוב כל 15 שניות.", fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!active) Button(onClick = { if (Sos.meshAllowed(ctx)) Sos.start(ctx) else ask.launch(Sos.meshPermissions()) }) { Text("▶ הפעלה") }
                            else OutlinedButton(onClick = { Mesh.restart(ctx)?.let { sent = it } }) { Text("🔄 חיפוש מחדש") }
                        }
                        Text("גרסה ${BuildConfig.VERSION_CODE}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                BigButton("✅", "אני בסדר", "מעדכן את כולם שאתה בסדר, עם המיקום שלך", OkBg, locked("ok")) { say("ok") }
                BigButton("🆘", "צריך עזרה", "שולח לכולם התראה דחופה עם המיקום שלך", HelpBg, locked("help")) { say("help") }
                BigButton("📍", "איפה כולם?", "כל טלפון במשפחה יענה עם המיקום שלו", Color(0xFF1F4E79), locked("ask")) { say("ask") }
                if (sent.isNotEmpty()) Text(sent, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it.take(200) }, placeholder = { Text("הודעה קצרה (איפה אני, מה קורה)") }, modifier = Modifier.weight(1f), maxLines = 3)
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = text.isNotBlank(), onClick = { say("msg", text); text = "" }) { Text("שליחה") }
                }
                val last = msgs.lastOrNull { it.who.equals(me, true) && it.kind in setOf("ok", "help", "ask", "start", "msg", "voice") && now - it.at < 6 * 3_600_000L }
                if (last != null) Text(
                    "ההודעה האחרונה שלך (${agoHe(last.at, now)}): " + deliveryLine(acks[last.id].orEmpty()),
                    fontSize = 14.sp, color = if (acks[last.id].isNullOrEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                )
                Text("המשפחה", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                for (p in people) {
                    Person(p, statuses[p] ?: statuses.entries.firstOrNull { it.key.equals(p, true) }?.value, myLoc, heading, now)
                    if (!online && near.any { it.equals(p, true) }) Text("   📡 $p קרוב/ה עכשיו: ההודעות מגיעות ישירות", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (heading == null) Text("לטלפון אין מצפן: הכיוון מחושב לפי הצפון.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                TextButton(onClick = { more = !more }, modifier = Modifier.fillMaxWidth()) { Text(if (more) "פחות ▴" else "עוד ▾") }
                if (more) {
                Text("פרטים טכניים", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                ReadyBanner(
                    ready = active && radios.ok && allowedNow, online = online, peers = peers.size, searching = searching, acc = myLoc?.accuracy?.toInt(),
                    mode = mode, problem = problem,
                    shout = when {
                        !active -> ""
                        !shoutAble -> "📣 הטלפון הזה לא יכול לצעוק (בלוטות' ישן): מדבר רק בחיבור לטלפון קרוב"
                        else -> "📣 צעקות: " + shoutHeard.filterValues { now - it < 10 * 60_000L }.keys.let { if (it.isEmpty()) "עוד לא שמעתי אף אחד" else "שומע את " + it.joinToString(", ") } +
                            (if (shoutSending > 0) " · משדר $shoutSending הודעות" else "") + (if (shoutOthers > 0) " · מעביר גם ל-$shoutOthers משפחות אחרות" else "")
                    },
                    onStart = { if (Sos.meshAllowed(ctx)) Sos.start(ctx) else ask.launch(Sos.meshPermissions()) }
                )
                // Walkie-talkie: works phone to phone with no internet or cell service.
                WalkieTalkieButton { sent = it }
                OutlinedButton(onClick = { rangeTest = true }, modifier = Modifier.fillMaxWidth()) { Text("📡 בדיקת טווח בין טלפונים") }
                if (canEdit) {
                    // A family outing to a crowded place, and the meeting point.
                    Text("🎡 יציאה משפחתית למקום עמוס", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    if (outingUntil > now) {
                        val t = java.time.Instant.ofEpochMilli(outingUntil).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("פעילה עד ${"%02d:%02d".format(t.hour, t.minute)}: כל הטלפונים מקשיבים זה לזה", fontSize = 13.sp, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { scope.launch { sent = Sos.endOuting(ctx) ?: "✓ היציאה הסתיימה" } }) { Text("סיום") }
                        }
                    } else {
                        Text("מפעילים לפני שיוצאים מהבית (כשלכל הטלפונים יש Wi-Fi). כל טלפון יקשיב לאחרים גם כשהרשת הסלולרית קורסת בעומס.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (h in listOf(3, 6, 12)) OutlinedButton(onClick = { scope.launch { sent = Sos.startOuting(ctx, h) ?: "✓ יציאה משפחתית ל-$h שעות" } }) { Text("$h שעות") }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(meetName, { meetName = it.take(60) }, placeholder = { Text("שם המקום (למשל: ליד הבמה)") }, modifier = Modifier.weight(1f), singleLine = true)
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { scope.launch { sent = Sos.setMeet(ctx, meetName) ?: "✓ נקודת המפגש נשלחה לכולם"; meetName = "" } }) { Text("📍 כאן") }
                    }
                    Text("״📍 כאן״ קובע את המקום שבו אתה עומד כנקודת המפגש של כולם.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (canEdit) Button(
                    onClick = { askAll = true }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = HelpBg, contentColor = Color.White)
                ) { Text("📣 התראה דחופה לכל המשפחה") }

                if (canEdit) TagsSection()

                val recent = msgs.filter { it.kind != "loc" }.takeLast(8).reversed()
                if (recent.isNotEmpty()) {
                    Text("מה נשלח", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    for (m in recent) {
                        Text(
                            "${m.who}: " + listOf(il.family.hub.sched.sosStateHe(m.kind), m.text).filter { it.isNotBlank() }.joinToString(" · ") + " · " + agoHe(m.at, now),
                            fontSize = 13.sp
                        )
                        if (m.kind == "voice") VoiceRow(m.id, il.family.hub.sched.voiceSecOf(m.text), MaterialTheme.colorScheme.primary)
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
                if (mode == "full") OutlinedButton(onClick = { askEnd = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("⏹ להפסיק להקשיב לטלפונים קרובים")
                }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
    if (askAll) AlertDialog(
        onDismissRequest = { askAll = false },
        title = { Text("לשלוח התראה דחופה לכל המשפחה?") },
        text = { Text("כל טלפון במשפחה שמקבל אותה (באינטרנט או דרך טלפונים קרובים) יצפצף ויתחיל להקשיב לטלפונים קרובים.") },
        confirmButton = { Button(onClick = { askAll = false; say("start") }) { Text("שליחה") } },
        dismissButton = { TextButton(onClick = { askAll = false }) { Text("ביטול") } }
    )
    if (askEnd) AlertDialog(
        onDismissRequest = { askEnd = false },
        title = { Text("להפסיק להקשיב?") },
        text = { Text("הטלפון יפסיק להעביר הודעות לטלפונים קרובים ולשתף מיקום.") },
        confirmButton = { Button(onClick = { askEnd = false; Sos.end(ctx) }) { Text("סיום") } },
        dismissButton = { TextButton(onClick = { askEnd = false }) { Text("ביטול") } }
    )
}

/** Bluetooth, Wi-Fi and location, and the system screens that turn them on. */
object Radios {
    data class State(val bt: Boolean, val wifi: Boolean, val gps: Boolean) { val ok get() = bt && wifi && gps }

    fun read(ctx: Context) = State(
        try { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter?.isEnabled == true } catch (_: Exception) { false },
        try { (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled } catch (_: Exception) { false },
        try { androidx.core.location.LocationManagerCompat.isLocationEnabled(ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager) } catch (_: Exception) { false }
    )

    private fun open(ctx: Context, vararg actions: String) {
        for (a in actions) try { ctx.startActivity(android.content.Intent(a).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) { }
    }

    fun bluetooth(ctx: Context) = open(ctx, android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE, android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
    fun wifi(ctx: Context) = if (android.os.Build.VERSION.SDK_INT >= 29) open(ctx, android.provider.Settings.Panel.ACTION_WIFI, android.provider.Settings.ACTION_WIFI_SETTINGS)
        else open(ctx, android.provider.Settings.ACTION_WIFI_SETTINGS)
    fun location(ctx: Context) = open(ctx, android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
}

@Composable
private fun FixRow(text: String, button: String, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Button(onClick = onFix) { Text(button) }
    }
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

/** Family management (admin): standby for the whole family, so nobody has to remember to turn anything on. */
@Composable
fun EmergencyFamilyCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Sos.prepare(ctx) }
    val standbyOn by Sos.standby.collectAsState()
    var msg by remember { mutableStateOf("") }
    SectionCard("כוננות משפחתית", "🛡") {
        Text(
            "בתקופות מתוחות: כל טלפון במשפחה מקשיב ברקע בחיסכון בסוללה. כשמגיעה הודעת חירום, או אחרי 5 דקות בלי אינטרנט, הוא עובר לבד למצב חירום ומצפצף.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("כוננות לכל המשפחה", modifier = Modifier.weight(1f))
            androidx.compose.material3.Switch(standbyOn, { on -> scope.launch { msg = Sos.setStandby(ctx, on) ?: "" } })
        }
        if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp)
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
    val standbyOn by Sos.standby.collectAsState()
    val mode by Sos.mode.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    LaunchedEffect(tick) { while (true) { delay(2_000); tick++ ; break } }
    val allowed = remember(tick, mode) { Sos.meshAllowed(ctx) }
    val unrestricted = remember(tick, mode) { Sos.unrestricted(ctx) }
    var localOff by remember { mutableStateOf(Sos.localOff(ctx)) }
    var rangeTest by remember { mutableStateOf(false) }
    if (rangeTest) RangeTestScreen { rangeTest = false }
    SectionCard("קשר בלי קליטה", "📡") {
        Text(
            "כשאין אינטרנט או סלולר: הודעות, ״אני בסדר״ ומיקום עוברים מטלפון לטלפון בבלוטות' וב-Wi-Fi, דרך כל טלפון עם האפליקציה.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(if (ready) "✓ הטלפון מוכן (המפתח המשפחתי שמור בו)" else "❗ פתחו את האפליקציה עם אינטרנט כדי להכין את הטלפון", fontSize = 14.sp,
            color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text("פתיחה: לחיצה ארוכה על סמל האפליקציה ← 🆘, או הכפתור 🆘 במסך ״היום״.", fontSize = 13.sp)
        Text("טלפון בלי סים: עובד דרך טלפונים קרובים, Wi-Fi, או נקודה חמה של הורה (כדאי לשמור אותה בטלפון של הילד מראש).", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var auto by remember { mutableStateOf(Sos.autoOn(ctx)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("לעבור לבד כשאין אינטרנט", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("הצ'אט ממשיך לעבוד דרך טלפונים קרובים, בשקט. התראה חזקה רק כשמישהו מבקש עזרה.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = auto, onCheckedChange = { auto = it; Sos.setAutoOn(ctx, it) })
        }
        Text(if (standbyOn) "🛡 הכוננות המשפחתית פעילה" else "הכוננות המשפחתית כבויה (המנהל מפעיל אותה)", fontSize = 13.sp)
        Text(
            "הטלפון הזה: " + when (mode) { "full" -> "🆘 במצב חירום"; "standby" -> "🛡 בכוננות"; else -> if (standbyOn && !localOff) "❗ לא בכוננות" else "כבוי" },
            fontSize = 14.sp
        )
        if (!allowed) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("❗ צריך לאשר בלוטות' ומכשירים קרובים", fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            Button(onClick = { askPerms.launch(Sos.meshPermissions()) }) { Text("אישור") }
        }
        if (standbyOn && !unrestricted) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("❗ כדי שהכוננות תחזיק ברקע: לבטל הגבלת סוללה לאפליקציה", fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            Button(onClick = { Sos.askUnrestricted(ctx) }) { Text("ביטול הגבלה") }
        }
        if (standbyOn) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("כוננות בטלפון הזה", modifier = Modifier.weight(1f), fontSize = 13.sp)
            androidx.compose.material3.Switch(!localOff, { on -> localOff = !on; Sos.setLocalOff(ctx, !on) })
        }
        if (standbyOn && !localOff && mode == "off" && allowed) Button(onClick = { Sos.ensureStandby(ctx, bg = false) }) { Text("🛡 הפעלת כוננות עכשיו") }
        Button(onClick = onOpen) { Text("פתיחת המסך (גם לתרגול)") }
        OutlinedButton(onClick = { rangeTest = true }) { Text("📡 בדיקת טווח בין טלפונים") }
    }
}

/** The one line that says whether this phone is ready, at the top. Red = something to fix, green = ready. */
@Composable
private fun ReadyBanner(ready: Boolean, online: Boolean, peers: Int, searching: Boolean, acc: Int?, mode: String, problem: String, shout: String = "", onStart: () -> Unit) {
    val bg = if (ready) Color(0xFF1E4D2B) else Color(0xFF7A4A00)
    Card(colors = CardDefaults.cardColors(containerColor = bg), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (ready) "✅ הטלפון מוכן" else "⚠ הטלפון עוד לא מוכן", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                listOf(
                    if (online) "🌐 יש אינטרנט" else "🌐 אין אינטרנט",
                    if (peers > 0) "📡 מחובר ל-$peers טלפונים" else if (searching) "📡 מחפש טלפונים קרובים…" else "📡 אין טלפונים קרובים",
                    if (acc != null) "🛰 מיקום ±$acc מ׳" else "🛰 מחפש מיקום…"
                ).joinToString("  ·  "),
                fontSize = 13.sp, color = Color.White
            )
            if (shout.isNotBlank()) Text(shout, fontSize = 13.sp, color = Color.White)
            if (problem.isNotBlank()) Text(problem, fontSize = 13.sp, color = Color.White)
            if (mode == "off" && !ready) Button(onClick = onStart, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) { Text("▶ הפעלה") }
        }
    }
}

/** A big button that says what it does, and locks for a few seconds after a tap so nobody taps again not knowing. */
@Composable
private fun BigButton(icon: String, title: String, sub: String, color: Color, locked: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = !locked, modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp), shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White, disabledContainerColor = color.copy(alpha = 0.55f), disabledContentColor = Color.White)
    ) {
        Text(icon, fontSize = 32.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (locked) "✓ $title · נשלח" else title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(sub, fontSize = 12.sp)
        }
    }
}

/** Where my last message got to: the cloud, which phones confirmed it, and who is still missing (with a one-tap SMS). */
@Composable
private fun TrackCard(
    m: il.family.hub.sched.SosMsg, acks: Set<String>, people: List<String>, online: Boolean, peers: Int, now: Long,
    onSms: (String) -> Unit, onSmsParents: () -> Unit, onShare: () -> Unit
) {
    val d = il.family.hub.sched.deliveryOf(acks, people)
    val waiting = now - m.at
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${il.family.hub.sched.sosStateHe(m.kind)} · נשלח ${agoHe(m.at, now)}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(if (d.internet) "✓ הגיע לאינטרנט (הצ'אט המשפחתי)" else if (online) "⏳ שולח לאינטרנט…" else "✗ אין אינטרנט", fontSize = 13.sp)
            Text(
                if (d.reached.isNotEmpty()) "✓ הגיע ל-${d.reached.size} טלפונים: " + d.reached.joinToString(", ")
                else if (peers > 0) "⏳ מחובר ל-$peers טלפונים, מחכה לאישור" else "✗ אין טלפונים קרובים כרגע (מנסה שוב לבד)",
                fontSize = 13.sp
            )
            if (d.missing.isNotEmpty() && (waiting > 20_000 || d.nobody)) {
                Text("עוד לא אישרו: " + d.missing.joinToString(", "), fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                if (waiting > 60_000 && !d.internet) {
                    OutlinedButton(onClick = onShare, modifier = Modifier.fillMaxWidth()) { Text("↗ שליחה באפליקציה אחרת") }
                }
            }
        }
    }
}
