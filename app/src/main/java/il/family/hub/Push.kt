package il.family.hub

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Instant notifications. Each phone stores its push token under families/{code}/devices/{uid}; a cloud function
 * (functions/index.js) sends a push to the family's phones when a chat message or task is added.
 */
object Push {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    /** The last push that reached this phone (for the settings screen; updates live). */
    val lastReceived = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    fun loadLast(ctx: Context) { if (lastReceived.value == null) lastReceived.value = prefs(ctx).getString("push_received", null) }

    /** Address of the family's free push script (Google Apps Script web app), shared through the family's config. */
    fun url(ctx: Context): String = prefs(ctx).getString("push_url", "").orEmpty()

    /** Reads the family's push address (set once by a parent in the settings). */
    suspend fun loadUrl(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val d = fam.collection("config").document("push").get().await()
            var u = d.getString("url").orEmpty()
            var shared = d.getBoolean("shared") == true
            // A family that never chose a script uses the app's own one, written to its settings so the children's
            // phones, the computer and the agents have it too.
            if ((!d.exists() || shared) && Access.secure(ctx) && Access.role.value.canEdit()) {
                val app = appUrl()
                if (app != null && app != u) {
                    fam.collection("config").document("push").set(mapOf("url" to app, "shared" to true)).await()
                    u = app
                    shared = true
                }
            }
            prefs(ctx).edit().putString("push_url", u).putBoolean("push_shared", shared).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    private val appDoc get() = com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("app").document("push")

    /** The script that new families use by themselves (set once by the app's owner). Null when there is none. */
    private suspend fun appUrl(): String? = try {
        appDoc.get().await().getString("url")?.takeIf { it.startsWith("https://script.google.com/") }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { null } // the rules on the server may be older than the app

    /** True when this family uses the app's own script. */
    fun shared(ctx: Context): Boolean = prefs(ctx).getBoolean("push_shared", false)

    /** Offers this family's script to every new family. Null = ok, else a message. */
    suspend fun offerToAll(ctx: Context): String? {
        val uid = Account.user()?.uid ?: return "צריך להתחבר עם גוגל קודם"
        return try {
            kotlinx.coroutines.withTimeoutOrNull(15_000) {
                appDoc.set(mapOf("url" to url(ctx), "ownerUid" to uid)).await()
                true
            } ?: return "אין חיבור. נסו שוב."
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "לא נשמר. קודם מפרסמים את קובץ החוקים החדש (${e.message})"
        }
    }

    /** Saves the address for the whole family and checks that the script answers. Null = ok, else a message. */
    suspend fun setUrl(ctx: Context, url: String): String? {
        val clean = url.trim()
        if (clean.isNotEmpty() && !clean.startsWith("https://script.google.com/")) return "הכתובת צריכה להתחיל ב-https://script.google.com/"
        if (clean.isNotEmpty()) {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val c = java.net.URL(clean).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 15_000; c.readTimeout = 15_000; c.instanceFollowRedirects = true
                    val body = c.inputStream.bufferedReader().use { it.readText() }
                    body.trim() == "ok"
                } catch (_: Exception) { false }
            }
            if (!ok) return "הסקריפט לא ענה. בדקו שהפרסום הוא Web app עם גישה ל-Anyone"
        }
        val fam = Sync.familyRef(ctx) ?: return "קודם מחברים את המשפחה"
        return try {
            fam.collection("config").document("push").set(mapOf("url" to clean)).await()
            prefs(ctx).edit().putString("push_url", clean).putBoolean("push_shared", false).apply()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "השמירה נכשלה: ${e.message}"
        }
    }

    /** Asks the family's push script to deliver a chat message that was just written. Returns the script's answer. */
    suspend fun deliver(ctx: Context, messageId: String): String {
        val url = url(ctx).ifBlank { return "אין כתובת סקריפט בטלפון הזה" }
        val fam = Sync.familyCode(ctx) ?: return "לא מחובר למשפחה"
        return try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                c.setRequestProperty("Content-Type", "application/json")
                val body = org.json.JSONObject().put("fam", fam).put("id", messageId).toString()
                c.outputStream.use { it.write(body.toByteArray()) }
                val code = c.responseCode
                val text = try { (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Exception) { "" }
                c.disconnect()
                "HTTP $code: ${text.take(200)}"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "שגיאה: ${e.message}"
        }
    }

