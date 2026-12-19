package il.family.hub

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import il.family.hub.data.AppDb
import il.family.hub.sched.SOS_TTL
import il.family.hub.sched.SosMsg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.UUID

/**
 * Bluetooth tags for children without a phone (cheap "iTag" anti-lost tags: a static address, a button, a buzzer).
 * Any family phone sees how close a tag is (hot/cold from the signal), makes it beep, and in emergency mode reports
 * where it saw it, so the child shows on the emergency screen like everyone else. The family's tags (address → child)
 * are kept in config/emergency.tags. Tags that change their address for privacy (AirTag, Find Hub, SmartTag) cannot
 * be followed by an app and are not supported.
 */
object Tags {
    data class Seen(val rssi: Int, val at: Long)

    /** Tag address → child's name. */
    val known = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Tag address → last signal heard. */
    val seen = MutableStateFlow<Map<String, Seen>>(emptyMap())
    /** Tag-like devices nearby while adding a tag (address → name, signal). */
    val candidates = MutableStateFlow<Map<String, Pair<String, Int>>>(emptyMap())
    val beepState = MutableStateFlow("")

    private val ALERT_SERVICE = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb")
    private val ALERT_LEVEL = UUID.fromString("00002a06-0000-1000-8000-00805f9b34fb")
    private val KEY_SERVICE = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    private var scanning: ScanCallback? = null
    private val reported = HashMap<String, Long>()

    private fun p(ctx: Context) = ctx.getSharedPreferences("sos", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (known.value.isNotEmpty()) return
        try {
            val o = org.json.JSONObject(p(ctx).getString("tags", "{}")!!)
            known.value = o.keys().asSequence().associateWith { o.getString(it) }
        } catch (_: Exception) { }
    }

    fun save(ctx: Context, m: Map<String, String>) {
        known.value = m
        p(ctx).edit().putString("tags", org.json.JSONObject(m).toString()).apply()
    }

    suspend fun add(ctx: Context, mac: String, child: String): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("emergency").set(mapOf("tags" to mapOf(mac to child.trim())), SetOptions.merge()).await()
            save(ctx, known.value + (mac to child.trim())); null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    suspend fun remove(ctx: Context, mac: String) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            fam.collection("config").document("emergency").update(FieldPath.of("tags", mac), FieldValue.delete()).await()
            save(ctx, known.value - mac)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** "Hot or cold" from the signal: rough, but enough to walk towards the child. */
    fun closeness(s: Seen?, now: Long): String = when {
        s == null || now - s.at > 30_000 -> "לא נקלט"
        s.rssi > -55 -> "🔥 ממש צמוד"
        s.rssi > -70 -> "🟠 קרוב (כמה מטרים)"
        s.rssi > -85 -> "🟡 בסביבה"
        else -> "🔵 רחוק, האות חלש"
    }

    private fun looksLikeTag(r: ScanResult): Boolean {
        val name = (try { r.scanRecord?.deviceName } catch (_: Exception) { null }).orEmpty()
        val uuids = r.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
        return name.contains("tag", true) || KEY_SERVICE in uuids || ALERT_SERVICE in uuids
    }

