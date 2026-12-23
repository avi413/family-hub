package il.family.hub

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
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
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.buildDay
import il.family.hub.sched.weekdayOf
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
private val HDark = ColorProvider(Color(0xFF1B1B1B))
private val HAmber = Color(0xFFFFC83D)
private val HSky = Color(0xFF7CCBFF)
private val HCard = Color(0xFF1E2735)
private val HButton = Color(0xFF3A4A63)

/**
 * Widget text grows with the phone's font size only a little (owner, Dec 2026: on phones with large text the clock
 * broke into two lines and rows were cut). A widget has a fixed size, so large system text cannot fit in it anyway.
 */
object WidgetText {
    @Volatile var k = 1f
    fun update(ctx: Context) {
        val fs = ctx.resources.configuration.fontScale.takeIf { it > 0f } ?: 1f
        k = minOf(fs, 1.1f) / fs
    }
}

fun wsp(v: Float): androidx.compose.ui.unit.TextUnit = (v * WidgetText.k).sp

/** A row under the clock: a colored pill for the next plans, an amber one for something that needs attention. */
private data class HLine(val text: String, val warn: Boolean = false, val time: String = "", val who: String = "", val color: Color = HCard, val task: String = "")
/** A counter under the clock (open tasks, parcels to collect, vouchers about to expire); a tap opens its tab. */
private data class HChip(val text: String, val tab: Int, val warn: Boolean = false)
private data class HData(
    val date: String, val temp: String, val icon: String, val range: String, val place: String,
    val chips: List<HChip>, val lines: List<HLine>, val note: String
)

/**
 * A home-screen widget that replaces the phone's clock and weather widgets: time, date, weather, and under them what
 * the family needs to know (rides with no driver, tasks, the morning summary, a new app version, the next plans).
 */
class HomeWidget : GlanceAppWidget() {
    // The real size, so as many plans fit as the space allows (fixed sizes left a tall widget half empty).
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetText.update(context)
        val db = AppDb.get(context)
        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything().map { it.name to it.role }
        val acts = db.activities().everything()
        val sess = db.sessions().everything()
        Places.load(context)
        FamilyConfig.load(context)
        val board = buildDay(today, acts, sess, members, Places.book.value.school)
        val prefs = context.getSharedPreferences("hub", Context.MODE_PRIVATE)
        WeatherRepo.load(context)
        val w = WeatherRepo.wx.value
        val wd = w?.dayOf(today)

