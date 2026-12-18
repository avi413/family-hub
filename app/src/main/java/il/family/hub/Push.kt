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
