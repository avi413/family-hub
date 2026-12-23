package il.family.hub

import java.io.File

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.glance.appwidget.updateAll
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * One message in the family chat.
 * kind: "msg"; "task" (something to do: for named people [to], or open for whoever takes it); "remind" (older
 * reminders with seen/done); "system" (automatic notes such as "Dad takes Noa to football").
 */
/** The names tagged in a text with @ (a name is one word, as family first names are). */
fun mentionNames(text: String): List<String> =
    Regex("(^|\\s)@([^\\s@.,!?:;]+)").findAll(text).map { it.groupValues[2] }.toList()

/** A reply's quote: who wrote the answered message and the start of it. */
fun replyFields(m: ChatMsg): Map<String, Any> =
    mapOf("replyTo" to m.id, "replyFrom" to m.from, "replyText" to m.text.replace('\n', ' ').take(80))

data class ChatMsg(
    val id: String,
    val text: String,
    val from: String,
    val at: Long,
    val kind: String,
    val to: List<String>,
    val acks: Map<String, String>,
    val claimedBy: String = "",
    val doneBy: String = "",
    val dueAt: Long = 0L,
    /** Who wrote it (their sign-in id); only they may edit it. */
    val fromUid: String = "",
    /** When the text was last changed by its writer (0 = never). */
    val editedAt: Long = 0L,
    /** An emergency status ([Sos]) carried by this message, or null. */
    val sos: Map<String, Any?>? = null,
    /** A recording in voice/{id}: a voice message, or the clip of a call. */
    val voiceId: String = "",
    /** Length of a voice message in seconds (0 = unknown). */
    val voiceSec: Int = 0,
    /** "agent" when an AI agent wrote it for [from] through the family's connector. */
    val via: String = "",
    /** Reactions: person → emoji (one each, like WhatsApp). */
    val reactions: Map<String, String> = emptyMap(),
    /** A photo in voice/{id} (mime image/jpeg). */
    val photoId: String = "",
    /** A reply: the message it answers (id), its writer and the start of its text, shown as a quote. */
    val replyTo: String = "",
    val replyFrom: String = "",
    val replyText: String = "",
    /** A task's place (an address to navigate to) and longer notes; set when it is created. */
    val place: String = "",
    val notes: String = "",
    /** What the task is about ([il.family.hub.sched.TaskCat] id, "" = guessed from the text). */
    val cat: String = "",
    /** Remind near [place] (a saved place): "in" = when arriving, "out" = when leaving, "" = no. */
    val near: String = "",
    /** A file in voice/{id} (a PDF, a document), with its name and type. */
    val fileId: String = "",
    val fileName: String = "",
    val fileMime: String = ""
) {
    /** True when the text tags this person with @name. */
    fun mentions(name: String) = name.isNotBlank() && mentionNames(text).any { same(it, name) }
    /** A voice message (not a call). */
    val isVoice get() = voiceId.isNotBlank() && kind == "msg"
    private fun same(a: String, b: String) = a.trim().equals(b.trim(), true)
    val isTask get() = kind == "task" || kind == "remind"
    /** Positions and "where is everyone?" are data for the 📡 screen, not chat lines. */
    val hidden get() = sos?.get("kind") == "loc" || sos?.get("kind") == "ask" || text == Sos.ASK_TEXT || text.startsWith(Sos.STOP_PREFIX)
    val open get() = kind == "task" && to.isEmpty() && claimedBy.isBlank()
    val done get() = doneBy.isNotBlank() || (kind == "remind" && to.isNotEmpty() && to.all { acks[it] == "done" })
    /** Who is responsible right now ("" = nobody yet). */
    val owner get() = claimedBy.ifBlank { to.joinToString(", ") }
    fun forMe(me: String) = isTask && (to.isEmpty() || to.any { same(it, me) } || same(claimedBy, me))
    fun mine(me: String) = same(claimedBy, me) || to.any { same(it, me) }
}

/**
 * The family chat lives in Firestore (families/{code}/chat). While the app is open a listener keeps [messages]
 * current. Notifications come instantly through Firebase Cloud Messaging when the cloud function is deployed,
 * and otherwise from the 15-minute background sync.
 */