        val lines = mutableListOf<HLine>()
        val open = board.rides.count { it.driver.isBlank() && it.time >= nowMin }
        if (open > 0) lines += HLine("⚠ $open הסעות בלי נהג", true)
        if (prefs.getInt("latest_build", 0) > Updater.current) lines += HLine("🎁 יש גרסה חדשה של האפליקציה", true)
        // Counters that are always visible, so a long list of plans never hides them.
        val now = System.currentTimeMillis()
        val day = 24 * 3_600_000L
        val me = Alerts.me(context)?.name.orEmpty()
        val tasks = try {
            val arr = org.json.JSONArray(prefs.getString("open_tasks", "[]"))
            (0 until arr.length()).map { arr.getJSONObject(it) }
        } catch (_: Exception) { emptyList() }
        val mine = if (me.isBlank()) 0 else tasks.count { t -> t.optString("owner").split(',').any { it.trim() == me } }
        val money = !Access.secure(context) || Role.of(prefs.getString("role", null)).canSeeMoney()
        val parcels = if (money) db.deliveries().waiting() else emptyList()
        val parcelsSoon = parcels.count { it.deadline != null && it.deadline - now < 2 * day }
        val vouchers = if (money) Sync.visibleCoupons(context, db.coupons().active()).filter { it.expiry == null || it.expiry > now } else emptyList()
        val expiring = vouchers.count { it.expiry != null && it.expiry - now < 7 * day }
        // Always shown, also at zero, so "nothing waiting" is clear and not mistaken for something missing.
        val chips = buildList {
            add(HChip(if (tasks.isEmpty()) "📌 אין משימות" else "📌 ${tasks.size} משימות" + if (mine > 0) " · $mine שלי" else "", 12, mine > 0))
            if (money && FamilyConfig.shows(Feature.DELIVERIES))
                add(HChip(if (parcels.isEmpty()) "📦 אין חבילות" else "📦 ${parcels.size} לאיסוף", 4, parcelsSoon > 0))
            if (money && FamilyConfig.shows(Feature.VOUCHERS))
                add(HChip(if (expiring > 0) "🎟 $expiring פג השבוע" else "🎟 ${vouchers.size} שוברים", 3, expiring > 0))
        }
        val birthdays = db.birthdays().everything().filter { il.family.hub.sched.nextBirthday(it.month, it.day, today) == today }
        if (parcelsSoon > 0 && FamilyConfig.shows(Feature.DELIVERIES)) lines += HLine("📦 $parcelsSoon חבילות לאיסוף עד מחר", true)
        birthdays.forEach { lines += HLine("🎂 יום הולדת ל${it.name}", color = HAmber) }
        val colorOf = board.people.withIndex().associate { (i, p) -> p to Tv.people[i % Tv.people.size] }
        for (r in departures(board).filter { it.doneAt > nowMin }.take(12)) {
            // Something already going on shows until when, not a start time that has passed.
            val going = !r.pickup && r.time <= nowMin
            lines += HLine(
                if (going) "${r.what} · עד ${hm(r.end)}" else r.what,
                time = if (going) "עכשיו" else hm(r.time), who = r.who, color = colorOf[r.who] ?: HSky
            )
        }
        // My tasks (and ones anyone can take), with the time they are due: they are things to do, not just a number.
        val myTasks = tasks.filter { t -> me.isNotBlank() && t.optString("owner").split(',').any { it.trim() == me } } + tasks.filter { it.optBoolean("open") }
        for (t in myTasks.distinctBy { it.optString("text") }.take(3)) {
            val due = t.optLong("due").takeIf { it > 0 }?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(it)) }.orEmpty()
            lines += HLine((if (t.optBoolean("open")) "✋ " else "📌 ") + t.optString("text") + if (due.isNotBlank()) " · עד $due" else "", task = t.optString("id"))
        }
        val myChores = if (me.isBlank()) emptyList() else il.family.hub.sched.choreOccurrences(db.chores().everything(), db.choreItems().everything(), today, today)
            .filter { !it.done && it.assignee.trim() == me }
        for (c in myChores.take(2)) lines += HLine("🧹 " + c.chore.name + " · " + hm(c.chore.timeMin))
        val tip = w?.let { tips(board, it, nowMin) }?.firstOrNull { it.key !in WeatherRepo.hidden.value }
        val brief = if (prefs.getLong("brief_text_day", -1) == today) prefs.getString("brief_text", "").orEmpty() else ""
        val note = brief.ifBlank { tip?.let { "${it.icon} ${it.text}" }.orEmpty() }
        if (lines.isEmpty()) lines += HLine("הכול מסודר ✓")

        val d = LocalDate.now()
        val data = HData(
            date = "יום ${DAY_NAMES[weekdayOf(today)]}, ${d.dayOfMonth} ב" + java.time.format.TextStyle.FULL.let { d.month.getDisplayName(it, java.util.Locale("he")) },
            temp = w?.let { deg(it.nowTemp) }.orEmpty(), icon = w?.let { wxIcon(it.nowCode) }.orEmpty(),
            range = wd?.let { "${deg(it.min)} / ${deg(it.max)}" }.orEmpty(), place = w?.place.orEmpty(), chips = chips, lines = lines, note = note
        )
        provideContent { HomeContent(data) }
    }
}

