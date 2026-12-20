package il.family.hub

import android.app.Application
import androidx.work.Constraints
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Alerts.applyFamilyZone(this)
        Notifier.ensureChannel(this)
        // Firebase AI Logic only answers apps that pass App Check. This build is installed by hand, so it uses the
        // debug provider: each phone makes its own secret, which is then allowed once in the Firebase console.
        try {
            val appCheck = FirebaseAppCheck.getInstance()
            appCheck.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance())
            appCheck.getAppCheckToken(false)
        } catch (e: Exception) {
            // scanning will report the problem
        }
        // Every phone listens quietly for a nearby family phone without internet (Bluetooth does it, not the app).
        try { Shout.watch(this) } catch (_: Exception) { }
        // While the app is alive: the moment the internet goes away, start talking through nearby phones.
        try {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onLost(network: android.net.Network) { android.os.Handler(mainLooper).postDelayed({ try { Sos.autoCheck(this@App) } catch (_: Exception) { } }, 5_000) }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                    if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        android.os.Handler(mainLooper).postDelayed({ try { Sos.autoCheck(this@App) } catch (_: Exception) { } }, 5_000)
                }
            })
        } catch (_: Exception) { }
        val wm = WorkManager.getInstance(this)
        wm.enqueueUniquePeriodicWork(
            "reminders",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReminderWorker>(6, TimeUnit.HOURS).build()
        )
        wm.enqueueUniquePeriodicWork(
            "activity-reminders",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ActivityReminderWorker>(15, TimeUnit.MINUTES).build()
        )
        wm.enqueueUniquePeriodicWork(
            "family-sync",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }
}
