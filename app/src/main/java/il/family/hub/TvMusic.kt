package il.family.hub

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Station(val name: String, val url: String, val tags: String = "")

/** Music on the TV while the board or the screensaver is shown: internet radio that plays under the board. */
object TvMusic {
    private const val PREFS = "tv_music"
    private var player: ExoPlayer? = null
    private val _now = MutableStateFlow<Station?>(null)
    val now: StateFlow<Station?> = _now
    private val _status = MutableStateFlow("")
    /** "" while playing normally, otherwise a short line such as loading or an error. */
    val status: StateFlow<String> = _status
    private var resumeOnStart = false

    private fun player(ctx: Context): ExoPlayer = player ?: ExoPlayer.Builder(ctx.applicationContext).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                _status.value = when (state) {
                    Player.STATE_BUFFERING -> "טוען…"
                    Player.STATE_READY -> ""
                    else -> _status.value
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                _status.value = "התחנה לא זמינה כרגע. נסו תחנה אחרת"
            }
        })
        player = this
    }

    fun play(ctx: Context, s: Station) {
        val p = player(ctx)
        p.setMediaItem(MediaItem.fromUri(s.url))
        p.prepare()
        p.play()
        _now.value = s
        _status.value = "טוען…"
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("last", encode(listOf(s))).apply()
    }

    fun stop() {
        player?.stop()
        _now.value = null
        _status.value = ""
    }

    fun toggle(ctx: Context) {
        if (_now.value != null) stop() else last(ctx)?.let { play(ctx, it) }
    }

    fun isPlaying() = _now.value != null

    /** The TV app went to the background: music stops, and comes back when the board returns. */
    fun onStop() {
        resumeOnStart = _now.value != null
        player?.pause()
    }

    fun onStart() {
        if (resumeOnStart) player?.play()
        resumeOnStart = false
    }

    fun last(ctx: Context): Station? = decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", null)).firstOrNull()

    fun favorites(ctx: Context): List<Station> = decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("favs", null))

    fun toggleFavorite(ctx: Context, s: Station): List<Station> {
        val cur = favorites(ctx)
        val next = if (cur.any { it.url == s.url }) cur.filter { it.url != s.url } else cur + s
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("favs", encode(next)).apply()
        return next
    }

    private fun encode(list: List<Station>) = JSONArray(list.map { JSONObject().put("name", it.name).put("url", it.url).put("tags", it.tags) }).toString()

    private fun decode(raw: String?): List<Station> = try {
        val a = JSONArray(raw ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { Station(it.optString("name"), it.optString("url"), it.optString("tags")) }
    } catch (_: Exception) {
        emptyList()
    }

    // The free, open Radio Browser directory (no key). Only secure (https) streams are used.
    private val servers = listOf("de2.api.radio-browser.info", "fi1.api.radio-browser.info", "de1.api.radio-browser.info")

    suspend fun stations(query: String = ""): List<Station> = withContext(Dispatchers.IO) {
        val q = if (query.isBlank()) "countrycode=IL&order=clickcount" else "name=" + URLEncoder.encode(query.trim(), "UTF-8") + "&order=clickcount"
        for (host in servers) {
            try {
                val c = URL("https://$host/json/stations/search?$q&reverse=true&hidebroken=true&is_https=true&limit=60").openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", "FamilyHub/1.0")
                c.connectTimeout = 6000
                c.readTimeout = 8000
                val a = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
                return@withContext (0 until a.length()).map { a.getJSONObject(it) }
                    .map { Station(it.optString("name").trim(), it.optString("url_resolved").ifBlank { it.optString("url") }, it.optString("tags")) }
                    .filter { it.name.isNotBlank() && it.url.startsWith("https://") }
                    .distinctBy { it.name.lowercase() }
            } catch (_: Exception) {
                continue
            }
        }
        emptyList()
    }

    /** Music apps installed on the TV that can be opened instead (they take over the screen). */
    fun musicApps(ctx: Context): List<Pair<String, Intent>> = listOf(
        "Spotify" to listOf("com.spotify.tv.android", "com.spotify.music"),
        "YouTube Music" to listOf("com.google.android.youtube.tvmusic", "com.google.android.apps.youtube.music"),
        "Apple Music" to listOf("com.apple.android.music")
    ).mapNotNull { (name, pkgs) ->
        pkgs.firstNotNullOfOrNull { ctx.packageManager.getLeanbackLaunchIntentForPackage(it) ?: ctx.packageManager.getLaunchIntentForPackage(it) }?.let { name to it }
    }
}

