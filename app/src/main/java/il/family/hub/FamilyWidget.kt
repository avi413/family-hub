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
import androidx.glance.color.ColorProvider as DayNight
import androidx.glance.layout.Box
import androidx.glance.layout.size
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.buildDay
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.statusText
import il.family.hub.sched.nowAndNext
import il.family.hub.sched.weekdayOf
import il.family.hub.sched.DAY_NAMES
import java.time.LocalDate
import java.time.LocalTime

private val Bg = DayNight(day = Color(0xFFFFF8F1), night = Color(0xFF1F1A17))
private val CardC = DayNight(day = Color(0xFFFFFFFF), night = Color(0xFF2C2622))
private val Ink = DayNight(day = Color(0xFF2B2118), night = Color(0xFFF5EDE4))
private val Muted = DayNight(day = Color(0xFF7A6A5B), night = Color(0xFFB8A898))
private val OpenBg = DayNight(day = Color(0xFFFFE7B8), night = Color(0xFF4A3A10))
private val OpenFg = DayNight(day = Color(0xFF7A4A00), night = Color(0xFFFFD98A))
private val DrvBg = DayNight(day = Color(0xFFD3F3EF), night = Color(0xFF0E3B38))
private val DrvFg = DayNight(day = Color(0xFF053F3C), night = Color(0xFF9FE8E0))
private val Coral = ColorProvider(Color(0xFFF25C3B))
private val White = ColorProvider(Color.White)

private data class WPerson(val name: String, val status: String, val color: Color, val busy: Boolean)
private data class WRide(val time: String, val text: String, val driver: String, val open: Boolean)
private data class WTask(val text: String, val who: String, val open: Boolean, val due: String)

/** What the widget shows, prepared once per update. */
private data class WidgetData(
    val date: String,
    val time: String,
    val people: List<WPerson>,
    val rides: List<WRide>,
    val openRides: Int,
    val extras: List<String>,
    val waiting: Int,
    val coupons: Int,
    val chores: Int,
    val tasks: List<WTask> = emptyList()
)

class FamilyWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(
        setOf(DpSize(150.dp, 100.dp), DpSize(250.dp, 110.dp), DpSize(250.dp, 200.dp), DpSize(250.dp, 300.dp), DpSize(320.dp, 420.dp))
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val db = AppDb.get(context)
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything()
        Places.load(context)
        val board = buildDay(today, db.activities().everything(), db.sessions().everything(), members.map { it.name to it.role }, Places.book.value.school)
        val people = board.people.map { p ->
            val slots = board.slots[p].orEmpty()
            WPerson(p, statusText(slots, nowMin, true).first, storeColors(p).first(), nowAndNext(slots, nowMin).first != null)
        }.sortedBy { if (it.busy) 0 else 1 }
        val upcoming = board.rides.filter { it.time >= nowMin - 10 }
        val rides = upcoming.map { r ->
            WRide(
                hm(r.time), if (r.pickup) "איסוף ${r.who} מ${r.title}" else "${r.who} ל${r.title}",
                when { r.open -> "צריך נהג"; r.driver == ALONE -> "לבד"; else -> r.driver }, r.open
            )
        }
        val role = Role.of(context.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("role", null))
        val money = !Access.secure(context) || role.canSeeMoney()
        val deliveries = if (money) db.deliveries().waiting() else emptyList()
        val coupons = if (money) Sync.visibleCoupons(context, db.coupons().active()).filter { c -> c.expiry == null || c.expiry > now } else emptyList()
        val openChores = choreOccurrences(db.chores().everything(), db.choreItems().everything(), today, today).count { !it.done }
        val extras = buildList {
            db.birthdays().everything().filter { nextBirthday(it.month, it.day, today) == today }.forEach { add("🎂 יום הולדת ל${it.name}") }
            board.clashes.forEach { add("⚠ $it") }
            coupons.filter { it.expiry != null && it.expiry - now < 7 * DAY_MS }.take(2).forEach { c -> add("🎟 ${c.store} פג ב-${fmtDate(c.expiry!!)}") }
        }
        val tasks = try {
            val arr = org.json.JSONArray(context.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("open_tasks", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val due = o.optLong("due", 0L)
                WTask(
                    o.optString("text"), o.optString("owner"), o.optBoolean("open"),
                    if (due > 0) "עד " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(due)) else ""
                )
            }
        } catch (_: Exception) { emptyList() }
        val d = LocalDate.now()
        val data = WidgetData(
            "יום ${DAY_NAMES[weekdayOf(today)]} ${d.dayOfMonth}/${d.monthValue}", hm(nowMin), people, rides,
            upcoming.count { it.open }, extras, deliveries.size, coupons.size, openChores, tasks
        )
        provideContent { WidgetContent(data) }
    }
}

