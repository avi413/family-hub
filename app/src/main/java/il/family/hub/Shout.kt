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
import android.os.Handler
import android.os.Looper
import il.family.hub.sched.SOS_TTL
import il.family.hub.sched.ShoutCodec
import il.family.hub.sched.SosCrypto
import il.family.hub.sched.SosMsg
import il.family.hub.sched.SosRouter
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Talking without a network by shouting: each message goes out as a Bluetooth broadcast that every phone in range
 * hears, with no connection (see [ShoutCodec]). Every phone with the app shouts on what it hears (family messages
 * after reading them, other families' messages unread), so a message hops from phone to phone.
 *
 * It works next to the Nearby connections of [Mesh]: both feed [Sos.fromMesh], which drops repeats by message id
 * and passes each message on through both, and uploads it to the family chat as soon as some phone has internet.
 *
 * Battery: the radio only shouts while there is something to say (each message for a while, then it goes quiet), and
 * listens gently in standby. Needs Bluetooth extended advertising (most phones since about 2018); older phones still
 * talk through [Mesh].
 */
@SuppressLint("MissingPermission")
object Shout {
    private const val COMPANY = 0xFFFF
    private const val OWN_MS = 30 * 60_000L
    private const val RELAY_MS = 10 * 60_000L
    private const val SEEN_MS = 3 * 60_000L
    private const val TURN_MS = 1_000L

    /** Family members heard by shouting in the last 10 minutes (name → when). */
    val heard = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Messages being shouted now (mine and ones passed on). */
    val sending = MutableStateFlow(0)
    /** Phones of other families heard (their messages passed on unread). */
    val others = MutableStateFlow(0)
    /** False when this phone cannot shout (no extended Bluetooth advertising): it still talks through [Mesh]. */
    val able = MutableStateFlow(true)

    /** [fresh] = new now (not a re-shout for a phone that just showed up): it goes out first, see [tick]. */
    private class Item(val bytes: ByteArray, var until: Long, val added: Long = System.currentTimeMillis(), val fresh: Boolean = true)
    private const val FRESH_MS = 90_000L
    private const val BACKLOG_MS = 2 * 60_000L

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedHashMap<String, Item>()
    private val foreignSeen = SosRouter(2000)
    private val otherTags = HashSet<String>()
    private var running = false
    private val pending = ArrayList<SosMsg>()
    private var here: ByteArray? = null
    private var hereAt = 0L
    private var lowPower = false
    private var key: ByteArray? = null
    private var set: AdvertisingSet? = null
    private var setStarting = false
    private var turn = 0
    private var maxBytes = ShoutCodec.MAX_BYTES

    fun start(ctx: Context, lowPower: Boolean) {
        app = ctx.applicationContext
        main.post {
            if (running && this.lowPower == lowPower) return@post
            if (running) stopNow()
            this.lowPower = lowPower
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter == null || !adapter.isEnabled || !Sos.meshAllowed(app)) return@post
            val ext = adapter.isLeExtendedAdvertisingSupported
            able.value = ext
            maxBytes = if (ext) minOf(ShoutCodec.MAX_BYTES, adapter.leMaximumAdvertisingDataLength - 4) else 0
            key = Sos.key(app)
            running = true
            val waiting = pending.toList(); pending.clear()
            for (m in waiting) broadcast(m)
            listen(adapter, ext)
            main.postDelayed(tick, TURN_MS)
        }
    }

    fun stop() { main.post { stopNow() } }

    private fun stopNow() {
        if (!running) return
        running = false
        main.removeCallbacks(tick)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        try { adapter?.bluetoothLeScanner?.let { s -> s.stopScan(filtered); s.stopScan(open) } } catch (_: Exception) { }
        quiet(adapter)
    }

    /** Shouts one of our family's messages (mine or passed on). Repeats of the same message only keep it going. */
    fun broadcast(m: SosMsg, backlog: Boolean = false) {
        if (m.ttl < 1 || !ShoutCodec.fits(m)) return
        main.post {
            // Not listening yet (it is just starting): kept and shouted as soon as it runs, never dropped.
            if (!running) { if (pending.size < 30) pending += m; return@post }
            val k = key ?: return@post
            if (maxBytes <= 0) return@post
            val until = System.currentTimeMillis() + when {
                backlog -> BACKLOG_MS
                m.kind == "seen" -> SEEN_MS
                m.who.trim().equals(Sos.me(app), true) -> OWN_MS
                else -> RELAY_MS
            }
            queue[m.id]?.let { it.until = maxOf(it.until, until); return@post }
            val p = ShoutCodec.seal(k, m, maxBytes) ?: return@post
            queue[m.id] = Item(p.bytes(), until, fresh = !backlog)
            sending.value = queue.size
        }
    }

    private fun relayForeign(p: ShoutCodec.Packet) {
        if (p.ttl <= 1 || maxBytes <= 0) return
        val b = p.next().bytes()
        if (b.size > maxBytes) return
        queue["x" + p.tagHex + p.id] = Item(b, System.currentTimeMillis() + RELAY_MS)
        sending.value = queue.size
    }

    // ---- listening ----

    private fun listen(adapter: android.bluetooth.BluetoothAdapter, ext: Boolean) {
        val scanner = adapter.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .apply { if (ext) setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED) }.build()
        // Two listeners: one with a filter (Android keeps it running with the screen off) and one without (some
        // phones' filters drop these broadcasts; the range test showed it). Repeats are dropped by message id.
        val f = ScanFilter.Builder().setManufacturerData(COMPANY, byteArrayOf('F'.code.toByte(), 'S'.code.toByte()), byteArrayOf(-1, -1)).build()
        try { scanner.startScan(listOf(f), settings, filtered) } catch (_: Exception) { }
        try { scanner.startScan(emptyList<ScanFilter>(), settings, open) } catch (_: Exception) { }
    }

    private val filtered = object : ScanCallback() { override fun onScanResult(type: Int, r: ScanResult) = got(r) }
    private val open = object : ScanCallback() { override fun onScanResult(type: Int, r: ScanResult) = got(r) }

    // ---- the quiet ear: every phone, also with internet, so a phone without it can reach the family ----

    private fun wakeIntent(ctx: Context) = android.app.PendingIntent.getBroadcast(
        ctx, 7, android.content.Intent(ctx, ShoutWakeReceiver::class.java),
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
    )

    /**
     * Asks Bluetooth itself to watch for this family's shouts (a filter in the chip, the cheapest scan Android has;
     * the app does not even run). A phone with internet that hears one wakes up, carries the message to the cloud and
     * starts helping (relay + "I got it" back to the sender).
     */
    @SuppressLint("MissingPermission")
    fun watch(ctx: Context) {
        val c = ctx.applicationContext
        try {
            val adapter = (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
            if (!adapter.isEnabled || !adapter.isLeExtendedAdvertisingSupported) return
            val scanner = adapter.bluetoothLeScanner ?: return
            val pi = wakeIntent(c)
            try { scanner.stopScan(pi) } catch (_: Exception) { }
            if (!Sos.autoOn(c) || Access.display(c) || !Sos.meshAllowed(c)) return
            val k = Sos.key(c) ?: return
            val tag = SosCrypto.tag(k).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val data = byteArrayOf('F'.code.toByte(), 'S'.code.toByte(), 0, 0) + tag
            val mask = byteArrayOf(-1, -1, 0, 0, -1, -1, -1, -1)
            val f = ScanFilter.Builder().setManufacturerData(COMPANY, data, mask).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED).build()
            scanner.startScan(listOf(f), settings, pi)
        } catch (_: Exception) { }
    }

    private val wakeSeen = SosRouter(500)

    /** The quiet ear heard something (see [watch]). */
    fun wake(ctx: Context, results: List<ScanResult>) {
        if (running) return
        app = ctx.applicationContext
        val k = Sos.key(app) ?: return
        var family = false
        for (r in results) {
            val p = ShoutCodec.read(r.scanRecord?.getManufacturerSpecificData(COMPANY)) ?: continue
            if (p.tagHex != SosCrypto.tag(k) || !wakeSeen.first(p.id)) continue
            val m = p.open(k) ?: continue
            if (m.who.isNotBlank() && !m.who.trim().equals(Sos.me(app), true)) heard.value = heard.value + (m.who.trim() to System.currentTimeMillis())
            if (m.kind == "here") continue
            Sos.load(app); Sos.fromMesh(app, m, "shout")
            if (m.kind != "seen") { lastMsg = System.currentTimeMillis(); family = true }
        }
        // A nearby phone without internet sent a message: this phone starts helping (relay + receipt). A bare
        // "I'm here" does not wake it (that kept phones busy all night); it stops once nobody writes for a while.
        if (family && Sos.mode.value == "off") { Sos.autoRun = true; if (!Sos.start(app, full = false, bg = true)) Sos.autoRun = false }
    }

    /** A family phone was heard in the last 3 minutes. */
    fun nearRecently(now: Long = System.currentTimeMillis()) = now - lastMsg < 3 * 60_000L
    @Volatile private var lastMsg = 0L

    private fun got(r: ScanResult) {
        val p = ShoutCodec.read(r.scanRecord?.getManufacturerSpecificData(COMPANY)) ?: return
        val k = key
        if (k != null && p.tagHex == SosCrypto.tag(k)) {
            val m = p.open(k) ?: return
            if (m.who.isNotBlank() && !m.who.trim().equals(Sos.me(app), true)) {
                val now = System.currentTimeMillis()
                val fresh = heard.value.filterValues { now - it < 10 * 60_000L }
                if (m.who.trim() !in fresh) backlog()
                heard.value = fresh + (m.who.trim() to now)
            }
            if (m.kind == "here") return
            if (m.kind != "seen") lastMsg = System.currentTimeMillis()
            Sos.fromMesh(app, m, "shout")
            return
        }
        // Another family's message: passed on unread.
        if (!foreignSeen.first(p.tagHex + p.id)) return
        if (otherTags.add(p.tagHex)) others.value = otherTags.size
        relayForeign(p)
    }

    /** A family phone just showed up: what was said in the last hour goes out again for it (store and forward). */
    private fun backlog() {
        // Few and short: a long backlog used to fill the queue, and a new message waited minutes for its turn
        // (owner, Dec 2026: 3 minutes between two phones side by side).
        val since = System.currentTimeMillis() - 30 * 60_000L
        for (m in Sos.msgs.value.filter { it.at > since && it.kind != "seen" && it.kind != "loc" }.takeLast(5)) broadcast(m.copy(ttl = SOS_TTL - 1), backlog = true)
    }

    // ---- shouting: one message at a time, a new one every second ----

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            queue.entries.removeAll { it.value.until < now }
            sending.value = queue.size
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            run {
                // Nothing to say: a tiny "I'm here" (name only, sealed), so nearby family phones know who is in range.
                // New messages first: every other turn goes to one written in the last 90 seconds, so a new message
                // is on the air within a second or two however long the queue is.
                val data = if (queue.isEmpty()) presence(now) ?: return@run else {
                    val items = queue.values.toList()
                    val fresh = items.filter { it.fresh && now - it.added < FRESH_MS }
                    turn++
                    if (fresh.isNotEmpty() && turn % 2 == 0) fresh[(turn / 2) % fresh.size].bytes else items[turn % items.size].bytes
                }
                val s = set
                if (s != null) try { s.setAdvertisingData(adv(data)) } catch (_: Exception) { }
                else if (!setStarting) begin(adapter, data)
            }
            main.postDelayed(this, TURN_MS)
        }
    }

    private fun presence(now: Long): ByteArray? {
        // Only a phone without internet says "I'm here" (phones with internet just listen and help).
        if (Sos.online(app)) return null
        // Sealed once and repeated as is: a phone with internet that hears it wakes up once, not every 20 seconds.
        if (here == null) {
            val k = key ?: return null
            val id = java.util.UUID.randomUUID().toString().replace("-", "").take(14)
            here = ShoutCodec.seal(k, SosMsg(id, Sos.me(app), "here", at = now, ttl = 1), maxBytes.coerceAtLeast(60))?.bytes()
            hereAt = now
        }
        return here
    }

    private fun adv(b: ByteArray) = AdvertiseData.Builder().addManufacturerData(COMPANY, b).build()

    private fun begin(adapter: android.bluetooth.BluetoothAdapter?, first: ByteArray) {
        val ad = adapter?.bluetoothLeAdvertiser ?: return
        val params = AdvertisingSetParameters.Builder().setLegacyMode(false).setConnectable(false).setScannable(false)
            .setPrimaryPhy(BluetoothDevice.PHY_LE_1M).setSecondaryPhy(BluetoothDevice.PHY_LE_1M)
            .setInterval(if (lowPower) AdvertisingSetParameters.INTERVAL_MEDIUM else AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build()
        setStarting = true
        try { ad.startAdvertisingSet(params, adv(first), null, null, null, advCb) } catch (_: Exception) { setStarting = false }
    }

    private val advCb = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(s: AdvertisingSet?, txPower: Int, status: Int) {
            setStarting = false
            if (s != null && status == ADVERTISE_SUCCESS) set = s else set = null
        }
        override fun onAdvertisingSetStopped(s: AdvertisingSet?) { set = null }
    }

    private fun quiet(adapter: android.bluetooth.BluetoothAdapter?) {
        if (set != null || setStarting) try { adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(advCb) } catch (_: Exception) { }
        set = null; setStarting = false
    }
}
