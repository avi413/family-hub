package il.family.hub

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import il.family.hub.data.AppDb
import il.family.hub.sched.buildDay
import il.family.hub.sched.deg
import il.family.hub.sched.departures
import il.family.hub.sched.hm
import il.family.hub.sched.tips
import il.family.hub.sched.wxIcon
import java.time.LocalDate
import java.time.LocalTime

private val HBg = Color(0xFF10151D)
private val HInk = ColorProvider(Color(0xFFF1F3F6))
private val HInk2 = ColorProvider(Color(0xFFAEB7C4))
private val HWarn = ColorProvider(Color(0xFFF2C46D))

/** One line under the clock: [warn] lines come first and are drawn in amber. */
private data class HLine(val text: String, val warn: Boolean = false)
private data class HData(val temp: String, val icon: String, val range: String, val place: String, val lines: List<HLine>)

/**
 * A home-screen widget that replaces the phone's clock and weather widgets: time, date, weather, and under them what
 * the family needs to know (rides with no driver, tasks, the morning summary, a new app version, the next plans).
 */
class HomeWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(
        setOf(DpSize(250.dp, 110.dp), DpSize(250.dp, 200.dp), DpSize(320.dp, 300.dp))
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val db = AppDb.get(context)
        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything().map { it.name to it.role }
        val acts = db.activities().everything()
        val sess = db.sessions().everything()
        Places.load(context)
        val board = buildDay(today, acts, sess, members, Places.book.value.school)
        val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)
        WeatherRepo.load(context)
        val w = WeatherRepo.wx.value
        val wd = w?.dayOf(today)

        val lines = mutableListOf<HLine>()
        val open = board.rides.count { it.driver.isBlank() && it.time >= nowMin }
        if (open > 0) lines += HLine("⚠ $open הסעות בלי נהג", true)
        val latest = prefs.getInt("latest_build", 0)
        if (latest > Updater.current) lines += HLine("🎁 יש גרסה חדשה של האפליקציה", true)
        val tasks = try { org.json.JSONArray(prefs.getString("open_tasks", "[]")).length() } catch (_: Exception) { 0 }
        if (tasks > 0) lines += HLine("📌 $tasks משימות פתוחות")
        val tip = w?.let { tips(board, it, nowMin) }?.firstOrNull { it.key !in WeatherRepo.hidden.value }
        if (tip != null) lines += HLine("${tip.icon} ${tip.text}")
        if (prefs.getLong("brief_text_day", -1) == today) prefs.getString("brief_text", "")?.takeIf { it.isNotBlank() }?.let { lines += HLine(it) }
        for (r in departures(board).filter { it.doneAt > nowMin }.take(3)) lines += HLine("${hm(r.time)} ${r.who}: ${r.what}")
        if (lines.isEmpty()) lines += HLine("הכול מסודר")

        val data = HData(
            temp = w?.let { deg(it.nowTemp) }.orEmpty(), icon = w?.let { wxIcon(it.nowCode) }.orEmpty(),
            range = wd?.let { "${deg(it.min)} / ${deg(it.max)}" }.orEmpty(), place = w?.place.orEmpty(), lines = lines
        )
        provideContent { HomeContent(data) }
    }
}

@Composable
private fun HomeContent(d: HData) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val fit = maxOf(1, ((size.height.value - 100f) / 22f).toInt())
    Column(
        GlanceModifier.fillMaxSize().background(HBg).cornerRadius(24.dp).padding(horizontal = 14.dp, vertical = 10.dp)
            .clickable(actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", 0)))
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AndroidRemoteViews(RemoteViews(ctx.packageName, R.layout.widget_clock))
            Spacer(GlanceModifier.defaultWeight())
            if (d.temp.isNotBlank()) Column(horizontalAlignment = Alignment.End) {
                Text(d.icon + " " + d.temp, style = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, color = HInk))
                if (d.range.isNotBlank()) Text(d.range, style = TextStyle(fontSize = 13.sp, color = HInk2))
                if (d.place.isNotBlank()) Text(d.place, maxLines = 1, style = TextStyle(fontSize = 12.sp, color = HInk2))
            }
        }
        Spacer(GlanceModifier.height(6.dp))
        for (l in d.lines.take(fit)) {
            Text(
                l.text, maxLines = 2,
                style = TextStyle(fontSize = 13.sp, color = if (l.warn) HWarn else HInk, fontWeight = if (l.warn) FontWeight.Bold else FontWeight.Normal),
                modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)
            )
        }
        if (d.lines.size > fit) Text("+${d.lines.size - fit} עוד", style = TextStyle(fontSize = 12.sp, color = HInk2))
        Spacer(GlanceModifier.defaultWeight())
        if (d.temp.isNotBlank()) Text(WeatherRepo.CREDIT, style = TextStyle(fontSize = 9.sp, color = HInk2))
    }
}

class HomeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HomeWidget()
}