object FamilyChat {
    val messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    /** Time of the newest message this person has seen in the chat screen (for the unread badge). */
    val readAt = MutableStateFlow(0L)
    private var reg: ListenerRegistration? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    @Suppress("UNCHECKED_CAST")
    fun parse(id: String, m: Map<String, Any?>): ChatMsg? {
        val text = m["text"] as? String ?: return null
        return ChatMsg(
            id, text, m["from"] as? String ?: "", (m["at"] as? Number)?.toLong() ?: 0L, m["kind"] as? String ?: "msg",
            (m["to"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
            (m["acks"] as? Map<String, Any?>)?.mapValues { it.value as? String ?: "" } ?: emptyMap(),
            m["claimedBy"] as? String ?: "", m["doneBy"] as? String ?: "", (m["dueAt"] as? Number)?.toLong() ?: 0L,
            m["fromUid"] as? String ?: "", (m["editedAt"] as? Number)?.toLong() ?: 0L, m["sos"] as? Map<String, Any?>,
            m["voiceId"] as? String ?: "", (m["voiceSec"] as? Number)?.toInt() ?: 0, m["via"] as? String ?: "",
            (m["reactions"] as? Map<String, Any?>)?.mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k to it } }?.toMap() ?: emptyMap(),
            m["photoId"] as? String ?: "",
            m["replyTo"] as? String ?: "", m["replyFrom"] as? String ?: "", m["replyText"] as? String ?: "",
            m["place"] as? String ?: "", m["notes"] as? String ?: "",
            m["cat"] as? String ?: "", m["near"] as? String ?: "",
            m["fileId"] as? String ?: "", m["fileName"] as? String ?: "", m["fileMime"] as? String ?: ""
        )
    }

    suspend fun start(ctx: Context) {
        stop()
        val app = ctx.applicationContext
        readAt.value = prefs(app).getLong("chat_read", 0L)
        val fam = Sync.familyRef(app) ?: return
        reg = fam.collection("chat").orderBy("at", Query.Direction.DESCENDING).limit(300)
            .addSnapshotListener { snap, err ->
                if (err != null || snap == null) return@addSnapshotListener
                messages.value = snap.documents.mapNotNull { d -> d.data?.let { parse(d.id, it) } }.sortedBy { it.at }
                cacheTasks(app, messages.value)
            }
    }

    /** Keeps the open tasks on the phone so the home-screen widget can show them without the app running. */
    fun cacheTasks(ctx: Context, msgs: List<ChatMsg>) {
        val open = msgs.filter { it.kind == "task" && !it.done }
            .sortedBy { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE }.take(10)
        val arr = org.json.JSONArray()
        open.forEach {
            arr.put(org.json.JSONObject().put("id", it.id).put("text", it.text).put("owner", it.owner).put("open", it.open).put("due", it.dueAt).put("from", it.from))
        }
        val json = arr.toString()
        val p = prefs(ctx)
        // Tasks that remind near a place: all of them (they may have no date), for the phone's geofences.
        val near = org.json.JSONArray()
        msgs.filter { it.kind == "task" && !it.done && it.near.isNotBlank() && it.place.isNotBlank() }.sortedByDescending { it.at }.take(30).forEach {
            near.put(org.json.JSONObject().put("id", it.id).put("text", it.text).put("owner", it.owner).put("open", it.open).put("place", it.place).put("near", it.near))
        }
        if (p.getString("near_tasks", "[]") != near.toString()) {
            p.edit().putString("near_tasks", near.toString()).apply()
            bgScope.launch { try { Nearby.sync(ctx) } catch (_: Exception) { } }
        }
        if (p.getString("open_tasks", "") != json) {
            p.edit().putString("open_tasks", json).apply()
            bgScope.launch { try { updateWidgets(ctx) } catch (_: Exception) { } }
        }
    }

