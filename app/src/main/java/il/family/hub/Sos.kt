package il.family.hub

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.firebase.auth.FirebaseAuth
import il.family.hub.sched.SOS_TTL
import il.family.hub.sched.SosCrypto
import il.family.hub.sched.SosEnvelope
import il.family.hub.sched.SosMsg
import il.family.hub.sched.SosRouter
import il.family.hub.sched.sosFromJson
import il.family.hub.sched.sosFromMap
import il.family.hub.sched.sosSms
import il.family.hub.sched.sosStateHe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Emergency mode: find and reach family members when the internet or the phone network is down.
 * Every status goes out on every channel at once: the internet (a chat message; Firestore keeps it and sends it
 * when the phone is back online), nearby family phones (Bluetooth/Wi-Fi, relayed phone to phone up to 7 times,
 * encrypted with the family's key) and, by a tap, SMS to the parents. Positions come from GPS, which needs no network.
 */
object Sos {
    val active = MutableStateFlow(false)
    val msgs = MutableStateFlow<List<SosMsg>>(emptyList())
    val myLoc = MutableStateFlow<Location?>(null)
    val problem = MutableStateFlow("")
    val phones = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Who got each of my messages (message id → names; "אינטרנט" once the cloud has it). */
    val acks = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val router = SosRouter()
    private var loaded = false
    private var lastAnswer = 0L

    private fun p(ctx: Context) = ctx.getSharedPreferences("sos", Context.MODE_PRIVATE)
    fun me(ctx: Context) = Sync.deviceName(ctx).trim()

    fun key(ctx: Context): ByteArray? = p(ctx).getString("key", null)?.let { try { Base64.decode(it, Base64.NO_WRAP) } catch (_: Exception) { null } }

    /** Reads the family's emergency key (a parent's phone makes it the first time) and the parents' numbers. */
    suspend fun prepare(ctx: Context) {
        load(ctx)
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val d = fam.collection("config").document("emergency").get().await()
            var k = d.getString("key")
            if (k.isNullOrBlank() && Access.role.value.canEdit()) {
                k = Base64.encodeToString(SosCrypto.newKey(), Base64.NO_WRAP)
                fam.collection("config").document("emergency").set(mapOf("key" to k), com.google.firebase.firestore.SetOptions.merge()).await()
            }
            @Suppress("UNCHECKED_CAST")
            val ph = (d.get("phones") as? Map<String, Any?>).orEmpty().mapNotNull { (n, v) -> (v as? String)?.let { n to it } }.toMap()
            val e = p(ctx).edit()
            if (!k.isNullOrBlank()) e.putString("key", k)
            e.putString("phones", org.json.JSONObject(ph).toString()).apply()
            phones.value = ph
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** A parent's own number, for emergency SMS from the children. */
    suspend fun setPhone(ctx: Context, number: String): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        val clean = number.filter { it.isDigit() || it == '+' }
        return try {
            fam.collection("config").document("emergency")
                .set(mapOf("phones" to mapOf(me(ctx) to clean)), com.google.firebase.firestore.SetOptions.merge()).await()
            prepare(ctx); null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val pr = p(ctx)
        try {
            val a = JSONArray(pr.getString("msgs", "[]"))
            val since = System.currentTimeMillis() - 24 * 3_600_000L
            val list = (0 until a.length()).mapNotNull { sosFromJson(a.getString(it)) }.filter { it.at > since }
            list.forEach { router.first(it.id) }
            msgs.value = list
        } catch (_: Exception) { }
        try {
            val o = org.json.JSONObject(pr.getString("phones", "{}")!!)
            phones.value = o.keys().asSequence().associateWith { o.getString(it) }
        } catch (_: Exception) { }
    }

    private fun record(ctx: Context, m: SosMsg) {
        val list = (msgs.value + m).sortedBy { it.at }.takeLast(300)
        msgs.value = list
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        p(ctx).edit().putString("msgs", a.toString()).apply()
    }

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun locationAllowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The permissions the nearby connection needs on this Android version. */
    fun meshPermissions(): Array<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_ADVERTISE); add(Manifest.permission.BLUETOOTH_CONNECT) }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }.toTypedArray()

    fun meshAllowed(ctx: Context) = meshPermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission")
    private suspend fun position(ctx: Context): Location? {
        myLoc.value?.takeIf { System.currentTimeMillis() - it.time < 3 * 60_000L }?.let { return it }
        if (!locationAllowed(ctx)) return null
        return try {
            LocationServices.getFusedLocationProviderClient(ctx).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
                ?.also { myLoc.value = it }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { myLoc.value }
    }

    /** Builds my message with my position (if known). */
    suspend fun mine(ctx: Context, kind: String, text: String = ""): SosMsg {
        val loc = if (kind == "ask" || kind == "start") null else position(ctx)
        return SosMsg(
            UUID.randomUUID().toString().replace("-", "").take(14), me(ctx), kind, text.trim().take(200),
            loc?.latitude, loc?.longitude, loc?.accuracy?.toInt() ?: 0, System.currentTimeMillis(), SOS_TTL
        )
    }

    /** Sends a status, question or text on every channel that is up. */
    suspend fun send(ctx: Context, kind: String, text: String = ""): SosMsg {
        load(ctx)
        val m = mine(ctx, kind, text)
        router.first(m.id)
        record(ctx, m)
        Mesh.broadcast(m)
        upload(ctx, m, relayed = false)
        return m
    }

    private fun ack(id: String, who: String) {
        acks.value = acks.value + (id to (acks.value[id].orEmpty() + who))
    }

    /** A message from a nearby family phone. */
    fun fromMesh(ctx: Context, m: SosMsg, endpoint: String) {
        if (!router.first(m.id)) return
        if (m.kind == "seen") {
            // A receipt: pass it on so it reaches the sender, never shown as a status.
            ack(m.text, m.who)
            if (m.ttl > 1) Mesh.broadcast(m.copy(ttl = m.ttl - 1), except = endpoint)
            return
        }
        record(ctx, m)
        // Tell the sender that the message got here.
        if (!m.who.equals(me(ctx), true) && m.kind != "loc") {
            val r = SosMsg(UUID.randomUUID().toString().replace("-", "").take(14), me(ctx), "seen", m.id, at = System.currentTimeMillis())
            router.first(r.id)
            Mesh.broadcast(r)
        }
        if (m.ttl > 1) Mesh.broadcast(m.copy(ttl = m.ttl - 1), except = endpoint)
        bgScope.launch { upload(ctx, m, relayed = true) }
        alert(ctx, m)
        if (m.kind == "ask" && !m.who.equals(me(ctx), true)) answer(ctx)
    }

    /** Messages of the emergency that came through the internet (chat). They are passed on to nearby phones too. */
    fun fromChat(ctx: Context, list: List<ChatMsg>) {
        load(ctx)
        for (c in list) {
            val m = c.sos?.let { sosFromMap(it) } ?: continue
            if (!router.first(m.id)) continue
            record(ctx, m)
            if (active.value) Mesh.broadcast(m.copy(ttl = SOS_TTL - 1))
            if (m.kind == "ask" && active.value && !m.who.equals(me(ctx), true) && System.currentTimeMillis() - m.at < 30 * 60_000L) answer(ctx)
        }
    }

    /** An emergency SMS of the app (received, or shared into the app). */
    fun fromSms(ctx: Context, m: SosMsg) {
        load(ctx)
        if (!router.first(m.id)) return
        record(ctx, m)
        Mesh.broadcast(m.copy(ttl = SOS_TTL - 1))
        bgScope.launch { upload(ctx, m, relayed = true) }
    }

    /** Someone asked where everyone is: send my position (at most once a minute). */
    private fun answer(ctx: Context) {
        if (System.currentTimeMillis() - lastAnswer < 60_000L) return
        lastAnswer = System.currentTimeMillis()
        bgScope.launch { send(ctx, "loc") }
    }

    private fun alert(ctx: Context, m: SosMsg) {
        if (m.who.equals(me(ctx), true) || m.kind == "loc") return
        val title = when (m.kind) {
            "help" -> "🆘 ${m.who} צריך/ה עזרה"
            "ask" -> "📍 ${m.who} שואל/ת איפה כולם"
            "start" -> "🆘 ${m.who} הפעיל/ה מצב חירום"
            else -> "🆘 ${m.who}"
        }
        Notifier.show(ctx, 97_000 + (m.who.hashCode() and 0xFFF), title, listOf(sosStateHe(m.kind), m.text).filter { it.isNotBlank() && m.kind != "ask" }.joinToString(" · ").ifBlank { "לחצו לפתיחת מצב החירום" }, openTab = 99)
    }

    /** Puts the message in the family chat with this id (once). Without internet Firestore keeps it until it can send. */
    private suspend fun upload(ctx: Context, m: SosMsg, relayed: Boolean) {
        val pr = p(ctx)
        val done = pr.getStringSet("up", emptySet()).orEmpty()
        if (m.id in done) return
        pr.edit().putStringSet("up", (done + m.id).toList().takeLast(300).toSet()).apply()
        val fam = Sync.familyRef(ctx) ?: return
        val text = "🆘 ${m.who}: " + when (m.kind) {
            "ask" -> "איפה כולם? (במסך החירום)"
            "start" -> "הפעלתי מצב חירום. פתחו את האפליקציה ← 🆘"
            "loc" -> "המיקום שלי עודכן"
            else -> listOf(sosStateHe(m.kind), m.text).filter { it.isNotBlank() }.joinToString(" · ")
        } + (if (m.lat != null) " 📍" else "") + (if (relayed) " (הגיע בלי אינטרנט)" else "")
        try {
            val ref = fam.collection("chat").document(m.id)
            val w = ref.set(
                mapOf(
                    "text" to text, "from" to Sync.deviceName(ctx), "at" to m.at, "kind" to "msg", "to" to emptyList<String>(),
                    "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to 0L,
                    "fromUid" to (FirebaseAuth.getInstance().currentUser?.uid ?: ""), "sos" to m.toMap()
                )
            )
            if (!relayed) w.addOnSuccessListener { ack(m.id, "אינטרנט") }
            if (online(ctx) && m.kind != "loc") bgScope.launch {
                if (kotlinx.coroutines.withTimeoutOrNull(15_000) { w.await(); true } == true) Push.deliver(ctx, m.id)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Opens the share sheet with my status as plain text, to send through any other app (bitchat, WhatsApp, Signal…). */
    fun shareOut(ctx: Context, m: SosMsg): Boolean {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, sosSms(m))
        return try { ctx.startActivity(Intent.createChooser(i, "שליחה דרך אפליקציה אחרת").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }
    }

    /** Opens the SMS app with my status to the parents (the person presses send). */
    fun sms(ctx: Context, m: SosMsg): Boolean {
        val to = phones.value.filterKeys { !it.equals(me(ctx), true) }.values.filter { it.isNotBlank() }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + to.joinToString(";"))).putExtra("sms_body", sosSms(m))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (_: Exception) { false }
    }

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        try {
            androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, SosService::class.java))
            active.value = true
        } catch (e: Exception) { problem.value = "לא הצלחתי להפעיל: ${e.message}" }
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        app.stopService(Intent(app, SosService::class.java))
        active.value = false
    }
}