@Composable
private fun T(text: String, color: ColorProvider = Ink, size: Int = 12, bold: Boolean = false, lines: Int = 1, modifier: GlanceModifier = GlanceModifier) {
    Text(
        text, modifier = modifier, maxLines = lines,
        style = TextStyle(fontSize = size.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    )
}

@Composable
private fun PillW(text: String, bg: ColorProvider, fg: ColorProvider) {
    Box(GlanceModifier.background(bg).cornerRadius(12.dp).padding(horizontal = 8.dp, vertical = 3.dp)) {
        T(text, fg, 11, bold = true)
    }
}

@Composable
private fun Dot(p: WPerson, size: Int) {
    Box(
        GlanceModifier.size(size.dp).background(ColorProvider(p.color)).cornerRadius((size / 2).dp),
        contentAlignment = Alignment.Center
    ) { T(storeInitial(p.name), White, (size / 2.3).toInt(), bold = true) }
}

@Composable
private fun Header(d: WidgetData, ctx: Context) {
    Row(
        GlanceModifier.fillMaxWidth().background(Coral).cornerRadius(16.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(GlanceModifier.defaultWeight()) {
            T("היום במשפחה", White, 15, bold = true)
            T(d.date + " · " + d.time, White, 11)
        }
        val claimable = d.tasks.count { it.open }
        if (d.openRides > 0) PillW("⚠ ${d.openRides} בלי נהג", ColorProvider(Color.White), ColorProvider(Color(0xFFB4361B)))
        else if (claimable > 0) PillW("📌 $claimable מחכות", ColorProvider(Color.White), ColorProvider(Color(0xFFB4361B)))
        else PillW("✓ הכול מסודר", ColorProvider(Color.White), ColorProvider(Color(0xFF0B7A74)))
        Spacer(GlanceModifier.width(8.dp))
        Box(
            GlanceModifier.size(28.dp).background(ColorProvider(Color(0x33FFFFFF))).cornerRadius(14.dp)
                .clickable(actionStartActivity(Intent(ctx, BoardActivity::class.java))),
            contentAlignment = Alignment.Center
        ) { T("⛶", White, 14, bold = true) }
    }
}

@Composable
private fun RideRow(r: WRide) {
    Row(
        GlanceModifier.fillMaxWidth().background(CardC).cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        T(r.time, Ink, 14, bold = true, modifier = GlanceModifier.width(48.dp))
        T(r.text, Ink, 12, modifier = GlanceModifier.defaultWeight())
        if (r.open) PillW(r.driver, OpenBg, OpenFg) else PillW(r.driver, DrvBg, DrvFg)
    }
}

@Composable
private fun TaskRow(t: WTask) {
    Row(
        GlanceModifier.fillMaxWidth().background(CardC).cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        T("📌", Ink, 13, modifier = GlanceModifier.width(24.dp))
        Column(GlanceModifier.defaultWeight()) {
            T(t.text, Ink, 12, bold = true)
            if (t.due.isNotBlank()) T(t.due, Muted, 10)
        }
        if (t.open) PillW("מי לוקח?", OpenBg, OpenFg) else PillW(t.who.ifBlank { "פתוח" }, DrvBg, DrvFg)
    }
}

@Composable
private fun Footer(d: WidgetData) {
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (d.waiting > 0) { PillW("📦 ${d.waiting}", CardC, Ink); Spacer(GlanceModifier.width(6.dp)) }
        if (d.coupons > 0) { PillW("🎟 ${d.coupons}", CardC, Ink); Spacer(GlanceModifier.width(6.dp)) }
        if (d.chores > 0) PillW("🧹 ${d.chores}", CardC, Ink)
    }
}

@Composable
private fun WidgetContent(d: WidgetData) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val open = actionStartActivity(Intent(ctx, MainActivity::class.java).putExtra("tab", 0))
    val root = GlanceModifier.fillMaxSize().background(Bg).cornerRadius(24.dp).padding(10.dp).clickable(open)

    // Small: the one thing that matters next
    if (size.width < 240.dp || size.height < 105.dp) {
        Column(root) {
            val next = d.rides.firstOrNull()
            if (next != null) {
                T(if (next.open) "⚠ הסעה בלי נהג" else "🚗 הבא בתור", if (next.open) OpenFg else Muted, 11, bold = true)
                T(next.time, Ink, 26, bold = true)
                T(next.text, Ink, 12, lines = 2)
                Spacer(GlanceModifier.height(4.dp))
                if (next.open) PillW(next.driver, OpenBg, OpenFg) else PillW(next.driver, DrvBg, DrvFg)
            } else if (d.tasks.isNotEmpty()) {
                val t = d.tasks.first()
                T(if (t.open) "📌 מי לוקח?" else "📌 משימה", if (t.open) OpenFg else Muted, 11, bold = true)
                T(t.text, Ink, 16, bold = true, lines = 2)
                T(listOf(t.who.takeIf { !t.open }, t.due).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "), Muted, 12)
            } else {
                T(d.date, Muted, 11)
                T("🎉 אין הסעות", Ink, 16, bold = true)
                d.people.firstOrNull { it.busy }?.let { T("${it.name}: ${it.status}", Muted, 12, lines = 2) }
            }
        }
        return
    }

    Column(root) {
        Header(d, ctx)
        Spacer(GlanceModifier.height(8.dp))
        if (d.people.isEmpty()) {
            T("עוד אין לוז. פותחים את האפליקציה ומוסיפים בני משפחה וחוגים.", Muted, 12, lines = 2)
            return@Column
        }
        if (size.height < 190.dp) {
            // Medium-short: people as chips, plus the next ride
            Row(GlanceModifier.fillMaxWidth()) {
                d.people.take(4).forEach { p ->
                    Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Dot(p, 26)
                        T(p.name, Ink, 11, bold = true)
                        T(p.status, if (p.busy) Ink else Muted, 10)
                    }
                }
            }
            return@Column
        }
        if (size.height < 290.dp) {
            Row(GlanceModifier.fillMaxWidth()) {
                d.people.take(4).forEach { p ->
                    Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Dot(p, 28)
                        T(p.name, Ink, 11, bold = true)
                        T(p.status, if (p.busy) Ink else Muted, 10)
                    }
                }
            }
            Spacer(GlanceModifier.height(8.dp))
            if (d.rides.isEmpty() && d.tasks.isEmpty()) T("🎉 אין עוד הסעות היום", Muted, 12)
            d.rides.take(if (d.tasks.isEmpty()) 2 else 1).forEach { RideRow(it); Spacer(GlanceModifier.height(4.dp)) }
            d.tasks.take(if (d.rides.isEmpty()) 2 else 1).forEach { TaskRow(it); Spacer(GlanceModifier.height(4.dp)) }
            return@Column
        }
        // Large: people list, rides, and what else is going on
        Column(GlanceModifier.fillMaxWidth().background(CardC).cornerRadius(14.dp).padding(8.dp)) {
            d.people.take(if (size.height > 400.dp) 7 else 5).forEach { p ->
                Row(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(p, 22)
                    Spacer(GlanceModifier.width(8.dp))
                    T(p.name, Ink, 13, bold = true, modifier = GlanceModifier.width(64.dp))
                    T(p.status, if (p.busy) Ink else Muted, 12, modifier = GlanceModifier.defaultWeight())
                }
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        if (d.rides.isEmpty() && d.tasks.isEmpty()) T("🎉 אין עוד הסעות היום", Muted, 12)
        d.rides.take(if (size.height > 400.dp) 3 else 2).forEach { RideRow(it); Spacer(GlanceModifier.height(4.dp)) }
        d.tasks.take(if (size.height > 400.dp) 3 else 2).forEach { TaskRow(it); Spacer(GlanceModifier.height(4.dp)) }
        d.extras.take(2).forEach { T(it, Muted, 11) }
        Spacer(GlanceModifier.defaultWeight())
        Footer(d)
    }
}

class FamilyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FamilyWidget()
}
