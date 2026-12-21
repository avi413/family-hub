package il.family.hub

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update from the "latest" GitHub release: the build number is the GitHub run number (= versionCode).
 * Builds are published to a public repo that holds only the APKs (family-hub-releases), so the code repo can be
 * private. The code repo's own release is the fallback while it is public (older versions download from there).
 */
object Updater {
    const val RELEASES = "https://github.com/avi413/family-hub-releases/releases/download/latest/"
    private const val LEGACY = "https://github.com/avi413/family-hub/releases/download/latest/"
    /** Where the last version number came from: the files are downloaded from the same place. */
    @Volatile private var base = RELEASES
    val current: Int get() = BuildConfig.VERSION_CODE
    /** This build's APK in the place the last version number came from. */
    fun apkUrl(): String = base + if (BuildConfig.BUILD_TYPE == "tv") "family-hub-tv.apk" else "family-hub-lite.apk"

    /** Way out when Android's installer stays silent: the browser downloads the APK and the person opens it. */
    fun manual(ctx: Context) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { toast(ctx, "לא נמצא דפדפן לפתיחת הקישור.") }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
        }

    /** The newest published build number, or null when it can't be reached. */
    suspend fun latestBuild(): Int? = withContext(Dispatchers.IO) {
        for (b in listOf(RELEASES, LEGACY)) {
            val v = try {
                val c = open(b + "version.txt")
                try {
                    if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText().trim().toIntOrNull() } else null
                } finally { c.disconnect() }
            } catch (e: Exception) {
                null
            }
            if (v != null) { base = b; return@withContext v }
        }
        null
    }

    /**
     * Downloads the newest build straight into the installer (no copy in between, which matters on TV boxes with
     * little storage), then asks Android to install it.
     */
    private suspend fun downloadAndInstall(ctx: Context, onProgress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        File(ctx.cacheDir, "updates").deleteRecursively() // copies left by older versions of the updater
        latestBuild() // picks the place that has the newest build
        val c = open(apkUrl())
        val pi = ctx.packageManager.packageInstaller
        var id = -1
        try {
            val code = c.responseCode
            if (code != 200) throw java.io.IOException("HTTP $code")
            val total = c.contentLengthLong
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (total > 0) params.setSize(total)
            // From the second self-update on, Android 12+ can install without asking again.
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            id = pi.createSession(params)
            pi.openSession(id).use { s ->
                c.inputStream.use { inp ->
                    s.openWrite("update", 0, if (total > 0) total else -1).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var last = -1
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val p = (done * 100 / total).toInt()
                                if (p != last) { last = p; onProgress(p) }
                            }
                        }
                        s.fsync(out)
                    }
                }
                val intent = Intent(ctx, UpdateReceiver::class.java).setAction("il.family.hub.UPDATE_STATUS")
                UpdateState.status = ""
                UpdateState.answered = false
                val pending = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            if (id >= 0) try { pi.abandonSession(id) } catch (_: Exception) { }
            throw e
        } finally {
            c.disconnect()
        }
    }

    /** Downloads and installs the newest build. Returns a message to show when something needs the person's attention. */
    suspend fun updateNow(ctx: Context, onProgress: (Int) -> Unit): String? {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            return try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                "אשרו לאפליקציה \"התקנת אפליקציות\" במסך שנפתח, חזרו לכאן ולחצו עדכון שוב."
            } catch (_: Exception) {
                // Some TVs have no such screen: the setting is under Security & restrictions → Unknown sources.
                "צריך לאשר לאפליקציה להתקין עדכונים: הגדרות ← העדפות מכשיר ← אבטחה והגבלות ← מקורות לא ידועים ← משפחה. אחר כך לחצו עדכון שוב."
            }
        }
        var lastError: Exception? = null
        for (attempt in 1..3) {
            try {
                downloadAndInstall(ctx, onProgress)
                return null
            } catch (e: Exception) {
                lastError = e
                val m = e.message.orEmpty()
                // No point retrying when the box is full.
                if (m.contains("space", true) || m.contains("ENOSPC") || m.contains("allocate", true)) break
                kotlinx.coroutines.delay(3000L * attempt)
            }
        }
        val e = lastError ?: return null
        val m = e.message.orEmpty()
        return when {
            m.contains("space", true) || m.contains("ENOSPC") || m.contains("allocate", true) ->
                "אין מספיק מקום פנוי במכשיר. פנו מקום (הגדרות ← אחסון) ונסו שוב."
            m.startsWith("HTTP") -> "הגרסה החדשה עוד לא מוכנה להורדה ($m). נסו שוב בעוד כמה דקות."
            e is java.net.SocketTimeoutException || e is java.net.UnknownHostException ->
                "אין חיבור יציב לאינטרנט. בדקו את החיבור ונסו שוב."
            else -> "העדכון נכשל (${e.javaClass.simpleName}: ${m.take(80)}). נסו שוב."
        }
    }
}

