package il.family.hub

import android.content.Context
import android.content.Intent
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
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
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
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.buildDay
import il.family.hub.sched.departures
import il.family.hub.sched.deg
import il.family.hub.sched.hm
import il.family.hub.sched.tips
import il.family.hub.sched.wxDayLine
import il.family.hub.sched.wxIcon
import il.family.hub.sched.weekdayOf
import java.time.LocalDate
import java.time.LocalTime

/** Updates every home-screen widget of the app. */
suspend fun updateWidgets(ctx: Context) {
    try { FamilyWidget().updateAll(ctx) } catch (_: Exception) { }
    try { BoardWidget().updateAll(ctx) } catch (_: Exception) { }
    try { HomeWidget().updateAll(ctx) } catch (_: Exception) { }
}

private data class BLine(val time: String, val who: String, val color: Color, val what: String, val ride: String, val warn: Boolean)
private data class BData(val title: String, val sub: String, val lines: List<BLine>, val footer: String, val warnFooter: Boolean, val tip: String = "")

private val BBg = Color(0xFF10151D)
private val BInk = ColorProvider(Color(0xFFF1F3F6))
private val BInk2 = ColorProvider(Color(0xFFAEB7C4))
private val BWarn = ColorProvider(Color(0xFFF2C46D))

/** A second home-screen widget: the family's day as one list in time order ("לוח המראות"). */
class BoardWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(
        setOf(DpSize(180.dp, 110.dp), DpSize(250.dp, 200.dp), DpSize(250.dp, 320.dp), DpSize(320.dp, 440.dp))
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetText.update(context)
        val db = AppDb.get(context)
        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything().map { it.name to it.role }
        val acts = db.activities().everything()
        val sess = db.sessions().everything()
        Places.load(context)
        val ways = Places.book.value.school
        val board = buildDay(today, acts, sess, members, ways)
        var rows = departures(board).filter { it.doneAt > nowMin }
        var day = today
        var people = board.people
        var shownBoard = board
        // Nothing more today: show tomorrow.
        if (rows.isEmpty()) {
            val t = buildDay(today + 1, acts, sess, members, ways)
            rows = departures(t)
            day = today + 1
            people = t.people
            shownBoard = t
        }
        WeatherRepo.load(context)
        val w = WeatherRepo.wx.value
        val tip = w?.let { tips(shownBoard, it, if (day == today) nowMin else -1) }?.firstOrNull { it.key !in WeatherRepo.hidden.value }
        val wxNow = w?.let { if (day == today) " · ${wxIcon(it.nowCode)} ${deg(it.nowTemp)}" else wxDayLine(it, day)?.let { l -> " · $l" } }.orEmpty()
        val colorOf = people.withIndex().associate { (i, p) -> p to Tv.people[i % Tv.people.size] }
        val lines = rows.map { BLine(hm(it.time), it.who, colorOf[it.who] ?: Color(0xFFAEB7C4), it.what, it.ride, it.warn) }
        val tasks = try {
            org.json.JSONArray(context.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("open_tasks", "[]")).length()
        } catch (_: Exception) { 0 }
        val open = board.rides.count { it.driver.isBlank() && it.time >= nowMin }
        val footer = listOfNotNull(
            if (open > 0) "⚠ $open הסעות בלי נהג" else null,
            if (tasks > 0) "📌 $tasks משימות" else null
        ).joinToString(" · ").ifBlank { "הכול מסודר" }
        val d = LocalDate.ofEpochDay(day)
        val data = BData(
            if (day == today) "היום" else "מחר",
            "יום ${DAY_NAMES[weekdayOf(day)]} ${d.dayOfMonth}/${d.monthValue}" + wxNow,
            lines, footer, open > 0, tip?.let { "${it.icon} ${it.text}" }.orEmpty()
        )
        provideContent { BoardContent(data) }
    }
}

@Composable
private fun BoardContent(d: BData) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val wide = size.width >= 240.dp
    val fit = maxOf(1, ((size.height.value - 64f - if (d.tip.isNotBlank()) 34f else 0f) / 34f).toInt())
    Column(
        GlanceModifier.fillMaxSize().background(BBg).cornerRadius(20.dp).padding(horizontal = 12.dp, vertical = 10.dp)
            .clickable(actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", 0)))
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(d.title, style = TextStyle(fontSize = wsp(16f), fontWeight = FontWeight.Bold, color = BInk))
            Spacer(GlanceModifier.width(8.dp))
            Text(d.sub, maxLines = 1, style = TextStyle(fontSize = wsp(12f), color = BInk2))
        }
        Spacer(GlanceModifier.height(6.dp))
        if (d.lines.isEmpty()) Text("אין לוז היום ומחר", style = TextStyle(fontSize = wsp(14f), color = BInk2))
        for (l in d.lines.take(fit)) {
            Row(GlanceModifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(l.time, style = TextStyle(fontSize = wsp(14f), fontWeight = FontWeight.Bold, color = BInk), modifier = GlanceModifier.width(44.dp))
                Text(l.who, maxLines = 1, style = TextStyle(fontSize = wsp(13f), fontWeight = FontWeight.Bold, color = ColorProvider(l.color)), modifier = GlanceModifier.width(if (wide) 58.dp else 50.dp))
                Column(GlanceModifier.defaultWeight()) {
                    Text(l.what, maxLines = 1, style = TextStyle(fontSize = wsp(13f), color = BInk))
                    if (wide && l.ride.isNotBlank()) Text(
                        (if (l.warn) "⚠ " else "") + l.ride, maxLines = 1,
                        style = TextStyle(fontSize = wsp(11f), color = if (l.warn) BWarn else BInk2, fontWeight = if (l.warn) FontWeight.Bold else FontWeight.Normal)
                    )
                }
            }
        }
        if (d.lines.size > fit) Text("+${d.lines.size - fit} עוד", style = TextStyle(fontSize = wsp(12f), color = BInk2))
        Spacer(GlanceModifier.defaultWeight())
        if (d.tip.isNotBlank()) Text(d.tip, maxLines = 2, style = TextStyle(fontSize = wsp(12f), color = BInk))
        Text(d.footer, maxLines = 1, style = TextStyle(fontSize = wsp(12f), color = if (d.warnFooter) BWarn else BInk2))
    }
}

class BoardWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BoardWidget()
}
