package il.family.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.launch

/** Quick answers to a call straight from the notification ("אני בא/ה", "עוד 5 דקות"). */
class CallReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val text = i.getStringExtra("text") ?: return
        NotificationManagerCompat.from(ctx).cancel(i.getIntExtra("nid", 0))
        val pending = goAsync()
        bgScope.launch {
            try { FamilyChat.send(ctx.applicationContext, text) } finally { pending.finish() }
        }
    }
}
