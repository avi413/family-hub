package il.family.hub

import android.content.Context
import java.io.File

object AppCheckInfo {
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** The secret the App Check debug provider made for this phone (it is what gets allowed in the Firebase console). */
    fun debugToken(ctx: Context): String? {
        val dir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        val files = dir.listFiles { f -> f.name.contains("appcheck", true) && f.name.contains("debug", true) } ?: return null
        for (f in files) {
            val m = try { uuid.find(f.readText()) } catch (e: Exception) { null }
            if (m != null) return m.value
        }
        return null
    }
}