/** Receives the installer's progress; asks the person to confirm when Android needs that. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        UpdateState.answered = true
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) UpdateState.status = "אנדרואיד ביקש אישור אבל לא שלח מסך התקנה."
                if (confirm != null) {
                    UpdateState.status = "מחכה לאישור ההתקנה."
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    // The open screen launches it (an activity may always start one; a receiver often may not).
                    UpdateState.confirm = confirm
                    // Android may quietly block opening the install window from the background (the person saw the
                    // download finish and then nothing): a notification to tap always works.
                    try {
                        val tap = PendingIntent.getActivity(c, 99_002, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        Notifier.ensureChannel(c)
                        if (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                            androidx.core.app.NotificationManagerCompat.from(c).notify(99_002,
                                androidx.core.app.NotificationCompat.Builder(c, "hub").setSmallIcon(android.R.drawable.stat_sys_download_done)
                                    .setContentTitle("⬆️ העדכון ירד: לחצו להתקנה").setContentText("לחיצה פותחת את מסך ההתקנה של אנדרואיד")
                                    .setContentIntent(tap).setAutoCancel(true).build())
                    } catch (_: Exception) { }
                    try { c.startActivity(confirm) } catch (_: Exception) { }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> { UpdateState.confirm = null; UpdateState.status = "הותקן." }
            else -> {
                UpdateState.confirm = null
                val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                val why = when (st) {
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "הטלפון חסם את ההתקנה. בסמסונג: הגדרות ← אבטחה ← חוסם אוטומטי (Auto Blocker) לכבות, ולנסות שוב."
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "ההתקנה בוטלה. לחצו עדכון שוב ואשרו."
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "אין מספיק מקום פנוי בטלפון."
                    else -> i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "אפשר להוריד ידנית מהקישור"
                }
                UpdateState.status = "העדכון לא הושלם (קוד $st): $why"
                Health.error(c, "update", Exception("status $st: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"))
                Notifier.show(c, 99_001, "העדכון לא הושלם (קוד $st)", why)
            }
        }
    }
}

/** Newest build seen on GitHub when it is newer than this install (Compose state, so the cards update by themselves). */
object UpdateState {
    var available by mutableStateOf<Int?>(null)
    /** Android's "install?" screen for a downloaded update, waiting to be opened by a visible screen. */
    var confirm by mutableStateOf<Intent?>(null)
    /** What Android's installer last said, shown on the update card ("" = nothing yet). */
    var status by mutableStateOf("")
    /** Whether the installer answered at all since the last download. */
    var answered by mutableStateOf(false)

    suspend fun refresh() {
        val l = Updater.latestBuild() ?: return
        available = if (l > Updater.current) l else null
    }
}

/**
 * Opens Android's install screen once the update has downloaded, from the open screen of the app (owner, Dec 2026:
 * "the download finishes and nothing happens": Android blocks it when it comes from the background receiver).
 * Waits until the screen is in front, so coming back to the app opens it too. Put once at the root of each activity.
 */
@Composable
fun PendingInstall() {
    val ctx = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            androidx.compose.runtime.snapshotFlow { UpdateState.confirm }.collect { i ->
                if (i != null) {
                    UpdateState.confirm = null
                    try { ctx.startActivity(i) } catch (e: Exception) { toast(ctx, "לא נפתח מסך ההתקנה. לחצו על ההתראה \"העדכון ירד\" למעלה.") }
                }
            }
        }
    }
}

/** [full] = the settings version (always visible, with a check button); otherwise a banner shown only when an update exists. */
@Composable
fun UpdateCard(full: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val avail = UpdateState.available
    var progress by remember { mutableIntStateOf(-1) }
    var msg by remember { mutableStateOf("") }
    /** The download finished and Android didn't answer, or answered with a failure: offer the browser download. */
    var stuck by remember { mutableStateOf(false) }
    if (!full && avail == null) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = if (avail != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (avail != null) "🎁 יש גרסה חדשה" else "📲 עדכון האפליקציה",
                fontSize = 17.sp, fontWeight = FontWeight.Bold
            )
            Text(
                if (avail != null) "הגרסה שלכם ${Updater.current}, החדשה ${avail}. " + (UpdateState.status.ifBlank { msg }).ifBlank { "העדכון לוקח כמה שניות ושומר את כל המידע." }
                else "הגרסה שלכם ${Updater.current}." + if (msg.isNotBlank()) " $msg" else "",
                fontSize = 14.sp
            )
            if (progress >= 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.padding(2.dp))
                    Text(if (progress >= 100) "מתקין..." else "מוריד... $progress%", fontSize = 14.sp)
                }
            } else if (avail != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        msg = ""
                        stuck = false
                        UpdateState.status = ""
                        scope.launch {
                            progress = 0
                            val problem = Updater.updateNow(ctx) { progress = it }
                            progress = -1
                            if (problem != null) { toast(ctx, problem); return@launch }
                            msg = "ירד, פותח את מסך ההתקנה..."
                            // Owner, Dec 2026: downloaded, then no install screen and no notification. Give Android
                            // a few seconds; if it stays silent or refuses, offer the browser download.
                            kotlinx.coroutines.delay(12_000)
                            if (!UpdateState.answered) msg = "אנדרואיד לא פתח את מסך ההתקנה. אפשר להוריד דרך הדפדפן ולפתוח את הקובץ."
                            stuck = !UpdateState.answered || UpdateState.status.startsWith("העדכון לא הושלם")
                        }
                    }) { Text(if (stuck) "לנסות שוב" else "עדכון עכשיו") }
                    if (stuck || UpdateState.status.startsWith("העדכון לא הושלם"))
                        OutlinedButton(onClick = { Updater.manual(ctx) }) { Text("הורדה בדפדפן") }
                }
            }
            if (full && progress < 0) {
                OutlinedButton(onClick = {
                    msg = "בודק..."
                    scope.launch {
                        val l = Updater.latestBuild()
                        if (l == null) msg = "אין חיבור כרגע."
                        else { UpdateState.available = if (l > Updater.current) l else null; msg = if (l > Updater.current) "" else "זו הגרסה האחרונה." }
                    }
                }) { Text("בדיקת עדכון") }
            }
        }
    }
}