/** A row that shows clearly when the remote is on it. */
@Composable
internal fun TvRow(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Row(
        modifier.fillMaxWidth().scale(if (focused) 1.02f else 1f).clip(RoundedCornerShape(14.dp))
            .background(if (focused) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .border(if (focused) 3.dp else 0.dp, if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), content = content
    )
}

/** The music picker on the TV: favorites, popular Israeli stations, search, and installed music apps. */
@Composable
fun MusicPanel(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val now by TvMusic.now.collectAsState()
    val status by TvMusic.status.collectAsState()
    var favs by remember { mutableStateOf(TvMusic.favorites(ctx)) }
    var list by remember { mutableStateOf<List<Station>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var searched by remember { mutableStateOf("") }
    val apps = remember { TvMusic.musicApps(ctx) }
    val first = remember { FocusRequester() }
    LaunchedEffect(searched) {
        loading = true
        list = TvMusic.stations(searched)
        loading = false
    }
    LaunchedEffect(Unit) { delay(150); try { first.requestFocus() } catch (_: Exception) { } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.62f).fillMaxHeight(0.9f), shape = RoundedCornerShape(28.dp)) {
            LazyColumn(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text("🎵 מוזיקה", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                    Text("המוזיקה מתנגנת והלוח נשאר על המסך. ⏯ בשלט עוצר ומפעיל.", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    val last = remember { TvMusic.last(ctx) }
                    when {
                        now != null -> TvRow(onClick = { TvMusic.stop() }, Modifier.focusRequester(first)) {
                            Text("⏹", fontSize = 26.sp)
                            Column(Modifier.weight(1f)) {
                                Text("מתנגן: ${now!!.name}", fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(status.ifBlank { "לחיצה עוצרת" }, fontSize = 14.sp)
                            }
                        }
                        last != null -> TvRow(onClick = { TvMusic.play(ctx, last) }, Modifier.focusRequester(first)) {
                            Text("▶", fontSize = 26.sp)
                            Text("להמשיך: ${last.name}", fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        else -> TvRow(onClick = { list.firstOrNull()?.let { TvMusic.play(ctx, it) } }, Modifier.focusRequester(first)) {
                            Text("▶", fontSize = 26.sp)
                            Text("לנגן את התחנה הפופולרית", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (favs.isNotEmpty()) {
                    item { Text("⭐ המועדפים", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                    items(favs, key = { "f" + it.url }) { s -> StationRow(s, now, true, { TvMusic.play(ctx, s) }) { favs = TvMusic.toggleFavorite(ctx, s) } }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true, label = { Text("חיפוש תחנה (למשל jazz, kids, גלגלצ)") },
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = { searched = query }) { Text("חיפוש") }
                        if (searched.isNotEmpty()) TextButton(onClick = { query = ""; searched = "" }) { Text("ישראל") }
                    }
                }
                item {
                    Text(
                        if (searched.isEmpty()) "📻 התחנות הפופולריות בישראל" else "📻 תוצאות עבור \"$searched\"",
                        fontSize = 18.sp, fontWeight = FontWeight.Bold
                    )
                }
                when {
                    loading -> item { Text("טוען תחנות…") }
                    list.isEmpty() -> item { Text("לא נמצאו תחנות. בדקו את החיבור לאינטרנט או נסו מילה אחרת.") }
                    else -> items(list, key = { "s" + it.url }) { s ->
                        StationRow(s, now, favs.any { it.url == s.url }, { TvMusic.play(ctx, s) }) { favs = TvMusic.toggleFavorite(ctx, s) }
                    }
                }
                if (apps.isNotEmpty()) {
                    item {
                        Text("אפליקציות מוזיקה בטלוויזיה", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                        Text("נפתחות במקום הלוח. כדי לחזור ללוח לוחצים על 'חזרה' בשלט.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(apps, key = { "a" + it.first }) { (name, intent) ->
                        TvRow(onClick = { TvMusic.stop(); ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                            Text("↗", fontSize = 22.sp)
                            Text(name, fontSize = 20.sp)
                        }
                    }
                }
                item { TextButton(onClick = onDismiss) { Text("סגירה") } }
            }
        }
    }
}

@Composable
private fun StationRow(s: Station, now: Station?, fav: Boolean, onPlay: () -> Unit, onFav: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TvRow(onClick = onPlay, Modifier.weight(1f)) {
            Text(if (now?.url == s.url) "🔊" else "▶", fontSize = 20.sp)
            Column(Modifier.weight(1f)) {
                Text(s.name, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (s.tags.isNotBlank()) Text(s.tags.split(',').take(3).joinToString(" · "), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        TvRow(onClick = onFav, Modifier.width(72.dp)) { Text(if (fav) "⭐" else "☆", fontSize = 22.sp) }
    }
}