    /**
     * Listens for tags. [pairing]: every tag-like device (to add one); else only the family's tags.
     * [lowPower] in the background. [report]: tell the family where a tag was seen (emergency mode).
     */
    @SuppressLint("MissingPermission")
    fun startScan(ctx: Context, pairing: Boolean = false, lowPower: Boolean = false, report: Boolean = false, fast: Boolean = false) {
        stopScan(ctx)
        load(ctx)
        val scanner = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner ?: return
        if (!Sos.meshAllowed(ctx)) return
        if (!pairing && known.value.isEmpty()) return
        val app = ctx.applicationContext
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) = handle(r)
            override fun onBatchScanResults(list: MutableList<ScanResult>) = list.forEach { handle(it) }
            fun handle(r: ScanResult) {
                val mac = r.device.address
                val now = System.currentTimeMillis()
                if (mac in known.value) {
                    seen.value = seen.value + (mac to Seen(r.rssi, now))
                    if (report) tellFamily(app, mac)
                }
                if (pairing && looksLikeTag(r)) {
                    val name = (try { r.scanRecord?.deviceName } catch (_: Exception) { null }) ?: "תג"
                    candidates.value = candidates.value + (mac to (name to r.rssi))
                }
            }
        }
        val filters = if (pairing) emptyList() else known.value.keys.map { ScanFilter.Builder().setDeviceAddress(it).build() }
        val settings = ScanSettings.Builder()
            .setScanMode(
                when {
                    pairing || fast -> ScanSettings.SCAN_MODE_LOW_LATENCY
                    lowPower -> ScanSettings.SCAN_MODE_LOW_POWER
                    else -> ScanSettings.SCAN_MODE_BALANCED
                }
            ).build()
        try { scanner.startScan(filters, settings, cb); scanning = cb } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    fun stopScan(ctx: Context) {
        val cb = scanning ?: return
        scanning = null
        try { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) { }
    }

    /** Background listening that fits the emergency mode: full = report where tags are; outing = the same, saving battery. */
    fun background(ctx: Context) {
        when {
            Sos.mode.value == "full" -> startScan(ctx, report = true)
            Sos.outing() -> startScan(ctx, lowPower = true, report = true)
            else -> stopScan(ctx)
        }
    }

    /** In emergency mode or an outing: "the child's tag was heard near me" (at most once in 4 minutes per tag). */
    private fun tellFamily(ctx: Context, mac: String) {
        val now = System.currentTimeMillis()
        if (now - (reported[mac] ?: 0L) < 4 * 60_000L) return
        reported[mac] = now
        val child = known.value[mac] ?: return
        val loc = Sos.myLoc.value
        val m = SosMsg(
            UUID.randomUUID().toString().replace("-", "").take(14), child, "loc", "🏷 התג נקלט ליד ${Sos.me(ctx)}",
            loc?.latitude, loc?.longitude, loc?.accuracy?.toInt() ?: 0, now, SOS_TTL
        )
        Sos.relayOwn(ctx, m)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        else { ch.value = value; ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; g.writeCharacteristic(ch) }
    }

    /** Makes the tag beep (or stop): a short Bluetooth connection, then it lets go. */
    @SuppressLint("MissingPermission")
    fun beep(ctx: Context, mac: String, on: Boolean = true) {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        val dev: BluetoothDevice = try { adapter.getRemoteDevice(mac) } catch (_: Exception) { return }
        beepState.value = "מתחבר לתג…"
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
                else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    if (beepState.value == "מתחבר לתג…") beepState.value = "התג לא ענה. קרבו אותו או לחצו עליו פעם אחת"
                    g.close()
                }
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val ch = g.getService(ALERT_SERVICE)?.getCharacteristic(ALERT_LEVEL)
                if (ch == null) { beepState.value = "התג הזה לא יודע לצפצף"; g.disconnect(); return }
                write(g, ch, byteArrayOf(if (on) 2 else 0))
                beepState.value = if (on) "🔔 התג מצפצף" else "התג הושתק"
                bgScope.launch { delay(1_500); try { g.disconnect() } catch (_: Exception) { } }
            }
        }
        try { dev.connectGatt(ctx.applicationContext, false, cb, BluetoothDevice.TRANSPORT_LE) } catch (_: Exception) { beepState.value = "חסרה הרשאת בלוטות'" }
    }
}