/** Nearby phones over Bluetooth and Wi-Fi (Google Nearby Connections, no internet needed). */
object Mesh {
    private const val SERVICE_ID = "il.family.hub.sos"
    val peers = MutableStateFlow<Map<String, String>>(emptyMap())
    private var client: ConnectionsClient? = null
    private var key: ByteArray? = null
    private var myTag = ""
    private var myName = ""
    private lateinit var appCtx: Context
    private val asking = ConcurrentHashMap.newKeySet<String>()
    private val connected = ConcurrentHashMap<String, String>()
    private val found = ConcurrentHashMap<String, String>()
    /** For the diagnostics line: phones seen nearby, whether searching works, and the last connection problem. */
    val seen = MutableStateFlow(0)
    val searching = MutableStateFlow(false)
    val lastError = MutableStateFlow("")
    private var retry: kotlinx.coroutines.Job? = null
    /** Envelopes of other families: passed on, never opened (and kept 6 hours for phones that join later). */
    private val foreignSeen = SosRouter()
    private val foreign = java.util.concurrent.ConcurrentLinkedDeque<Pair<Long, SosEnvelope>>()

    val running get() = client != null

    /**
     * Starts the nearby network. Every phone with the app connects to every other one (also of other families or
     * with no family at all), so a message can hop through any of them; only the family can read its own.
     */
    fun start(ctx: Context): String? {
        if (client != null) return null
        appCtx = ctx.applicationContext
        if (!Sos.meshAllowed(appCtx)) return "חסרות הרשאות לחיבור למכשירים קרובים"
        key = Sos.key(appCtx)
        myTag = key?.let { SosCrypto.tag(it) } ?: ""
        myName = "FH$myTag|" + Sos.me(appCtx).ifBlank { "טלפון" }.take(10)
        val c = Nearby.getConnectionsClient(appCtx)
        client = c
        lastError.value = ""
        c.startAdvertising(myName, SERVICE_ID, life, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
            .addOnFailureListener { lastError.value = "פרסום נכשל: " + why(it) }
        c.startDiscovery(SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
            .addOnSuccessListener { searching.value = true }
            .addOnFailureListener { searching.value = false; lastError.value = "חיפוש נכשל: " + why(it) }
        // Phones that were seen but did not connect are asked again every 15 seconds.
        retry = bgScope.launch {
            while (true) {
                delay(15_000)
                if (client == null) break
                for ((id, _) in found) if (!connected.containsKey(id) && asking.add(id)) ask(id)
            }
        }
        return if (key == null) "הטלפון לא מחובר למשפחה: הוא רק מעביר הלאה הודעות של אחרים" else null
    }

    fun stop() {
        retry?.cancel(); retry = null
        client?.let { it.stopAdvertising(); it.stopDiscovery(); it.stopAllEndpoints() }
        client = null
        connected.clear(); asking.clear(); found.clear()
        peers.value = emptyMap(); seen.value = 0; searching.value = false
    }

    /** Starts again from scratch (the "search again" button). */
    fun restart(ctx: Context): String? { stop(); return start(ctx) }

    private fun why(e: Exception): String {
        val code = (e as? com.google.android.gms.common.api.ApiException)?.statusCode
        return when (code) {
            null -> e.message.orEmpty()
            8007 -> "בלוטות' או Wi-Fi כבויים (8007)"
            else -> com.google.android.gms.nearby.connection.ConnectionsStatusCodes.getStatusCodeString(code) + " ($code)"
        }
    }

    private fun ask(id: String) {
        val c = client ?: run { asking.remove(id); return }
        c.requestConnection(myName, id, life).addOnFailureListener { asking.remove(id); lastError.value = "חיבור נכשל: " + why(it) }
    }

    private fun label(name: String) = name.substringAfter('|')
    private fun publish() { peers.value = HashMap(connected) }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            val name = info.endpointName
            if (!name.startsWith("FH")) return
            found[id] = name; seen.value = found.size
            if (connected.containsKey(id) || !asking.add(id)) return
            // Only one of the two phones asks first; the other one asks too if nothing happened after a while.
            val wait = if (myName < name) 0L else 8_000L
            bgScope.launch {
                delay(wait)
                if (connected.containsKey(id)) { asking.remove(id); return@launch }
                ask(id)
            }
        }
        override fun onEndpointLost(id: String) { asking.remove(id); found.remove(id); seen.value = found.size }
    }

