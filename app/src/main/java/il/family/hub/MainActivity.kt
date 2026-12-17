package il.family.hub

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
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
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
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
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val ctx = applicationContext
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Ingest.handle(ctx, "שיתוף", text, notify = false) }
            val msg = when (r) {
                Ingest.Result.COUPON -> "נוסף קופון"
                Ingest.Result.DELIVERY -> "נוסף משלוח"
                Ingest.Result.DUPLICATE -> "ההודעה כבר קיימת"
                Ingest.Result.IGNORED -> "לא זוהה כקופון או משלוח. אפשר להוסיף ידנית בכפתור +"
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        val ctx = applicationContext
        lifecycleScope.launch(Dispatchers.IO) { Sync.start(ctx) }
    }

    override fun onStop() {
        Sync.stop()
        super.onStop()
    }
}