/** The family's tags on the emergency screen: hot/cold for each, and a beep button. */
@Composable
fun TagsSection() {
    val ctx = LocalContext.current
    val known by Tags.known.collectAsState()
    val seen by Tags.seen.collectAsState()
    val state by Tags.beepState.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { Tags.load(ctx); while (true) { delay(1_000); now = System.currentTimeMillis() } }
    DisposableEffect(known.keys) {
        Tags.startScan(ctx, fast = true, report = Sos.mode.value == "full" || Sos.outing())
        onDispose { Tags.background(ctx) }
    }
    if (known.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("🏷 תגים", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        for ((mac, child) in known) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(child, fontWeight = FontWeight.SemiBold)
                Text(Tags.closeness(seen[mac], now), fontSize = 13.sp)
            }
            OutlinedButton(onClick = { Tags.beep(ctx, mac) }) { Text("🔔 צפצוף") }
        }
        if (state.isNotBlank()) Text(state, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("מתקרבים ←→ האות מתחזק. ״🔔״ עובד כשהתג במרחק של עד עשרות מטרים.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Settings: add a tag (press its button and hold it next to the phone), name it for a child, test the beep. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagsCard(canEdit: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDb.get(ctx) }
    val members by db.members().all().collectAsState(initial = emptyList())
    LaunchedEffect(Unit) { Tags.load(ctx) }
    val known by Tags.known.collectAsState()
    val state by Tags.beepState.collectAsState()
    var adding by remember { mutableStateOf(false) }
    SectionCard("תגים לילדים בלי טלפון", "🏷") {
        Text(
            "תג בלוטות' קטן על הילד: כל טלפון של המשפחה מראה כמה הוא קרוב (חם/קר) ויכול לגרום לו לצפצף. במצב חירום, טלפון שקולט את התג מדווח איפה הוא.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("מתאים: תגי ״iTag״ פשוטים (כפתור + זמזם). תגים של Apple, גוגל או סמסונג לא מתאימים, כי הם מחליפים כתובת.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((mac, child) in known) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🏷 $child", modifier = Modifier.weight(1f))
            TextButton(onClick = { Tags.beep(ctx, mac) }) { Text("🔔") }
            if (canEdit) TextButton(onClick = { scope.launch { Tags.remove(ctx, mac) } }) { Text("הסרה", color = MaterialTheme.colorScheme.error) }
        }
        if (state.isNotBlank()) Text(state, fontSize = 12.sp)
        if (canEdit) OutlinedButton(onClick = { adding = true }) { Text("➕ הוספת תג") }
    }
    if (adding) {
        val cands by Tags.candidates.collectAsState()
        var picked by remember { mutableStateOf<String?>(null) }
        var child by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf("") }
        DisposableEffect(Unit) {
            Tags.candidates.value = emptyMap()
            Tags.startScan(ctx, pairing = true)
            onDispose { Tags.background(ctx) }
        }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("🏷 הוספת תג") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. לוחצים פעם אחת על הכפתור בתג ומחזיקים אותו צמוד לטלפון.", fontSize = 14.sp)
                    Text("2. בוחרים את התג (הראשון ברשימה הוא הכי קרוב), ואז את הילד.", fontSize = 14.sp)
                    if (!Sos.meshAllowed(ctx)) Text("❗ צריך קודם לאשר בלוטות' (הגדרות ← מצב חירום ← אישור)", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    if (cands.isEmpty()) Text("מחפש תגים…", fontSize = 13.sp)
                    for ((mac, nr) in cands.entries.sortedByDescending { it.value.second }.take(5)) Row(
                        Modifier.fillMaxWidth().clickable { picked = mac }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text((if (picked == mac) "✓ " else "") + nr.first, fontWeight = if (picked == mac) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                        Text("אות ${nr.second}", fontSize = 12.sp)
                    }
                    if (picked != null) {
                        TextButton(onClick = { Tags.beep(ctx, picked!!) }) { Text("🔔 בדיקה: לצפצף") }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (m in members.filter { it.role == "child" }) FilterChip(selected = child == m.name, onClick = { child = m.name }, label = { Text(m.name) })
                        }
                    }
                    if (msg.isNotBlank()) Text(msg, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                }
            },
            confirmButton = {
                Button(enabled = picked != null && child.isNotBlank(), onClick = {
                    scope.launch { msg = Tags.add(ctx, picked!!, child) ?: ""; if (msg.isBlank()) adding = false }
                }) { Text("שמירה") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("ביטול") } }
        )
    }
}
