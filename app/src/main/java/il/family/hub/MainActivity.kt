package il.family.hub

import android.content.Intent
import android.net.Uri
import il.family.hub.parse.ChatImport
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // On a TV (also when opened from an installer's "Open" button) the family screen is shown, not the phone app.
        if (isTvDevice(this)) {
            startActivity(Intent(this, TvActivity::class.java))
            finish()
            return
        }
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                HubTheme {
                    Surface(Modifier.fillMaxSize()) { HubApp() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Text shared to the app ("Share" menu, or an automation app sending ACTION_SEND text/plain). */
    private fun handleShare(intent: Intent?) {
        intent?.getIntExtra("tab", -1)?.takeIf { it >= 0 }?.let { Nav.tab = it }
        intent?.getStringExtra("task")?.takeIf { it.isNotBlank() }?.let { Nav.task = it }
        if (intent?.action == "il.family.hub.SOS") Nav.tab = 99
        if (intent?.action != Intent.ACTION_SEND) return
        val ctx = applicationContext
        if (intent.type?.startsWith("image/") == true) {
            @Suppress("DEPRECATION")
            val img = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (img != null) ScanInbox.uri = img
            return
        }
        @Suppress("DEPRECATION")
        val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (stream != null) {
            // A WhatsApp "export chat" text file: import every message that looks like a coupon or a delivery.
            lifecycleScope.launch {
                val n = withContext(Dispatchers.IO) {
                    val content = try {
                        ctx.contentResolver.openInputStream(stream)?.bufferedReader()?.use { it.readText() }
                    } catch (e: Exception) { null } ?: return@withContext -1
                    var added = 0
                    for (m in ChatImport.parse(content)) {
                        val r = Ingest.handle(ctx, m.sender, m.text, m.at, notify = false)
                        if (r == Ingest.Result.COUPON || r == Ingest.Result.DELIVERY) added++
                    }
                    added
                }
                Toast.makeText(
                    ctx,
                    if (n < 0) "לא הצלחתי לקרוא את הקובץ" else "נקלטו $n פריטים מהצ'אט",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Ingest.handle(ctx, "שיתוף", text, notify = false, allowAi = true) }
            val msg = when (r) {
                Ingest.Result.COUPON -> "נוסף קופון"
                Ingest.Result.DELIVERY -> "נוסף משלוח"
                Ingest.Result.UPDATED -> "הפרטים עודכנו"
                Ingest.Result.DUPLICATE -> "ההודעה כבר קיימת"
                Ingest.Result.SOS -> "עודכן במסך החירום"
                Ingest.Result.IGNORED -> "לא זוהה כקופון או משלוח, גם לא בעזרת AI. אפשר להוסיף ידנית בכפתור +"
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        val ctx = applicationContext
        Live.acquire(ctx)
        // No internet right now: start talking through nearby phones (allowed while the app is open).
        try { Sos.autoCheck(ctx, bg = false) } catch (_: Exception) { }
        // Calendar changes come in when the app opens (at most every 10 minutes).
        lifecycleScope.launch {
            try { GCal.sync(ctx) } catch (e: Exception) { Health.error(ctx, "calendar", e) }
            Health.publish(ctx)
        }
    }

    override fun onStop() {
        Live.release()
        super.onStop()
    }
}


fun isTvDevice(ctx: android.content.Context): Boolean {
    val ui = ctx.getSystemService(android.app.UiModeManager::class.java)
    return ui?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
        ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
}
