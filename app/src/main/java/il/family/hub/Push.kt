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

    /** Address of the family's free push script (Google Apps Script web app), shared through the family's config. */
    fun url(ctx: Context): String = prefs(ctx).getString("push_url", "").orEmpty()

    /** Reads the family's push address (set once by a parent in the settings). */
    suspend fun loadUrl(ctx: Context) {
        val fam = Sync.familyRef(ctx) ?: return
        try {
            val u = fam.collection("config").document("push").get().await().getString("url").orEmpty()
            prefs(ctx).edit().putString("push_url", u).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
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
            prefs(ctx).edit().putString("push_url", clean).apply()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "השמירה נכשלה: ${e.message}"
        }
    }

    /** Asks the family's push script to deliver a chat message that was just written. */
    suspend fun deliver(ctx: Context, messageId: String) {
        val url = url(ctx).ifBlank { return }
        val fam = Sync.familyCode(ctx) ?: return
        try {
            val idToken = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token ?: return
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                c.setRequestProperty("Content-Type", "application/json")
                val body = org.json.JSONObject().put("idToken", idToken).put("fam", fam).put("id", messageId).toString()
                c.outputStream.use { it.write(body.toByteArray()) }
                c.responseCode
                c.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { }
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
        if (d["type"] != "chat") return
        val m = FamilyChat.parse(
            d["id"] ?: return,
            mapOf(
                "text" to d["text"], "from" to d["from"], "at" to d["at"]?.toLongOrNull(), "kind" to d["kind"],
                "to" to d["to"]?.split('\n')?.filter { it.isNotBlank() }, "dueAt" to d["dueAt"]?.toLongOrNull(),
                "claimedBy" to "", "doneBy" to ""
            )
        ) ?: return
        FamilyChat.notify(applicationContext, m)
    }
}
