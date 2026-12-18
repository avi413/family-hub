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
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.buildDay
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.statusText
import java.time.LocalDate
import java.time.LocalTime

private val Cream = Color(0xFFFFF8F1)
private val Ink = Color(0xFF2B2118)
private val Muted = Color(0xFF7A6A5B)
private val Warn = Color(0xFFB54708)
private val Accent = Color(0xFF0B7A74)

/** What the widget shows, prepared once per update. */
private data class WidgetData(
    val time: String,
    val people: List<Pair<String, String>>,
    val rides: List<Pair<String, Boolean>>,
    val openRides: Int,
    val extras: List<String>,
    val waiting: Int,
    val coupons: Int
)

class FamilyWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(
        setOf(DpSize(180.dp, 100.dp), DpSize(250.dp, 170.dp), DpSize(250.dp, 280.dp), DpSize(350.dp, 380.dp))
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val db = AppDb.get(context)
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything()
        val board = buildDay(today, db.activities().everything(), db.sessions().everything(), members.map { it.name to it.role })
        val people = board.people.map { p -> p to statusText(board.slots[p].orEmpty(), nowMin, true).first }
        val upcoming = board.rides.filter { it.time >= nowMin - 10 }
        val rides = upcoming.map { r ->
            val driver = when {
                r.open -> "⚠ לא נקבע"
                r.driver == ALONE -> "לבד"
                else -> r.driver
            }
            "${hm(r.time)} ${if (r.pickup) "איסוף" else "הבאה"} ${r.who} · ${r.title} · $driver" to r.open
        }
        val role = Role.of(context.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("role", null))
        val money = !Access.secure(context) || role.canSeeMoney()
        val deliveries = if (money) db.deliveries().waiting() else emptyList()
        val coupons = if (money) db.coupons().active().filter { c -> c.expiry == null || c.expiry > now } else emptyList()
        val openChores = choreOccurrences(db.chores().everything(), db.choreItems().everything(), today, today).count { !it.done }
        val extras = buildList {
            db.birthdays().everything().filter { nextBirthday(it.month, it.day, today) == today }.forEach { add("🎂 יום הולדת ל${it.name}") }
            board.clashes.forEach { add("⚠ $it") }
            if (openChores > 0) add("🧹 $openChores מטלות פתוחות")
            deliveries.take(2).forEach { d -> add("📦 ${d.carrier}" + (d.pickupPoint?.let { " · $it" } ?: "")) }
            coupons.filter { it.expiry != null && it.expiry - now < 7 * DAY_MS }.take(2).forEach { c -> add("🎟 ${c.store} פג ב-${fmtDate(c.expiry!!)}") }
        }
        val data = WidgetData(hm(nowMin), people, rides, upcoming.count { it.open }, extras, deliveries.size, coupons.size)
        provideContent { WidgetContent(data) }
    }
}

@Composable
private fun Line(text: String, color: Color = Muted, bold: Boolean = false, size: Int = 12) {
    Text(
        text, maxLines = 1,
        style = TextStyle(fontSize = size.sp, color = ColorProvider(color), fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    )
}

@Composable
private fun WidgetContent(d: WidgetData) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val big = size.height >= 270.dp
    val medium = size.height >= 160.dp
    Column(
        modifier = GlanceModifier.fillMaxSize().background(ColorProvider(Cream)).cornerRadius(24.dp).padding(12.dp)
            .clickable(actionStartActivity(Intent(ctx, MainActivity::class.java)))
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("היום במשפחה", style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = ColorProvider(Ink)))
            Spacer(GlanceModifier.defaultWeight())
            if (d.openRides > 0) Line("⚠ ${d.openRides} בלי נהג", Warn, bold = true)
            else Line("עודכן ${d.time}")
            Spacer(GlanceModifier.width(8.dp))
            Text(
                "⛶", modifier = GlanceModifier.clickable(actionStartActivity(Intent(ctx, BoardActivity::class.java))),
                style = TextStyle(fontSize = 16.sp, color = ColorProvider(Accent))
            )
        }
        Spacer(GlanceModifier.height(6.dp))
        if (d.people.isEmpty() && d.rides.isEmpty()) {
            Line("עוד אין לוז. פותחים את האפליקציה ומוסיפים בני משפחה וחוגים.")
        }
        // Who is where
        val peopleShown = if (big) d.people.take(7) else if (medium) d.people.take(4) else d.people.take(2)
        peopleShown.forEach { (p, s) -> Line("$p · $s", Ink) }
        // Rides
        if (d.rides.isNotEmpty() && medium) {
            Spacer(GlanceModifier.height(6.dp))
            Line("🚗 הסעות", Ink, bold = true)
            d.rides.take(if (big) 5 else 2).forEach { (t, open) -> Line(t, if (open) Warn else Muted, bold = open) }
        } else if (d.rides.isNotEmpty()) {
            d.rides.firstOrNull()?.let { (t, open) -> Line("🚗 $t", if (open) Warn else Muted) }
        }
        if (big && d.extras.isNotEmpty()) {
            Spacer(GlanceModifier.height(6.dp))
            d.extras.take(4).forEach { Line(it) }
        }
        if (medium && (d.waiting > 0 || d.coupons > 0)) {
            Spacer(GlanceModifier.defaultWeight())
            Line("📦 ${d.waiting} מחכים לאיסוף · 🎟 ${d.coupons} שוברים פעילים", Accent)
        }
    }
}

class FamilyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FamilyWidget()
}
