package il.family.hub

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import il.family.hub.parse.SmsParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Reads incoming notifications of WhatsApp and Gmail and keeps only those that look like a coupon or a delivery.
 * Needs the user to enable "Notification access" for the app. It sees only what the notification shows
 * (for e-mail: sender, subject and the first lines), never the full message.
 */
class NotifyListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg !in SOURCES) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (text.isBlank()) return
        val isMail = pkg == GMAIL
        val body = if (isMail) "$title\n$text" else text
        val type = SmsParser.classify(body) ?: return
        if (isMail) {
            val now = System.currentTimeMillis()
            val useful = if (type == "coupon") {
                SmsParser.parseCoupon(title, body, now).let { it.code != null || it.amount != null }
            } else {
                SmsParser.parseDelivery(title, body, now).let { it.code != null || it.pickupPoint != null }
            }
            if (!useful) return
        }
        val ctx = applicationContext
        scope.launch { Ingest.handle(ctx, title, body, notify = true) }
    }

    companion object {
        const val GMAIL = "com.google.android.gm"
        val SOURCES = setOf(GMAIL, "com.whatsapp", "com.whatsapp.w4b")
    }
}