    /** Step by step check of instant notifications, in Hebrew, for the settings screen. */
    suspend fun diagnose(ctx: Context): String {
        val lines = mutableListOf<String>()
        loadUrl(ctx)
        lines += if (url(ctx).isBlank()) "✗ אין כתובת סקריפט" else "✓ יש כתובת סקריפט"
        val token = try { FirebaseMessaging.getInstance().token.await() } catch (e: Exception) { null }
        lines += if (token == null) "✗ הטלפון לא קיבל מזהה התראות מגוגל" else "✓ לטלפון יש מזהה התראות"
        if (token != null) save(ctx, token)
        val fam = Sync.familyRef(ctx)
        if (fam == null) {
            lines += "✗ לא מחובר למשפחה"
            return lines.joinToString("\n")
        }
        val devices = try { fam.collection("devices").get().await().size() } catch (e: Exception) { -1 }
        lines += if (devices < 0) "• לא ניתן לספור טלפונים רשומים (תקין אחרי פרסום החוקים)" else "✓ טלפונים רשומים במשפחה: $devices"
        val ref = fam.collection("chat").document()
        try {
            ref.set(
                hashMapOf(
                    "text" to "🔔 בדיקת התראות", "from" to Sync.deviceName(ctx), "at" to System.currentTimeMillis(), "kind" to "msg",
                    "to" to emptyList<String>(), "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to 0L,
                    "fromUid" to (FirebaseAuth.getInstance().currentUser?.uid ?: "")
                )
            ).await()
            lines += "✓ הודעת בדיקה נכתבה לצ'אט"
        } catch (e: Exception) {
            lines += "✗ הודעת הבדיקה לא נכתבה: ${e.message}"
            return lines.joinToString("\n")
        }
        lines += "תשובת הסקריפט: " + deliver(ctx, ref.id)
        return lines.joinToString("\n")
    }

    suspend fun register(ctx: Context) {
        try {
            val token = FirebaseMessaging.getInstance().token.await()
            save(ctx, token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }

    suspend fun save(ctx: Context, token: String) {
        val fam = Sync.familyRef(ctx) ?: return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        try {
            fam.collection("devices").document(uid).set(
                mapOf("token" to token, "name" to Sync.deviceName(ctx), "updatedAt" to System.currentTimeMillis())
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
    }
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        bgScope.launch { Push.save(applicationContext, token) }
    }

    override fun onMessageReceived(msg: RemoteMessage) {
        val d = msg.data
        // Remember the last push for the settings screen (shows that pushes reach this phone).
        val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " · " + (d["sender"] ?: d["from"] ?: "") + ": " + (d["text"] ?: "").take(40)
        applicationContext.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE).edit().putString("push_received", line).apply()
        Push.lastReceived.value = line
        if (d["type"] != "chat") return
        val m = FamilyChat.parse(
            d["id"] ?: return,
            mapOf(
                "text" to d["text"], "from" to (d["sender"] ?: d["from"]), "at" to d["at"]?.toLongOrNull(), "kind" to d["kind"],
                "to" to d["to"]?.split('\n')?.filter { it.isNotBlank() }, "dueAt" to d["dueAt"]?.toLongOrNull(),
                "claimedBy" to "", "doneBy" to ""
            )
        ) ?: return
        // Android lets an app start its emergency listener from an urgent push (it is high priority).
        val notMine = !m.from.trim().equals(Sync.deviceName(applicationContext).trim(), true)
        if (m.text.contains(Sos.START_TEXT.take(30)) && notMine) {
            Sos.start(applicationContext, full = true, bg = true)
        }
        // "Where is everyone?": this phone answers with its position, quietly (no chat line, no notification).
        if (m.text == Sos.ASK_TEXT && notMine && System.currentTimeMillis() - m.at < 30 * 60_000L) Sos.answer(applicationContext)
        if (notMine && Sos.stopIsForMe(applicationContext, m.text) && Sos.mode.value == "full") Sos.end(applicationContext)
        if (m.text.startsWith(Sos.OUTING_TEXT) && notMine) {
            Sos.outingUntil.value = System.currentTimeMillis() + 12 * 3_600_000L // until the real end time is read
            bgScope.launch { Sos.prepare(applicationContext) }
            if (Sos.mode.value == "off" && !Sos.localOff(applicationContext)) Sos.start(applicationContext, full = false, bg = true)
        }
        if (m.text.startsWith(Sos.OUTING_END_TEXT) && notMine) {
            Sos.outingUntil.value = 0L
            bgScope.launch { Sos.prepare(applicationContext) }
            if (Sos.online(applicationContext) && Sos.mode.value == "standby") Sos.stop(applicationContext)
        }
        FamilyChat.notify(applicationContext, m)
        // A family phone without internet nearby: pass the message on to it over Bluetooth.
        Sos.bridgeOut(applicationContext, m)
        if (m.kind == "task") bgScope.launch { FamilyChat.refreshTasks(applicationContext) }
    }
}