    /** Background refresh of the open tasks (from the periodic sync and when a task arrives by push). */
    suspend fun refreshTasks(ctx: Context): List<ChatMsg> {
        val fam = Sync.familyRef(ctx) ?: return emptyList()
        return try {
            val list = fam.collection("chat").whereEqualTo("kind", "task").limit(100).get().await()
                .documents.mapNotNull { d -> d.data?.let { parse(d.id, it) } }
            cacheTasks(ctx, list)
            list
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { emptyList() }
    }

    fun stop() {
        reg?.remove()
        reg = null
    }

    fun markRead(ctx: Context) {
        val last = messages.value.lastOrNull()?.at ?: return
        if (last <= readAt.value) return
        readAt.value = last
        prefs(ctx).edit().putLong("chat_read", last).putLong("chat_notified", maxOf(last, prefs(ctx).getLong("chat_notified", 0L))).apply()
        NotificationManagerCompat.from(ctx).cancel(NOTIF_CHAT)
    }

    /** Sends a message or a task. Returns false when offline or not in a family. */
    suspend fun send(ctx: Context, text: String, kind: String = "msg", to: List<String> = emptyList(), dueAt: Long = 0L, extra: Map<String, Any> = emptyMap()): Boolean {
        // No internet: a plain message goes through nearby phones (Bluetooth), and into the chat as soon as any of
        // them has internet. It shows in this chat at once (written to the phone's own copy).
        if (kind == "msg" && to.isEmpty() && extra.isEmpty() && text.isNotBlank() && !Sos.online(ctx) && Sos.key(ctx) != null) {
            if (Sos.mode.value == "off") { Sos.autoRun = true; Sos.start(ctx, full = false) }
            Sos.send(ctx, "msg", text)
            return true
        }
        val fam = Sync.familyRef(ctx) ?: return false
        val now = System.currentTimeMillis()
        return try {
            val ref = fam.collection("chat").document()
            val write = ref.set(
                hashMapOf(
                    "text" to text.trim().take(1000), "from" to Sync.deviceName(ctx), "at" to now, "kind" to kind,
                    "to" to to, "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to dueAt,
                    "fromUid" to (FirebaseAuth.getInstance().currentUser?.uid ?: "")
                ) + extra
            )
            // Once the message is in the cloud, ask the push script to deliver it right away.
            if (kind != "system") bgScope.launch {
                if (kotlinx.coroutines.withTimeoutOrNull(15_000) { write.await(); true } == true) {
                    ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("push_last", Push.deliver(ctx, ref.id)).apply()
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Changes the text of a message this person wrote. True when saved (or queued offline). */
    suspend fun edit(ctx: Context, id: String, text: String): Boolean {
        val fam = Sync.familyRef(ctx) ?: return false
        return try {
            fam.collection("chat").document(id).update("text", text.trim().take(1000), "editedAt", System.currentTimeMillis()).await()
            true
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    /** Deletes a message this person wrote. */
    suspend fun delete(ctx: Context, id: String): Boolean {
        val fam = Sync.familyRef(ctx) ?: return false
        val blobs = messages.value.firstOrNull { it.id == id }?.let { listOf(it.voiceId, it.photoId, it.fileId) }.orEmpty().filter { it.isNotBlank() }
        return try {
            fam.collection("chat").document(id).delete().await()
            // The recording goes too (the rules let a parent delete it; otherwise it just stays unused).
            for (b in blobs) try { fam.collection("voice").document(b).delete().await() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            true
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    /** Puts an attachment in voice/{id} (≤ 700 KB: one document) and returns its id, or null when it did not go through. */
    suspend fun upload(ctx: Context, bytes: ByteArray, mime: String): String? {
        val fam = Sync.familyRef(ctx) ?: return null
        if (bytes.size.toLong() !in 1..Voice.MAX_BYTES || !Sos.online(ctx)) return null
        return try {
            val ref = fam.collection("voice").document()
            kotlinx.coroutines.withTimeoutOrNull(60_000) {
                ref.set(
                    mapOf(
                        "data" to android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP), "mime" to mime,
                        "at" to System.currentTimeMillis(), "from" to Sync.deviceName(ctx)
                    )
                ).await()
                ref.id
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** Sends a voice message: the recording to voice/{id}, then a chat line that points to it. */
    suspend fun sendVoice(ctx: Context, audio: File, sec: Int): Boolean {
        val fam = Sync.familyRef(ctx) ?: return false
        if (audio.length() !in 1..Voice.MAX_BYTES) return false
        return try {
            val ref = fam.collection("voice").document()
            ref.set(
                mapOf(
                    "data" to android.util.Base64.encodeToString(audio.readBytes(), android.util.Base64.NO_WRAP), "mime" to "audio/mp4",
                    "at" to System.currentTimeMillis(), "from" to Sync.deviceName(ctx)
                )
            ).await()
            // Keep my own copy, so it plays at once and offline.
            audio.copyTo(Voice.cached(ctx, ref.id), overwrite = true)
            send(ctx, "🎤 הודעה קולית (${Voice.len(sec)})", extra = mapOf("voiceId" to ref.id, "voiceSec" to sec))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    /** Sends a photo (made small first). [caption] is optional text under it. */
    suspend fun sendPhoto(ctx: Context, jpeg: ByteArray, caption: String): Boolean {
        val fam = Sync.familyRef(ctx) ?: return false
        if (jpeg.size !in 1..Photos.MAX_BYTES) return false
        return try {
            val ref = fam.collection("voice").document()
            ref.set(
                mapOf(
                    "data" to android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP), "mime" to "image/jpeg",
                    "at" to System.currentTimeMillis(), "from" to Sync.deviceName(ctx)
                )
            ).await()
            Photos.cached(ctx, ref.id).writeBytes(jpeg)
            send(ctx, caption.trim().ifBlank { "📷 תמונה" }, extra = mapOf("photoId" to ref.id))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    /** True when this device's user wrote [m] (by sign-in id; older messages by the device name). */
    fun isMine(ctx: Context, m: ChatMsg): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        // A message that came without a network was put in the chat by whichever phone got internet first.
        if (m.via == "mesh") return m.from.trim().equals(Sync.deviceName(ctx).trim(), true)
        return if (m.fromUid.isNotBlank() && uid != null) m.fromUid == uid else m.from.trim().equals(Sync.deviceName(ctx).trim(), true)
    }

    suspend fun system(ctx: Context, text: String) {
        send(ctx, text, kind = "system")
    }

    private suspend fun update(ctx: Context, id: String, field: FieldPath, value: Any) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            fam.collection("chat").document(id).update(field, value).await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    /** "seen" or "done" on an older reminder. */
    suspend fun ack(ctx: Context, id: String, state: String) = update(ctx, id, FieldPath.of("acks", Sync.deviceName(ctx)), state)

    /** "I'll take it" on an open task. */
    suspend fun claim(ctx: Context, id: String) = update(ctx, id, FieldPath.of("claimedBy"), Sync.deviceName(ctx))

    suspend fun done(ctx: Context, id: String) = update(ctx, id, FieldPath.of("doneBy"), Sync.deviceName(ctx))

    /** My reaction on a message; the same emoji again (or null) takes it off. */
    suspend fun react(ctx: Context, m: ChatMsg, emoji: String?) {
        val me = Sync.deviceName(ctx)
        val off = emoji == null || m.reactions[me] == emoji
        // Without internet the reaction also goes to nearby phones over Bluetooth (one with internet saves it).
        if (!Sos.online(ctx) && Sos.key(ctx) != null) Sos.sendReaction(ctx, m.id, if (off) "" else emoji!!)
        update(ctx, m.id, FieldPath.of("reactions", me), if (off) com.google.firebase.firestore.FieldValue.delete() else emoji!!)
    }

    const val NOTIF_CHAT = 60_000

    /** True while the chat screen is on screen: no notification for messages the person is already looking at. */
    @Volatile var chatOpen = false

    /** Each message is notified once, whether it came by push or by the background check. */
    @Synchronized private fun firstTime(ctx: Context, id: String): Boolean {
        val p = prefs(ctx)
        val seen = p.getString("notified_ids", "").orEmpty().split(',').filter { it.isNotBlank() }
        if (id in seen) return false
        p.edit().putString("notified_ids", (seen + id).takeLast(100).joinToString(",")).apply()
        return true
    }

    /** For messages notified elsewhere (offline messages): true the first time, and the chat won't notify it again. */
    fun markNotified(ctx: Context, id: String) = firstTime(ctx, id)

    /** Shows the notification for one message (from a push, or from the background check). */
    fun notify(ctx: Context, m: ChatMsg) {
        val me = Sync.deviceName(ctx)
        if (m.from.trim().equals(me.trim(), true) || m.kind == "system" || m.hidden) return
        // The family TV: messages, tasks and calls show over whatever is on the screen.
        if (Access.display(ctx)) {
            if (firstTime(ctx, m.id)) TvOverlay.onChat(ctx, m)
            return
        }
        if (m.kind == "call") {
            // A call rings only on the phones of the people it is for, even while the app is open.
            if (Intercom.isForMe(ctx, m.to) && firstTime(ctx, m.id)) Intercom.ring(ctx, m)
            return
        }
        if (chatOpen && Live.visible) return
        if (!firstTime(ctx, m.id)) return
        if (m.isTask) {
            if (!m.forMe(me)) return
            val nid = 61_000 + (m.id.hashCode() and 0xFFF)
            val actions = buildList {
                if (m.kind == "remind") {
                    add(action(ctx, m.id, "seen", "ראיתי", nid))
                    add(action(ctx, m.id, "ack_done", "בוצע", nid))
                } else {
                    if (m.open) add(action(ctx, m.id, "claim", "✋ אני לוקח", nid))
                    add(action(ctx, m.id, "done", "✓ בוצע", nid))
                }
            }
            val title = if (m.open) "📌 מי לוקח? ${m.from} ביקש/ה" else "📌 משימה מ${m.from}"
            val due = if (m.dueAt > 0) " · עד ${il.family.hub.sched.hm(msToMin(m.dueAt))}" else ""
            Notifier.show(ctx, nid, title, m.text + due, actions, openTab = 2)
        } else if (m.sos != null) {
            Notifier.show(ctx, 97_000 + (m.id.hashCode() and 0xFFF), m.text.substringBefore(":").ifBlank { "🆘" }, m.text.substringAfter(": "), openTab = 99)
        } else if (m.mentions(me)) {
            Notifier.show(ctx, 62_000 + (m.id.hashCode() and 0xFFF), "🔔 ${m.from} תייג/ה אותך", m.text, openTab = 2)
        } else {
            Notifier.show(ctx, NOTIF_CHAT, "💬 ${m.from.ifBlank { "משפחה" }}", m.text, openTab = 2)
        }
        val p = prefs(ctx)
        if (m.at > p.getLong("chat_notified", 0L)) p.edit().putLong("chat_notified", m.at).apply()
    }

    private fun msToMin(ms: Long): Int = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { it.hour * 60 + it.minute }

    private fun action(ctx: Context, id: String, state: String, label: String, nid: Int): NotificationCompat.Action {
        val i = Intent(ctx, ChatAckReceiver::class.java).putExtra("id", id).putExtra("state", state).putExtra("nid", nid)
        val pi = PendingIntent.getBroadcast(ctx, nid * 4 + state.hashCode().and(3), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Action(0, label, pi)
    }

    /** Called by the background sync: notifies about messages that arrived since the last check, and tasks that are due. */
    suspend fun checkNew(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        val p = prefs(ctx)
        val since = maxOf(p.getLong("chat_notified", 0L), p.getLong("chat_read", 0L))
        val list = try {
            fam.collection("chat").whereGreaterThan("at", since).orderBy("at").limit(50).get().await()
                .documents.mapNotNull { d -> d.data?.let { parse(d.id, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (list.isNotEmpty()) {
            if (since == 0L) {
                // First run on this phone: don't flood with history.
                p.edit().putLong("chat_notified", list.last().at).apply()
            } else {
                val me = Sync.deviceName(ctx)
                val already = p.getString("notified_ids", "").orEmpty().split(',').toSet()
                val others = list.filter { !it.from.trim().equals(me.trim(), true) && it.kind != "system" && !it.hidden && it.id !in already }
                others.filter { it.isTask }.forEach { notify(ctx, it) }
                val plain = others.filter { !it.isTask }
                if (plain.size == 1) notify(ctx, plain[0])
                else if (plain.size > 1) {
                    plain.forEach { firstTime(ctx, it.id) }
                    Notifier.show(ctx, NOTIF_CHAT, "💬 ${plain.size} הודעות חדשות במשפחה", plain.takeLast(6).joinToString("\n") { "${it.from}: ${it.text}" }, openTab = 2)
                }
                p.edit().putLong("chat_notified", list.last().at).apply()
            }
        }
        checkDue(ctx)
    }

    /** A task whose time has come (within the next 15 minutes) and is not done yet: remind the person who has it. */
    private suspend fun checkDue(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        val now = System.currentTimeMillis()
        val list = try {
            fam.collection("chat").whereGreaterThan("dueAt", now - 30 * 60_000).get().await()
                .documents.mapNotNull { d -> d.data?.let { parse(d.id, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val p = prefs(ctx)
        val sent = p.getStringSet("due_sent", emptySet())!!.toMutableSet()
        val me = Sync.deviceName(ctx)
        for (m in list) {
            if (m.done || m.dueAt > now + 15 * 60_000 || m.id in sent) continue
            if (!(m.mine(me) || m.open)) continue
            sent += m.id
            val nid = 62_000 + (m.id.hashCode() and 0xFFF)
            Notifier.show(
                ctx, nid, "⏰ הגיע הזמן", m.text + if (m.open) " · עוד אף אחד לא לקח" else "",
                listOfNotNull(if (m.open) action(ctx, m.id, "claim", "✋ אני לוקח", nid) else null, action(ctx, m.id, "done", "✓ בוצע", nid)),
                openTab = 0
            )
        }
        p.edit().putStringSet("due_sent", sent.toList().takeLast(200).toSet()).apply()
    }
}

/** Buttons on chat notifications: seen / done on reminders, take / done on tasks. */
class ChatAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val state = intent.getStringExtra("state") ?: "seen"
        NotificationManagerCompat.from(context).cancel(intent.getIntExtra("nid", 0))
        val pending = goAsync()
        val ctx = context.applicationContext
        bgScope.launch {
            try {
                when (state) {
                    "claim" -> FamilyChat.claim(ctx, id)
                    "done" -> FamilyChat.done(ctx, id)
                    "ack_done" -> FamilyChat.ack(ctx, id, "done")
                    else -> FamilyChat.ack(ctx, id, state)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
