package il.family.hub

import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Bluetooth heard a family shout while the app was asleep (see Shout.watch). */
class ShoutWakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val list: List<ScanResult> = (if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)) ?: return
        if (list.isEmpty()) return
        val done = goAsync()
        Handler(Looper.getMainLooper()).post {
            try { Shout.wake(ctx, list) } catch (_: Exception) { }
            // A few seconds for the message to reach the cloud.
            Handler(Looper.getMainLooper()).postDelayed({ done.finish() }, 8_000)
        }
    }
}