@Composable
private fun HomeContent(d: HData) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val noteRoom = if (d.note.isNotBlank() && size.height >= 200.dp) 1 else 0
    val chipRoom = if (d.chips.isNotEmpty()) 36f else 0f
    val fit = maxOf(1, ((size.height.value - 150f - chipRoom - noteRoom * 56f) / 34f).toInt())
    Column(
        GlanceModifier.fillMaxSize().background(HBg).cornerRadius(28.dp).padding(10.dp)
            .clickable(actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", 0)))
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Amber card: the time and the date.
            Column(
                GlanceModifier.defaultWeight().background(HAmber).cornerRadius(22.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AndroidRemoteViews(RemoteViews(ctx.packageName, R.layout.widget_clock), GlanceModifier.fillMaxWidth().height(52.dp))
                Text(d.date, maxLines = 1, style = TextStyle(fontSize = wsp(13f), fontWeight = FontWeight.Medium, color = HDark))
            }
            Spacer(GlanceModifier.width(8.dp))
            // Sky card: the weather.
            Column(
                GlanceModifier.defaultWeight().background(HSky).cornerRadius(22.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (d.temp.isNotBlank()) {
                    Text(d.icon + " " + d.temp, style = TextStyle(fontSize = wsp(30f), fontWeight = FontWeight.Bold, color = HDark))
                    Text(listOf(d.range, d.place).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 1, style = TextStyle(fontSize = wsp(12f), color = HDark))
                } else Text("אין מזג אוויר", style = TextStyle(fontSize = wsp(14f), color = HDark))
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        if (d.chips.isNotEmpty()) {
            Row(GlanceModifier.fillMaxWidth()) {
                d.chips.forEachIndexed { i, c ->
                    if (i > 0) Spacer(GlanceModifier.width(4.dp))
                    // Looks like a button (lighter than the background, with an arrow), since a tap opens its tab.
                    Row(
                        GlanceModifier.defaultWeight().height(30.dp).background(if (c.warn) Color(0xFFFFB74D) else HButton)
                            .cornerRadius(15.dp).padding(horizontal = 8.dp)
                            .clickable(actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", c.tab))),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            c.text, maxLines = 1, modifier = GlanceModifier.defaultWeight(),
                            style = TextStyle(fontSize = wsp(12f), fontWeight = FontWeight.Bold, color = if (c.warn) HDark else HInk)
                        )
                        Text("‹", style = TextStyle(fontSize = wsp(16f), fontWeight = FontWeight.Bold, color = if (c.warn) HDark else HInk))
                    }
                }
            }
            Spacer(GlanceModifier.height(6.dp))
        }
        for (l in d.lines.take(fit)) {
            val bg = if (l.warn) Color(0xFFFFB74D) else l.color
            Row(
                GlanceModifier.fillMaxWidth().height(30.dp).background(bg).cornerRadius(15.dp).padding(horizontal = 12.dp)
                    // A task opens itself, with its details and buttons.
                    .let { m -> if (l.task.isBlank()) m else m.clickable(actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", 12).putExtra("task", l.task))) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (l.time.isNotBlank()) {
                    Text(l.time, style = TextStyle(fontSize = wsp(14f), fontWeight = FontWeight.Bold, color = HDark), modifier = GlanceModifier.width(46.dp))
                    Text(l.who, maxLines = 1, style = TextStyle(fontSize = wsp(13f), fontWeight = FontWeight.Bold, color = HDark), modifier = GlanceModifier.width(54.dp))
                    Text(l.text, maxLines = 1, style = TextStyle(fontSize = wsp(13f), color = HDark), modifier = GlanceModifier.defaultWeight())
                } else {
                    Text(l.text, maxLines = 1, style = TextStyle(fontSize = wsp(13f), fontWeight = FontWeight.Bold, color = if (l.warn || l.color != HCard) HDark else HInk), modifier = GlanceModifier.defaultWeight())
                }
            }
            Spacer(GlanceModifier.height(4.dp))
        }
        if (d.lines.size > fit) Text("+${d.lines.size - fit} עוד", style = TextStyle(fontSize = wsp(12f), color = HInk2))
        Spacer(GlanceModifier.defaultWeight())
        if (noteRoom > 0) Text(d.note, maxLines = 3, style = TextStyle(fontSize = wsp(12f), color = HInk), modifier = GlanceModifier.fillMaxWidth().background(HCard).cornerRadius(16.dp).padding(10.dp))
        if (d.temp.isNotBlank()) Text(WeatherRepo.CREDIT, style = TextStyle(fontSize = wsp(9f), color = HInk2), modifier = GlanceModifier.padding(top = 3.dp))
    }
}

class HomeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HomeWidget()
}
