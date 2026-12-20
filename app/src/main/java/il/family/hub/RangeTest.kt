package il.family.hub

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.content.pm.PackageManager
import android.location.Location
import android.os.BatteryManager
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Range test for talking without a network: two phones open this screen, one stays, the other walks away, and each
 * shows how far every radio way still gets through. It measures the idea of "shouting" (connectionless Bluetooth
 * broadcasts that anyone in range hears, no pairing or handshake) on the family's own phones, in two ways:
 * ordinary Bluetooth (1M) and long-range Bluetooth (LE Coded), plus the battery used. Nothing is saved or uploaded.
 *
 * Each phone broadcasts 15 bytes once a second under the test company id 0xFFFF: "FH", the way (1 or 2), its tag,
 * a counter, and its position encrypted with the family key (AES-CTR), so only the family can read where it is.
 */
object RangeProbe {
    const val COMPANY = 0xFFFF
    const val AWARE_SERVICE = "il.family.hub.range"
    private val MAGIC = byteArrayOf('F'.code.toByte(), 'H'.code.toByte())

    data class Caps(val coded: Boolean, val extended: Boolean, val aware: Boolean, val direct: Boolean)

    fun caps(ctx: Context): Caps {
        val a = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        val pm = ctx.packageManager
        return Caps(
            coded = a?.isLeCodedPhySupported == true, extended = a?.isLeExtendedAdvertisingSupported == true,
            aware = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE), direct = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        )
    }

    /** A short id for this phone, the same every time (shown big, so people know which phone is which). */
    fun tag(ctx: Context): Int {
        val p = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
        var t = p.getInt("range_tag", 0)
        if (t == 0) { t = (java.security.SecureRandom().nextInt(0xFFFE) + 1); p.edit().putInt("range_tag", t).apply() }
        return t
    }

    fun tagText(t: Int) = "%04X".format(t)

    private fun cipher(key: ByteArray, mode: Int, way: Int, tag: Int, seq: Int): Cipher {
        val k = MessageDigest.getInstance("SHA-256").digest(key + "range".toByteArray()).copyOf(16)
        val iv = ByteBuffer.allocate(16).put(way.toByte()).putShort(tag.toShort()).putShort(seq.toShort()).array()
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, SecretKeySpec(k, "AES"), IvParameterSpec(iv)) }
    }

    fun encode(key: ByteArray?, way: Int, tag: Int, seq: Int, loc: Location?): ByteArray {
        // Position + its accuracy in meters (capped at 255), so the other phone knows when a distance is real.
        val pos = ByteBuffer.allocate(9)
        if (loc != null && key != null) pos.putInt((loc.latitude * 1e7).toInt()).putInt((loc.longitude * 1e7).toInt()).put(loc.accuracy.toInt().coerceIn(0, 255).toByte())
        else pos.putInt(Int.MIN_VALUE).putInt(Int.MIN_VALUE).put(-1)
        val p = if (key != null) cipher(key, Cipher.ENCRYPT_MODE, way, tag, seq).doFinal(pos.array()) else pos.array()
        return ByteBuffer.allocate(16).put(MAGIC).put(way.toByte()).putShort(tag.toShort()).putShort(seq.toShort()).put(p).array()
    }

    data class Heard(val way: Int, val tag: Int, val seq: Int, val lat: Double?, val lon: Double?, val acc: Int = 255)

    /** GPS good enough (meters) for a distance between two phones to mean anything. Indoors it is often far worse. */
    const val GOOD_GPS = 20

    fun decode(key: ByteArray?, b: ByteArray?): Heard? {
        if (b == null || b.size < 15 || b[0] != MAGIC[0] || b[1] != MAGIC[1]) return null
        val bb = ByteBuffer.wrap(b)
        bb.position(2)
        val way = bb.get().toInt()
        val tag = bb.short.toInt() and 0xFFFF
        val seq = bb.short.toInt() and 0xFFFF
        val enc = ByteArray(if (b.size >= 16) 9 else 8).also { bb.get(it) }
        val plain = if (key != null) try { cipher(key, Cipher.DECRYPT_MODE, way, tag, seq).doFinal(enc) } catch (_: Exception) { return Heard(way, tag, seq, null, null) } else enc
        val pb = ByteBuffer.wrap(plain)
        val la = pb.int; val lo = pb.int
        val ok = la != Int.MIN_VALUE && la in -900_000_000..900_000_000 && lo in -1_800_000_000..1_800_000_000
        val acc = if (plain.size >= 9) plain[8].toInt() and 0xFF else 255
        return Heard(way, tag, seq, if (ok) la / 1e7 else null, if (ok) lo / 1e7 else null, acc)
    }
}