    private val life = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            if (info.endpointName.startsWith("FH")) {
                connected.putIfAbsent(id, label(info.endpointName))
                client?.acceptConnection(id, payloads)
            } else client?.rejectConnection(id)
        }
        override fun onConnectionResult(id: String, r: ConnectionResolution) {
            asking.remove(id)
            if (r.status.isSuccess) { publish(); backlog(id) } else {
                connected.remove(id); publish()
                lastError.value = "חיבור לא הצליח: " + if (r.status.statusCode == 8007) "בלוטות' או Wi-Fi כבויים (8007)" else com.google.android.gms.nearby.connection.ConnectionsStatusCodes.getStatusCodeString(r.status.statusCode) + " (${r.status.statusCode})"
            }
        }
        override fun onDisconnected(id: String) { connected.remove(id); publish() }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            val e = p.asBytes()?.let { SosEnvelope.read(it) } ?: return
            val k = key
            if (k != null && e.tag == myTag) {
                e.open(k)?.let { Sos.fromMesh(appCtx, it, id) }
                return
            }
            // Someone else's message: pass it on unread.
            if (!foreignSeen.first(e.id)) return
            val now = System.currentTimeMillis()
            foreign.addLast(now to e)
            while (foreign.size > 200 || (foreign.peekFirst()?.first ?: now) < now - 6 * 3_600_000L) foreign.pollFirst()
            if (e.ttl > 1) send(e.next(), except = id)
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {}
    }

    private fun send(e: SosEnvelope, except: String? = null, only: String? = null) {
        val c = client ?: return
        val to = if (only != null) listOf(only) else connected.keys.filter { it != except }
        if (to.isNotEmpty()) c.sendPayload(to, Payload.fromBytes(e.bytes()))
    }

    /** Sends one of our family's messages to all connected phones. */
    fun broadcast(m: SosMsg, except: String? = null) {
        val k = key ?: return
        if (client == null || m.ttl < 1) return
        send(SosEnvelope.seal(k, m), except)
    }

    /** A phone that just joined gets what was said in the last 6 hours (ours and others', store and forward). */
    private fun backlog(id: String) {
        val since = System.currentTimeMillis() - 6 * 3_600_000L
        key?.let { k -> for (m in Sos.msgs.value.filter { it.at > since }.takeLast(40)) send(SosEnvelope.seal(k, m.copy(ttl = SOS_TTL - 1)), only = id) }
        for ((at, e) in foreign.toList()) if (at > since && e.ttl > 1) send(e.next(), only = id)
    }
}
