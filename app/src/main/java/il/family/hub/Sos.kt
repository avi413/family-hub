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
import il.family.hub.sched.voiceSecOf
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
    /** The chat text of a family-wide start; an urgent push with it switches every phone to emergency mode. */
    /** The chat text of "where is everyone?": hidden in the chat, no notification (owner: a question, not a message). */
    const val ASK_TEXT = "📍 איפה כולם?"
    const val START_TEXT = "הפעלתי מצב חירום לכל המשפחה. פתחו את האפליקציה ← 🆘"
    /** Chat texts of an outing; their urgent push starts or stops the listener on every phone. */
    const val OUTING_TEXT = "🎡 יציאה משפחתית: הטלפונים מקשיבים זה לזה עד"
    /** A parent sends this to bring one phone (or "הכול" = every phone) back from emergency mode to standby. */
    const val STOP_PREFIX = "⏹ סיום מצב חירום ל"
    fun stopText(name: String) = STOP_PREFIX + name.ifBlank { "הכול" }

    /** True when a stop message is for this phone (its name, or everyone). */
    fun stopIsForMe(ctx: Context, text: String): Boolean {
        if (!text.startsWith(STOP_PREFIX)) return false
        val who = text.removePrefix(STOP_PREFIX).trim()
        return who == "הכול" || who.equals(me(ctx), true)
    }

    /** A parent asks that [name] (null = everyone) leaves emergency mode. Goes through the cloud and a high-priority push. */
    suspend fun sendStop(ctx: Context, name: String?): Boolean = FamilyChat.send(ctx, stopText(name.orEmpty()))

    const val OUTING_END_TEXT = "🎡 היציאה המשפחתית הסתיימה"
    val active = MutableStateFlow(false)
    /** "off", "standby" (listening in the background, low power) or "full" (emergency: normal power and GPS). */
    val mode = MutableStateFlow("off")
    /** The family's standby setting (a parent turns it on in tense times): every phone listens in the background. */
    val standby = MutableStateFlow(false)
    /** Family outing to a crowded place (until this time, ms): phones listen like on standby, then stop by themselves. */
    val outingUntil = MutableStateFlow(0L)
    fun outing() = outingUntil.value > System.currentTimeMillis()
    /** Raised when a family message arrives, so a phone on standby switches to full emergency mode. */
    val wantFull = MutableStateFlow(0)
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
            val sb = d.getBoolean("standby") != false // never chosen = on: nobody has to remember to turn it on
            standby.value = sb
            e.putBoolean("standby", sb)
            @Suppress("UNCHECKED_CAST")
            Tags.save(ctx, (d.get("tags") as? Map<String, Any?>).orEmpty().mapNotNull { (mac, n) -> (n as? String)?.let { mac to it } }.toMap())
            val ou = d.getLong("outingUntil") ?: 0L
            outingUntil.value = ou
            e.putLong("outingUntil", ou)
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

    /** Turns family standby on or off (a parent). */
    suspend fun setStandby(ctx: Context, on: Boolean): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("emergency").set(mapOf("standby" to on), com.google.firebase.firestore.SetOptions.merge()).await()
            standby.value = on
            p(ctx).edit().putBoolean("standby", on).apply()
            if (on) ensureStandby(ctx, bg = false) else if (mode.value == "standby") stop(ctx)
            null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    /**
     * Starts a family outing for [hours] (a parent): every phone listens to the others until then, so nobody is lost
     * when the cell network is too busy in a crowd. Start it before leaving, while every phone still has Wi-Fi.
     */
    suspend fun startOuting(ctx: Context, hours: Int): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        val until = System.currentTimeMillis() + hours * 3_600_000L
        return try {
            fam.collection("config").document("emergency").set(mapOf("outingUntil" to until), com.google.firebase.firestore.SetOptions.merge()).await()
            outingUntil.value = until
            p(ctx).edit().putLong("outingUntil", until).apply()
            val t = java.time.Instant.ofEpochMilli(until).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            FamilyChat.send(ctx, OUTING_TEXT + " " + "%02d:%02d".format(t.hour, t.minute) + ". אם הולכים לאיבוד: פותחים 🆘")
            ensureStandby(ctx, bg = false)
            null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    suspend fun endOuting(ctx: Context): String? {
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("emergency").set(mapOf("outingUntil" to 0L), com.google.firebase.firestore.SetOptions.merge()).await()
            outingUntil.value = 0L
            p(ctx).edit().putLong("outingUntil", 0L).apply()
            FamilyChat.send(ctx, OUTING_END_TEXT)
            if (online(ctx) && mode.value == "standby") stop(ctx)
            null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { "השמירה נכשלה: ${e.message}" }
    }

    /** Sets a meeting point here (my position now) for everyone, over every channel. */
    suspend fun setMeet(ctx: Context, name: String): String? {
        load(ctx)
        val loc = position(ctx) ?: return "אין מיקום עדיין. בדקו שהמיקום דלוק ונסו שוב"
        val m = SosMsg(
            UUID.randomUUID().toString().replace("-", "").take(14), me(ctx), "meet", name.trim().ifBlank { "נקודת המפגש" }.take(60),
            loc.latitude, loc.longitude, loc.accuracy.toInt(), System.currentTimeMillis(), SOS_TTL
        )
        router.first(m.id)
        record(ctx, m)
        Mesh.broadcast(m)
        upload(ctx, m, relayed = false)
        return null
    }

    /** True when this phone has no SIM card: it can reach others only over Wi-Fi or nearby phones. */
    fun noSim(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager).simState == android.telephony.TelephonyManager.SIM_STATE_ABSENT
    } catch (_: Exception) { false }

    /** This phone opted out of standby (for example a phone that is rarely used). */
    fun localOff(ctx: Context) = p(ctx).getBoolean("standby_local_off", false)
    fun setLocalOff(ctx: Context, off: Boolean) {
        p(ctx).edit().putBoolean("standby_local_off", off).apply()
        if (off && mode.value == "standby") stop(ctx) else if (!off) ensureStandby(ctx, bg = false)
    }

    /** True when the system lets this app start the background listener by itself (battery optimization off). */
    fun unrestricted(ctx: Context) = try {
        (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
    } catch (_: Exception) { false }

    /** Asks to let the app run in the background without battery limits (needed for standby). */
    fun askUnrestricted(ctx: Context) {
        try {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            try { ctx.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
        }
    }

    /**
     * Keeps this phone listening when the family is on standby. From the background Android allows it only after a
     * reboot, after an urgent push, or when battery optimization is off; otherwise a notification asks for one tap.
     */
    /** Per phone, on unless turned off: no internet → the phone starts listening to nearby family phones by itself. */
    fun autoOn(ctx: Context) = !p(ctx).getBoolean("auto_off", false)
    fun setAutoOn(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean("auto_off", !on).apply()
        if (!on && autoRun && mode.value == "standby" && !standby.value && !outing()) stop(ctx) else autoCheck(ctx, bg = false)
    }
    /** True while this phone listens only because its internet went away (it stops by itself once it is back). */
    @Volatile var autoRun = false

    /**
     * Called whenever the network may have changed (the app opening, a network callback, the 15-minute worker):
     * no internet → listen quietly (Bluetooth only, a silent notification). Nothing loud: a plain message is a
     * normal notification and only a call for help is an alarm. The service stops it after the internet is back.
     */
    fun autoCheck(ctx: Context, bg: Boolean = true) {
        Shout.watch(ctx)
        if (!autoOn(ctx) || Access.display(ctx) || mode.value != "off" || online(ctx)) return
        if (key(ctx) == null || !meshAllowed(ctx)) return
        autoRun = true
        if (!start(ctx, full = false, bg = bg)) autoRun = false
    }

    /**
     * Standby no longer means a service that runs all day (owner's battery report, Dec 2026: Android flagged the app and
     * Play services for heavy background use). With internet the Bluetooth chip listens alone ([Shout.watch]) and an
     * urgent push wakes the phone; the service runs only without internet, or during a family outing.
     */
    fun needsService(ctx: Context) = !localOff(ctx) && (outing() || (standby.value && !online(ctx)))

    fun ensureStandby(ctx: Context, bg: Boolean = true) {
        load(ctx)
        if (!(standby.value || outing()) || localOff(ctx) || mode.value != "off" || Access.display(ctx)) return
        if (!meshAllowed(ctx)) { remind(ctx, "🛡 כוננות חירום: חסרות הרשאות", "לחצו ואשרו בלוטות' ומכשירים קרובים"); return }
        // Only the internet is missing: the quiet automatic mode does it (no alarm, stops by itself).
        if (!needsService(ctx) || (!outing() && autoOn(ctx))) { autoCheck(ctx, bg); return }
        if (!start(ctx, full = false, bg = bg)) remind(ctx, "🛡 כוננות חירום לא פעילה בטלפון הזה", "לחצו כדי להפעיל אותה")
    }

    private fun remind(ctx: Context, title: String, text: String) {
        val pr = p(ctx)
        val today = java.time.LocalDate.now().toEpochDay()
        if (pr.getLong("standby_reminded", 0) == today) return
        pr.edit().putLong("standby_reminded", today).apply()
        Notifier.show(ctx, 98_002, title, text, openTab = 99)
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
        standby.value = pr.getBoolean("standby", true)
        outingUntil.value = pr.getLong("outingUntil", 0L)
        try {
            val o = org.json.JSONObject(pr.getString("phones", "{}")!!)
            phones.value = o.keys().asSequence().associateWith { o.getString(it) }
        } catch (_: Exception) { }
    }

    private fun record(ctx: Context, m0: SosMsg) {
        // A recording is kept as a file (it plays from there, and goes again to phones that join later).
        val m = if (m0.audio.isEmpty()) m0 else {
            val f = Voice.cached(ctx, m0.id)
            if (!f.exists()) try { f.writeBytes(Base64.decode(m0.audio, Base64.DEFAULT)) } catch (_: Exception) { }
            m0.copy(audio = "")
        }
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

    /** True when the family has been quiet long enough for emergency mode to end by itself (see [il.family.hub.sched.isCalm]). */
    fun calmFor(ctx: Context, now: Long = System.currentTimeMillis()): Boolean {
        load(ctx)
        return il.family.hub.sched.isCalm(msgs.value, now)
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
        if (kind in RETRY_KINDS) retry(ctx, m)
        return m
    }

    private val RETRY_KINDS = setOf("ok", "help", "ask", "start", "meet", "msg")

    /**
     * An emergency often comes without a plan: until someone confirms (or 3 minutes pass) the message goes out again
     * on every channel, and the nearby search is restarted if no phone is connected.
     */
    private fun retry(ctx: Context, m: SosMsg) {
        val app = ctx.applicationContext
        bgScope.launch {
            val waits = listOf(10, 20, 30, 40, 40, 40).map { it * 1_000L }
            for (w in waits) {
                delay(w)
                if (acks.value[m.id].orEmpty().any { it != "אינטרנט" }) return@launch
                if (Mesh.peers.value.isEmpty() && active.value) Mesh.restart(app)
                Mesh.broadcast(m)
                if (online(app) && !acks.value[m.id].orEmpty().contains("אינטרנט")) try { upload(app, m, relayed = false) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            }
        }
    }

    /** A message this phone makes about someone else (a child's tag it heard): sent like my own. */
    fun relayOwn(ctx: Context, m: SosMsg) {
        if (!router.first(m.id)) return
        record(ctx, m)
        Mesh.broadcast(m)
        bgScope.launch { upload(ctx, m, relayed = false) }
    }

    /** True while the emergency screen is open: walkie-talkie messages then play by themselves. */
    @Volatile var screenOpen = false

    /** Walkie-talkie: a short recording to the whole family, on every channel (nearby phones, and the chat when online). */
    suspend fun sendVoice(ctx: Context, file: java.io.File, sec: Int, label: String = "🎙 הודעה קולית"): SosMsg? {
        load(ctx)
        if (file.length() !in 1..Voice.MESH_MAX_BYTES) return null
        val m = mine(ctx, "voice", "$label (${Voice.len(sec)})").copy(audio = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
        router.first(m.id)
        record(ctx, m)
        Mesh.broadcast(m)
        upload(ctx, m, relayed = false)
        return m
    }

    /** The message with its recording put back (for phones that join later). */
    fun withAudio(ctx: Context, m: SosMsg): SosMsg {
        if (m.kind != "voice" || m.audio.isNotEmpty()) return m
        val f = Voice.cached(ctx, m.id)
        return if (f.exists() && f.length() in 1..Voice.MESH_MAX_BYTES) m.copy(audio = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)) else m
    }

    private fun ack(id: String, who: String) {
        acks.value = acks.value + (id to (acks.value[id].orEmpty() + who))
    }

    /**
     * A phone with internet passes new chat messages to a nearby family phone without internet (owner, Dec 2026:
     * "replies must reach the phone without internet too"). Only while this phone is helping (listener on) and a
     * family phone was heard or connected in the last 3 minutes; each message once, at most 10 minutes old.
     */
    fun bridgeOut(ctx: Context, c: ChatMsg) {
        if (!active.value || !online(ctx)) return
        if (c.kind != "msg" && c.kind != "task") return
        // Messages that came from phones without internet travel on their own (their ids are 14 hex digits).
        if (c.hidden || c.sos != null || c.via == "mesh" || c.via == "relay" || c.text.isBlank() || HEX14.matches(c.id)) return
        if (System.currentTimeMillis() - c.at > 10 * 60_000L) return
        val now = System.currentTimeMillis()
        val someone = Shout.heard.value.values.any { now - it < 3 * 60_000L } || Mesh.peers.value.isNotEmpty()
        if (!someone) return
        load(ctx)
        val id = il.family.hub.sched.chatMeshId(c.id)
        if (!router.first(id)) return
        val text = (if (c.isTask) "📌 " else "") + c.text.replace('\n', ' ')
        Mesh.broadcast(SosMsg(id, c.from, "chat", il.family.hub.sched.chatOut(c.id, text), at = c.at, ttl = SOS_TTL))
    }

    private val HEX14 = Regex("^[0-9a-f]{14}$")

    /** Reactions already passed on (doc|person|emoji), so each goes once. */
    private val sentReactions = HashSet<String>()

    /** A phone with internet passes new reactions (last 30 minutes' messages) to a nearby phone without internet. */
    private fun bridgeReactions(ctx: Context, c: ChatMsg) {
        if (c.reactions.isEmpty() || !active.value || !online(ctx)) return
        if (System.currentTimeMillis() - c.at > 30 * 60_000L) return
        val now = System.currentTimeMillis()
        if (Shout.heard.value.values.none { now - it < 3 * 60_000L } && Mesh.peers.value.isEmpty()) return
        for ((who, e) in c.reactions) {
            if (!sentReactions.add(c.id + "|" + who + "|" + e)) continue
            val id = il.family.hub.sched.chatMeshId(c.id + "|" + who + "|" + e)
            if (!router.first(id)) continue
            Mesh.broadcast(SosMsg(id, who, "chat", il.family.hub.sched.reactionOut(c.id, e), at = now, ttl = SOS_TTL))
        }
    }

    /** My reaction, sent without internet. */
    fun sendReaction(ctx: Context, docId: String, emoji: String) {
        load(ctx)
        val now = System.currentTimeMillis()
        val id = il.family.hub.sched.chatMeshId(docId + "|" + me(ctx) + "|" + emoji + "|" + now)
        router.first(id)
        sentReactions.add(docId + "|" + me(ctx) + "|" + emoji)
        if (mode.value == "off") { autoRun = true; start(ctx, full = false) }
        Mesh.broadcast(SosMsg(id, me(ctx), "chat", il.family.hub.sched.reactionOut(docId, emoji), at = now, ttl = SOS_TTL))
    }

    /** A chat message that came over Bluetooth to this phone without internet: shown in the chat, passed on. */
    private fun chatFromMesh(ctx: Context, m: SosMsg, endpoint: String) {
        if (m.ttl > 1) Mesh.broadcast(m.copy(ttl = m.ttl - 1), except = endpoint)
        bgScope.launch { chatSave(ctx, m) }
    }

    private suspend fun chatSave(ctx: Context, m: SosMsg) {
        val (docId, text) = il.family.hub.sched.chatIn(m.text) ?: return
        val fam = Sync.familyRef(ctx) ?: return
        if (text.startsWith(il.family.hub.sched.REACT_MARK)) {
            // A reaction: saved on the message (in the cloud when this phone has internet, else in its own copy).
            val e = text.removePrefix(il.family.hub.sched.REACT_MARK)
            sentReactions.add(docId + "|" + m.who + "|" + e)
            try {
                fam.collection("chat").document(docId).update(
                    com.google.firebase.firestore.FieldPath.of("reactions", m.who),
                    if (e.isBlank()) com.google.firebase.firestore.FieldValue.delete() else e
                )
            } catch (_: Exception) { }
            return
        }
        if (online(ctx)) return // this phone has the chat itself
        // Written to this phone's own copy under the same id: once the internet is back the real message takes its
        // place (the cloud refuses this copy, which only restores the original).
        if (FamilyChat.messages.value.none { it.id == docId }) try {
            fam.collection("chat").document(docId).set(
                mapOf("text" to text, "from" to m.who, "at" to m.at, "kind" to "msg", "to" to emptyList<String>(),
                    "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to 0L, "fromUid" to "", "via" to "relay")
            )
        } catch (_: Exception) { }
        FamilyChat.parse(docId, mapOf("text" to text, "from" to m.who, "at" to m.at, "kind" to "msg"))?.let { FamilyChat.notify(ctx, it) }
    }

    /** A message from a nearby family phone. */
    fun fromMesh(ctx: Context, m: SosMsg, endpoint: String) {
        if (!router.first(m.id)) return
        if (m.kind == "chat") { chatFromMesh(ctx, m, endpoint); return }
        if (m.kind == "seen") {
            // A receipt: pass it on so it reaches the sender, never shown as a status.
            ack(m.text, m.who)
            if (m.ttl > 1) Mesh.broadcast(m.copy(ttl = m.ttl - 1), except = endpoint)
            return
        }
        record(ctx, m)
        // Only a call for help or a family-wide start wakes the phone to full power; a plain message does not.
        if ((m.kind == "help" || m.kind == "start") && !m.who.equals(me(ctx), true)) wantFull.value = wantFull.value + 1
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
        // Like a walkie-talkie: with the emergency screen open, a family member's voice plays at once.
        if (m.kind == "voice" && screenOpen && !m.who.equals(me(ctx), true) && Voice.playing.value.isEmpty()) {
            bgScope.launch(kotlinx.coroutines.Dispatchers.Main) { Voice.toggle(ctx, m.id) }
        }
    }

    /** Messages of the emergency that came through the internet (chat). They are passed on to nearby phones too. */
    fun fromChat(ctx: Context, list: List<ChatMsg>) {
        load(ctx)
        for (c in list) {
            if (c.text.startsWith(STOP_PREFIX) && !c.from.trim().equals(me(ctx), true) && System.currentTimeMillis() - c.at < 10 * 60_000L &&
                router.first("stop" + c.id) && stopIsForMe(ctx, c.text) && mode.value == "full") end(ctx)
        }
        for (c in list.takeLast(30)) { bridgeOut(ctx, c); bridgeReactions(ctx, c) }
        for (c in list) {
            val m = c.sos?.let { sosFromMap(it) } ?: continue
            if (!router.first(m.id)) continue
            record(ctx, m)
            // A recording that came through the chat is passed on only if this phone has it.
            val out = withAudio(ctx, m)
            if (active.value && (m.kind != "voice" || out.audio.isNotEmpty())) Mesh.broadcast(out.copy(ttl = SOS_TTL - 1))
            // "Where is everyone?" is answered by every family phone that sees it, listener on or not (owner, Dec 2026).
            if (m.kind == "ask" && !m.who.equals(me(ctx), true) && System.currentTimeMillis() - m.at < 30 * 60_000L) answer(ctx)
            if (m.kind == "start" && !m.who.equals(me(ctx), true) && System.currentTimeMillis() - m.at < 3 * 3_600_000L && mode.value != "full") start(ctx, full = true)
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

    /** Someone asked where everyone is: send my position (at most once a minute; nothing when it is unknown). */
    fun answer(ctx: Context) {
        load(ctx)
        if (System.currentTimeMillis() - lastAnswer < 60_000L) return
        lastAnswer = System.currentTimeMillis()
        bgScope.launch { if (position(ctx) != null || myLoc.value != null) send(ctx, "loc") }
    }

    private fun alert(ctx: Context, m: SosMsg) {
        if (m.who.equals(me(ctx), true) || m.kind == "loc") return
        val title = when (m.kind) {
            "help" -> "🆘 ${m.who} צריך/ה עזרה"
            "ask" -> "📍 ${m.who} שואל/ת איפה כולם"
            "start" -> "🆘 ${m.who} הפעיל/ה מצב חירום"
            "voice" -> "🎙 ${m.who}: הודעה קולית"
            "meet" -> "📍 נקודת מפגש: ${m.text}"
            "ok" -> "✅ ${m.who}: אני בסדר"
            else -> "📡 ${m.who}"
        }
        // Only a call for help (or a family-wide start) is an alarm; a plain message is a normal notification.
        val calm = m.kind !in setOf("help", "start")
        // The same message also lands in the chat (written there for the cloud): notify it once, not twice.
        if (!FamilyChat.markNotified(ctx, m.id)) return
        loud(ctx, 97_000 + (m.who.hashCode() and 0xFFF), title, listOf(if (m.kind == "ok") "" else sosStateHe(m.kind), m.text).filter { it.isNotBlank() && m.kind != "ask" }.joinToString(" · ").ifBlank { "לחצו לפתיחת קשר בלי קליטה" }, calm)
    }

    /** A loud, high-priority notification that opens the emergency screen. */
    fun loud(ctx: Context, id: Int, title: String, text: String, calm: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val ch = if (calm) "offline_msg_v1" else "sos_alert_v1"
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            if (calm) android.app.NotificationChannel(ch, "הודעות בלי קליטה", android.app.NotificationManager.IMPORTANCE_DEFAULT)
            else android.app.NotificationChannel(ch, "התראות חירום", android.app.NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) }
        )
        val pi = android.app.PendingIntent.getActivity(
            ctx, 99, Intent(ctx, MainActivity::class.java).putExtra("tab", 99), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        nm.notify(id, androidx.core.app.NotificationCompat.Builder(ctx, ch).setSmallIcon(if (calm) android.R.drawable.stat_notify_chat else android.R.drawable.ic_dialog_alert)
            .setContentTitle(title).setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(if (calm) androidx.core.app.NotificationCompat.PRIORITY_DEFAULT else androidx.core.app.NotificationCompat.PRIORITY_MAX)
            .setCategory(if (calm) androidx.core.app.NotificationCompat.CATEGORY_MESSAGE else androidx.core.app.NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    /** Puts the message in the family chat with this id (once). Without internet Firestore keeps it until it can send. */
    private suspend fun upload(ctx: Context, m: SosMsg, relayed: Boolean) {
        val pr = p(ctx)
        val done = pr.getStringSet("up", emptySet()).orEmpty()
        if (m.id in done) return
        pr.edit().putStringSet("up", (done + m.id).toList().takeLast(300).toSet()).apply()
        val fam = Sync.familyRef(ctx) ?: return
        // Written in the chat like any message of its writer: a plain text stays plain, only "help" says so.
        // Whether it came without a network shows quietly under the bubble (via "mesh"), not in the text.
        fun with(head: String) = listOf(head, m.text).filter { it.isNotBlank() }.joinToString(" · ")
        val text = when (m.kind) {
            "help" -> with("🆘 צריך/ה עזרה")
            "ok" -> with("✅ אני בסדר")
            "ask" -> ASK_TEXT
            "start" -> "🆘 ${m.who}: $START_TEXT"
            "loc" -> m.text.ifBlank { "📍 המיקום שלי עודכן" }
            "meet" -> "📍 נקודת מפגש: ${m.text}"
            else -> m.text
        }
        val noNet = relayed || !online(ctx)
        try {
            // A walkie-talkie recording becomes a normal voice message in the chat (voice/{same id}; a second
            // phone's copy is refused by the rules, which is fine).
            val audio = withAudio(ctx, m).audio
            if (m.kind == "voice" && audio.isNotEmpty()) fam.collection("voice").document(m.id).set(
                mapOf("data" to audio, "mime" to "audio/mp4", "at" to m.at, "from" to m.who)
            )
            val ref = fam.collection("chat").document(m.id)
            val w = ref.set(
                mapOf(
                    "text" to text, "from" to m.who, "at" to m.at, "kind" to "msg", "to" to emptyList<String>(),
                    "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to 0L,
                    "fromUid" to (FirebaseAuth.getInstance().currentUser?.uid ?: ""), "sos" to m.toMap()
                ) + (if (noNet) mapOf("via" to "mesh") else emptyMap()) + (if (m.kind == "voice" && audio.isNotEmpty()) mapOf("voiceId" to m.id, "voiceSec" to voiceSecOf(m.text)) else emptyMap())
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

    /** The saved number of one family member (a parent), or null. */
    fun phoneOf(name: String): String? = phones.value.entries.firstOrNull { it.key.trim().equals(name.trim(), true) }?.value?.takeIf { it.isNotBlank() }

    /** Opens the SMS app with my status to one person (the person presses send). */
    fun smsTo(ctx: Context, m: SosMsg, name: String): Boolean {
        val n = phoneOf(name) ?: return false
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$n")).putExtra("sms_body", sosSms(m)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (_: Exception) { false }
    }

    /** Opens the SMS app with my status to the parents (the person presses send). */
    fun sms(ctx: Context, m: SosMsg): Boolean {
        val to = phones.value.filterKeys { !it.equals(me(ctx), true) }.values.filter { it.isNotBlank() }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + to.joinToString(";"))).putExtra("sms_body", sosSms(m))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (_: Exception) { false }
    }

    /**
     * Starts (or switches) the emergency listener. [full] = emergency mode; else standby. [bg] = started without the
     * app on screen (then no location type for the service unless background location was allowed).
     */
    fun start(ctx: Context, full: Boolean = true, bg: Boolean = false, force: Boolean = false): Boolean {
        val app = ctx.applicationContext
        return try {
            androidx.core.content.ContextCompat.startForegroundService(
                app, Intent(app, SosService::class.java).putExtra("mode", if (full) "full" else "standby").putExtra("bg", bg).putExtra("force", force)
            )
            true
        } catch (e: Exception) { problem.value = "לא הצלחתי להפעיל: ${e.message}"; false }
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        app.stopService(Intent(app, SosService::class.java))
        active.value = false
        mode.value = "off"
    }

    /** Ends emergency mode on this phone: back to quiet listening when it is needed now ([needsService]), else off. */
    fun end(ctx: Context) {
        if (needsService(ctx)) start(ctx, full = false, force = true) else stop(ctx)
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
    /** Standby uses Bluetooth Low Energy only (saves battery); emergency mode uses every radio. */
    var lowPower = false
        private set

    fun start(ctx: Context, lowPower: Boolean = false): String? {
        if (client != null && this.lowPower == lowPower) return null
        if (client != null) stop()
        this.lowPower = lowPower
        appCtx = ctx.applicationContext
        if (!Sos.meshAllowed(appCtx)) return "חסרות הרשאות לחיבור למכשירים קרובים"
        key = Sos.key(appCtx)
        myTag = key?.let { SosCrypto.tag(it) } ?: ""
        myName = "FH$myTag|" + Sos.me(appCtx).ifBlank { "טלפון" }.take(10)
        val c = Nearby.getConnectionsClient(appCtx)
        client = c
        lastError.value = ""
        c.startAdvertising(myName, SERVICE_ID, life, AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).setLowPower(lowPower).build())
            .addOnFailureListener { lastError.value = "פרסום נכשל: " + why(it) }
        c.startDiscovery(SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).setLowPower(lowPower).build())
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
    fun restart(ctx: Context): String? { val lp = lowPower; stop(); return start(ctx, lp) }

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
        // Also shouted to every phone in Bluetooth range, connected or not (see Shout).
        Shout.broadcast(m)
        val k = key ?: return
        if (client == null || m.ttl < 1) return
        send(SosEnvelope.seal(k, m), except)
    }

    /** A phone that just joined gets what was said in the last 6 hours (ours and others', store and forward). */
    private fun backlog(id: String) {
        val since = System.currentTimeMillis() - 6 * 3_600_000L
        key?.let { k -> for (m in Sos.msgs.value.filter { it.at > since }.takeLast(40)) send(SosEnvelope.seal(k, Sos.withAudio(appCtx, m).copy(ttl = SOS_TTL - 1)), only = id) }
        for ((at, e) in foreign.toList()) if (at > since && e.ttl > 1) send(e.next(), only = id)
    }
}