/** What was heard from one phone over one way. */
private class Track {
    var first = -1; var last = -1; var unique = 0; var lastAt = 0L; var rssi = 0; var farthest = 0f
    val seen = HashSet<Int>()
    fun add(seq: Int, rssi: Int, dist: Float?) {
        // The other phone reopened its screen: its counter starts again, so start this count again too.
        if (first >= 0 && ((last - seq) and 0xFFFF) in 50..32767) { first = -1; last = -1; unique = 0; seen.clear() }
        if (seen.add(seq)) {
            unique++
            if (first < 0) first = seq
            if (last < 0 || ((seq - last) and 0xFFFF) < 32768) last = seq
        }
        this.rssi = rssi; lastAt = System.currentTimeMillis()
        if (dist != null && dist > farthest) farthest = dist
    }
    fun rate(): Int {
        if (first < 0) return 0
        val span = ((last - first) and 0xFFFF) + 1
        return (unique * 100 / span).coerceAtMost(100)
    }
}

private class Peer { val ways = HashMap<Int, Track>(); var lat: Double? = null; var lon: Double? = null; var acc = 255; var posAt = 0L }

@SuppressLint("MissingPermission")
@Composable
fun RangeTestScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var permTick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val allowed = remember(permTick) { Sos.meshAllowed(ctx) }
    val caps = remember { RangeProbe.caps(ctx) }
    val tag = remember { RangeProbe.tag(ctx) }
    val key = remember { Sos.key(ctx) }
    val peers = remember { HashMap<Int, Peer>() }
    var myLoc by remember { mutableStateOf<Location?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    var running by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf("") }
    // What the radio is doing, so a screenshot tells why two phones do not see each other.
    var heardAny by remember { mutableIntStateOf(0) }
    var heardOurs by remember { mutableIntStateOf(0) }
    var heardOther by remember { mutableIntStateOf(0) }
    val sending = remember { androidx.compose.runtime.mutableStateMapOf<Int, String>() }
    val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    var batStart by remember { mutableIntStateOf(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)) }
    var startAt by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) { if (!allowed) ask.launch(Sos.meshPermissions()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick = System.currentTimeMillis() } }

    DisposableEffect(allowed, running) {
        view.keepScreenOn = true
        if (!allowed || !running) return@DisposableEffect onDispose { view.keepScreenOn = false }
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) { problem = "הבלוטות' כבוי. מדליקים ופותחים שוב."; return@DisposableEffect onDispose { view.keepScreenOn = false } }
        problem = ""
        // Position every 2 seconds (GPS), to know the distance between the phones.
        val fused = LocationServices.getFusedLocationProviderClient(ctx)
        val locCb = object : LocationCallback() { override fun onLocationResult(r: LocationResult) { r.lastLocation?.let { myLoc = it } } }
        try {
            fused.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000).build(), locCb, Looper.getMainLooper())
        } catch (_: Exception) { }

        // Listen to everything: ordinary and long-range broadcasts.
        val scanner = adapter.bluetoothLeScanner
        val addrs = HashSet<String>()
        fun record(h: RangeProbe.Heard, way: Int, rssi: Int) {
            if (h.tag == tag) { heardOurs++; return }
            heardOther++
            val p = peers.getOrPut(h.tag) { Peer() }
            if (h.lat != null && h.lon != null) { p.lat = h.lat; p.lon = h.lon; p.acc = h.acc; p.posAt = System.currentTimeMillis() }
            val me = myLoc
            val dist = if (me != null && p.lat != null && me.accuracy <= RangeProbe.GOOD_GPS && p.acc <= RangeProbe.GOOD_GPS) FloatArray(1).also { Location.distanceBetween(me.latitude, me.longitude, p.lat!!, p.lon!!, it) }[0] else null
            p.ways.getOrPut(way) { Track() }.add(h.seq, rssi, dist)
        }
        val scanCb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                if (addrs.add(r.device.address)) heardAny = addrs.size
                val h = RangeProbe.decode(key, r.scanRecord?.getManufacturerSpecificData(RangeProbe.COMPANY)) ?: return
                // The way it really came in (the phone's radio says which), not only what the sender meant.
                record(h, if (r.primaryPhy == BluetoothDevice.PHY_LE_CODED) 2 else 1, r.rssi)
            }
            override fun onScanFailed(errorCode: Int) { problem = "ההאזנה נכשלה (קוד $errorCode)" }
        }
        // No hardware filter: some phones' filters drop these broadcasts. The screen is on, so an open scan is allowed,
        // and every packet is checked here. Long-range listening needs extended scanning; else ordinary only.
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).apply {
            if (caps.extended) setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }.build()
        try { scanner?.startScan(emptyList<ScanFilter>(), settings, scanCb) } catch (e: Exception) {
            try { scanner?.startScan(scanCb) } catch (e2: Exception) { problem = "ההאזנה נכשלה: ${e2.message}" }
        }

        // Shout on each way this phone has, once a second with a new counter and position.
        val advertiser = adapter.bluetoothLeAdvertiser
        val sets = HashMap<Int, AdvertisingSet>()
        val callbacks = mutableListOf<AdvertisingSetCallback>()
        var seq = 0
        fun data(way: Int) = AdvertiseData.Builder().addManufacturerData(RangeProbe.COMPANY, RangeProbe.encode(key, way, tag, seq, myLoc)).build()
        val ways = buildList { add(1); if (caps.coded && caps.extended) add(2) }
        for (way in ways) {
            val params = AdvertisingSetParameters.Builder().setConnectable(false).setScannable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).apply {
                    if (way == 1) setLegacyMode(true)
                    else { setLegacyMode(false); setPrimaryPhy(BluetoothDevice.PHY_LE_CODED); setSecondaryPhy(BluetoothDevice.PHY_LE_CODED) }
                }.build()
            val cb = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                    if (set != null && status == ADVERTISE_SUCCESS) { sets[way] = set; sending[way] = "✓" }
                    else { sending[way] = "✗ קוד $status"; problem = "השידור ${if (way == 2) "לטווח ארוך" else "הרגיל"} לא התחיל (קוד $status)" }
                }
            }
            callbacks += cb
            sending[way] = "⏳"
            try { advertiser?.startAdvertisingSet(params, data(way), null, null, null, cb) } catch (e: Exception) { problem = "השידור נכשל: ${e.message}" }
        }
        val handler = android.os.Handler(Looper.getMainLooper())

        // Wi-Fi between phones (Wi-Fi Aware): no router, no internet. Every phone publishes and subscribes to one
        // service; each phone it finds gets a small message every second. A message that arrives = heard over Wi-Fi.
        val aware = if (caps.aware) ctx.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager else null
        var awareSession: WifiAwareSession? = null
        var subSession: SubscribeDiscoverySession? = null
        val awarePeers = LinkedHashSet<PeerHandle>()
        var msgId = 0
        if (aware != null) {
            if (!aware.isAvailable) sending[3] = "✗ צריך להדליק Wi-Fi"
            else try {
                sending[3] = "⏳"
                aware.attach(object : AttachCallback() {
                    override fun onAttached(session: WifiAwareSession) {
                        awareSession = session
                        val heardCb = { msg: ByteArray? -> RangeProbe.decode(key, msg)?.let { record(it, 3, 0) }; Unit }
                        session.publish(PublishConfig.Builder().setServiceName(RangeProbe.AWARE_SERVICE).build(), object : DiscoverySessionCallback() {
                            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) { heardCb(message) }
                        }, handler)
                        session.subscribe(SubscribeConfig.Builder().setServiceName(RangeProbe.AWARE_SERVICE).build(), object : DiscoverySessionCallback() {
                            override fun onSubscribeStarted(s: SubscribeDiscoverySession) { subSession = s; sending[3] = "✓" }
                            override fun onServiceDiscovered(peer: PeerHandle, info: ByteArray?, filter: MutableList<ByteArray>?) { awarePeers += peer }
                            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) { heardCb(message) }
                            override fun onSessionConfigFailed() { sending[3] = "✗ לא התחיל" }
                        }, handler)
                    }
                    override fun onAttachFailed() { sending[3] = "✗ לא התחיל" }
                }, handler)
            } catch (e: Exception) { sending[3] = "✗ ${e.message ?: "שגיאה"}" }
        }

        // Wi-Fi Direct without connecting: each phone publishes a tiny service record (DNS-SD TXT) with its message,
        // and phones searching nearby read it. No pairing, no "accept connection?" prompt. Updated every 5 seconds
        // (each update is a new counter), searching restarted every 10 seconds (Android stops it after a while).
        val p2p = if (caps.direct) ctx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager else null
        val p2pCh = p2p?.initialize(ctx, Looper.getMainLooper(), null)
        var p2pSeq = 0
        val noop = object : WifiP2pManager.ActionListener { override fun onSuccess() {}; override fun onFailure(reason: Int) {} }
        if (p2p != null && p2pCh != null) try {
            sending[4] = "⏳"
            p2p.setDnsSdResponseListeners(p2pCh, { _, _, _ -> }, { _, txt, _ ->
                txt["d"]?.let { d -> try { RangeProbe.decode(key, android.util.Base64.decode(d, android.util.Base64.NO_WRAP))?.let { record(it, 4, 0) } } catch (_: Exception) { } }
            })
            p2p.addServiceRequest(p2pCh, WifiP2pDnsSdServiceRequest.newInstance(), noop)
        } catch (e: Exception) { sending[4] = "✗ ${e.message ?: "שגיאה"}" }
        fun p2pPublish() {
            if (p2p == null || p2pCh == null) return
            p2pSeq = (p2pSeq + 1) and 0xFFFF
            val d = android.util.Base64.encodeToString(RangeProbe.encode(key, 4, tag, p2pSeq, myLoc), android.util.Base64.NO_WRAP)
            val info = WifiP2pDnsSdServiceInfo.newInstance("fh", "_fhrange._udp", mapOf("d" to d))
            try {
                p2p.clearLocalServices(p2pCh, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        p2p.addLocalService(p2pCh, info, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() { sending[4] = "✓" }
                            override fun onFailure(reason: Int) { sending[4] = if (reason == WifiP2pManager.BUSY) "⏳" else "✗ קוד $reason" }
                        })
                    }
                    override fun onFailure(reason: Int) {}
                })
            } catch (e: Exception) { sending[4] = "✗ ${e.message ?: "שגיאה"}" }
        }
        fun p2pSearch() { try { if (p2p != null && p2pCh != null) p2p.discoverServices(p2pCh, noop) } catch (_: Exception) { } }
        var ticks = 0

        val bump = object : Runnable {
            override fun run() {
                seq = (seq + 1) and 0xFFFF
                for ((w, s) in sets) try { s.setAdvertisingData(data(w)) } catch (_: Exception) { }
                if (ticks % 5 == 0) p2pPublish()
                if (ticks % 10 == 0) p2pSearch()
                ticks++
                subSession?.let { ss ->
                    val msg = RangeProbe.encode(key, 3, tag, seq, myLoc)
                    for (peer in awarePeers) try { ss.sendMessage(peer, msgId++, msg) } catch (_: Exception) { }
                }
                handler.postDelayed(this, 1_000)
            }
        }
        handler.postDelayed(bump, 1_000)

        onDispose {
            view.keepScreenOn = false
            handler.removeCallbacks(bump)
            try { scanner?.stopScan(scanCb) } catch (_: Exception) { }
            for (cb in callbacks) try { advertiser?.stopAdvertisingSet(cb) } catch (_: Exception) { }
            try { awareSession?.close() } catch (_: Exception) { }
            if (p2p != null && p2pCh != null) try {
                p2p.clearLocalServices(p2pCh, noop); p2p.clearServiceRequests(p2pCh, noop); p2p.stopPeerDiscovery(p2pCh, noop)
                if (android.os.Build.VERSION.SDK_INT >= 27) p2pCh.close()
            } catch (_: Exception) { }
            try { fused.removeLocationUpdates(locCb) } catch (_: Exception) { }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📡 בדיקת טווח", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("סגירה") }
                }
                Text(
                    "1. פותחים את המסך הזה בשני טלפונים או יותר.\n2. אחד נשאר במקום, השני מתרחק לאט, עם המסך דולק.\n" +
                        "3. רואים עד איזה מרחק כל דרך עובדת. כדאי לבדוק גם בחוץ וגם בתוך הבית.",
                    fontSize = 14.sp
                )
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("הטלפון הזה: ${RangeProbe.tagText(tag)}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("בלוטות' לטווח ארוך: " + if (caps.coded && caps.extended) "✓ יש" else "✗ אין בטלפון הזה", fontSize = 14.sp)
                        Text("Wi-Fi ישיר: " + (if (caps.direct) "✓ יש" else "✗ אין") + " · Wi-Fi Aware: " + (if (caps.aware) "✓ יש" else "✗ אין"), fontSize = 14.sp)
                        Text("מיקום: " + (myLoc?.let { "✓ דיוק ${it.accuracy.toInt()} מ'" } ?: "⏳ מחכה ל-GPS"), fontSize = 14.sp)
                        if (key == null) Text("❗ אין מפתח משפחתי בטלפון: המרחק לא יוצג. פותחים את האפליקציה פעם אחת עם אינטרנט.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                        val mins = (tick - startAt).coerceAtLeast(0) / 60_000.0
                        val used = batStart - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                        Text(
                            "סוללה: ירדה $used% ב-${mins.toInt()} דק'" + if (mins >= 10) " (כ-${(used * 60 / mins).toInt()}% לשעה, עם מסך דולק)" else " (המדידה אמינה אחרי 10 דקות)",
                            fontSize = 14.sp
                        )
                    }
                }
                Text(
                    "משדר: רגיל ${sending[1] ?: "—"}" + (if (caps.coded && caps.extended) " · ארוך ${sending[2] ?: "—"}" else "") +
                        (if (caps.aware) " · Aware ${sending[3] ?: "—"}" else "") +
                        (if (caps.direct) " · Wi-Fi ישיר ${sending[4] ?: "—"}" else "") +
                        "\nשומע: $heardAny מכשירי בלוטות' סביב · התקבלו $heardOther הודעות מהמשפחה",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!allowed) Button(onClick = { ask.launch(Sos.meshPermissions()) }) { Text("אישור בלוטות' ומיקום") }
                if (problem.isNotEmpty()) Text("❗ $problem", color = MaterialTheme.colorScheme.error, fontSize = 14.sp)

                if (peers.isEmpty()) Text("⏳ מחפש טלפונים אחרים עם המסך הזה פתוח…", fontSize = 15.sp)
                for ((t, p) in peers.toList().sortedBy { it.first }) {
                    val me = myLoc
                    val dist = if (me != null && p.lat != null && me.accuracy <= RangeProbe.GOOD_GPS && p.acc <= RangeProbe.GOOD_GPS) FloatArray(1).also { Location.distanceBetween(me.latitude, me.longitude, p.lat!!, p.lon!!, it) }[0] else null
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("טלפון ${RangeProbe.tagText(t)}" + (dist?.let { " · ${it.toInt()} מ' ממני" } ?: " · מרחק לא ידוע (GPS לא מדויק)"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            for ((way, label) in listOf(1 to "בלוטות' רגיל", 2 to "בלוטות' לטווח ארוך", 3 to "Wi-Fi Aware", 4 to "Wi-Fi ישיר")
                                .filter { (w, _) -> (w != 3 || caps.aware) && (w != 4 || caps.direct) }) {
                                val tr = p.ways[way]
                                if (tr == null) { Text("$label: עוד לא נשמע", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); continue }
                                val ago = ((tick - tr.lastAt) / 1000).coerceAtLeast(0)
                                val live = ago <= if (way == 4) 30 else 5
                                Text(
                                    (if (live) "✓ " else "✗ ") + "$label: " + (if (live) "נשמע עכשיו" else "לא נשמע $ago שנ'") +
                                        (if (way >= 3) "" else " · אות ${tr.rssi}") + " · הגיעו ${tr.rate()}%" + (if (tr.farthest > 0) " · הכי רחוק ${tr.farthest.toInt()} מ'" else ""),
                                    fontSize = 14.sp, color = if (live) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { peers.clear(); batStart = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY); startAt = System.currentTimeMillis() }) { Text("איפוס") }
                    OutlinedButton(onClick = { running = !running }) { Text(if (running) "⏸ עצירה" else "▶ המשך") }
                }
                Text(
                    "המסך משדר כל שנייה הודעה קטנה בלי חיבור (״צעקה״), והמיקום בה מוצפן במפתח המשפחתי. שום דבר לא נשמר ולא עולה לאינטרנט. " +
                        "אות: מספר קרוב ל-0 = חזק, ‎-100 = חלש. ״הגיעו״: כמה מההודעות נקלטו.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
