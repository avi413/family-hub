package il.family.hub

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** One message in the family chat. kind: "msg", "remind" (a targeted reminder with seen/done) or "system". */
data class ChatMsg(
    val id: String,
    val text: String,
    val from: String,
    val at: Long,
    val kind: String,
    val to: List<String>,
    val acks: Map<String, String>
) {
    fun forMe(me: String) = kind == "remind" && (to.isEmpty() || to.any { it.trim().equals(me.trim(), true) })
}

/**
 * The family chat lives in Firestore (families/{code}/chat). While the app is open a listener keeps [messages]
 * current; in the background the 15-minute sync checks for new messages and reminders and notifies.
 */
object FamilyChat {
    val messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    /** Time of the newest message this person has seen in the chat screen (for the unread badge). */
    val readAt = MutableStateFlow(0L)
    private var reg: ListenerRegistration? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    @Suppress("UNCHECKED_CAST")
    private fun parse(id: String, m: Map<String, Any?>): ChatMsg? {
        val text = m["text"] as? String ?: return null
        return ChatMsg(
            id, text, m["from"] as? String ?: "", (m["at"] as? Number)?.toLong() ?: 0L, m["kind"] as? String ?: "msg",
            (m["to"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
            (m["acks"] as? Map<String, Any?>)?.mapValues { it.value as? String ?: "" } ?: emptyMap()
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
            }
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

    /** Sends a message. [to] names the people a reminder is for (empty = everybody). Returns false when offline or not in a family. */
    suspend fun send(ctx: Context, text: String, kind: String = "msg", to: List<String> = emptyList()): Boolean {
        val fam = Sync.familyRef(ctx) ?: return false
        val now = System.currentTimeMillis()
        return try {
            fam.collection("chat").add(
                hashMapOf(
                    "text" to text.trim().take(1000), "from" to Sync.deviceName(ctx), "at" to now, "kind" to kind,
                    "to" to to, "acks" to emptyMap<String, String>(),
                    "fromUid" to (FirebaseAuth.getInstance().currentUser?.uid ?: "")
                )
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun system(ctx: Context, text: String) {
        send(ctx, text, kind = "system")
    }

    /** "seen" or "done" by this person. */
    suspend fun ack(ctx: Context, id: String, state: String) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            fam.collection("chat").document(id).update(FieldPath.of("acks", Sync.deviceName(ctx)), state).await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    const val NOTIF_CHAT = 60_000

    /** Called by the background sync: notifies about messages that arrived since the last check. */
    suspend fun checkNew(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        val p = prefs(ctx)
        val since = maxOf(p.getLong("chat_notified", 0L), p.getLong("chat_read", 0L))
        val me = Sync.deviceName(ctx)
        val list = try {
            fam.collection("chat").whereGreaterThan("at", since).orderBy("at").limit(50).get().await()
                .documents.mapNotNull { d -> d.data?.let { parse(d.id, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (list.isEmpty()) return
        // First run on this phone: don't flood with history.
        if (since == 0L) {
            p.edit().putLong("chat_notified", list.last().at).apply()
            return
        }
        val others = list.filter { !it.from.trim().equals(me.trim(), true) }
        for (r in others.filter { it.forMe(me) && it.acks[me] == null }) notifyReminder(ctx, r)
        val plain = others.filter { it.kind != "remind" }
        if (plain.isNotEmpty()) {
            val lines = plain.takeLast(6).map { if (it.kind == "system") it.text else "${it.from}: ${it.text}" }
            Notifier.show(ctx, NOTIF_CHAT, if (plain.size == 1) "💬 ${plain[0].from.ifBlank { "משפחה" }}" else "💬 ${plain.size} הודעות חדשות במשפחה", lines.joinToString("\n"), openTab = 2)
        }
        p.edit().putLong("chat_notified", list.last().at).apply()
    }

    private fun notifyReminder(ctx: Context, r: ChatMsg) {
        val nid = 61_000 + (r.id.hashCode() and 0xFFF)
        fun action(state: String, label: String): NotificationCompat.Action {
            val i = Intent(ctx, ChatAckReceiver::class.java).putExtra("id", r.id).putExtra("state", state).putExtra("nid", nid)
            val pi = PendingIntent.getBroadcast(ctx, nid * 2 + if (state == "done") 1 else 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Action(0, label, pi)
        }
        Notifier.show(ctx, nid, "🔔 תזכורת מ${r.from}", r.text, listOf(action("seen", "ראיתי"), action("done", "בוצע")), openTab = 2)
    }
}

/** "Seen" / "Done" buttons on a reminder notification. */
class ChatAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val state = intent.getStringExtra("state") ?: "seen"
        NotificationManagerCompat.from(context).cancel(intent.getIntExtra("nid", 0))
        val pending = goAsync()
        bgScope.launch {
            try {
                FamilyChat.ack(context.applicationContext, id, state)
            } finally {
                pending.finish()
            }
        }
    }
}
