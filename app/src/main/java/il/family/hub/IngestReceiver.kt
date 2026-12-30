package il.family.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Background entry for automation apps (MacroDroid, Tasker). Send a broadcast with action
 * "il.family.hub.INGEST" and string extras "text" (the message) and optionally "sender".
 * Needs no permissions in this app.
 */
class IngestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text")?.takeIf { it.isNotBlank() } ?: return
        val sender = intent.getStringExtra("sender") ?: ""
        val ctx = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                IntakeLog.save(ctx, "אוטומציה", Ingest.handle(ctx, sender, text, notify = true))
            } finally {
                pending.finish()
            }
        }
    }
}
