package il.family.hub

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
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
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.hm
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.needsPickup
import il.family.hub.sched.occurrences
import java.time.LocalDate
import java.time.LocalTime

private val Cream = Color(0xFFFFF8F1)
private val Ink = Color(0xFF2B2118)
private val Muted = Color(0xFF7A6A5B)

class FamilyWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val db = AppDb.get(context)
        val now = System.currentTimeMillis()
        val deliveries = db.deliveries().waiting()
        val coupons = db.coupons().active()
            .filter { c -> c.expiry == null || c.expiry > now }
            .sortedBy { c -> c.expiry ?: Long.MAX_VALUE }
        val balance = coupons.sumOf { it.remaining ?: 0.0 }

        val today = LocalDate.now().toEpochDay()
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val todays = occurrences(db.activities().everything(), db.sessions().everything(), today, today)
            .filter { !it.cancelled && it.endMin >= nowMin }

        val openChores = choreOccurrences(db.chores().everything(), db.choreItems().everything(), today, today).count { !it.done }
        val birthdaysToday = db.birthdays().everything().filter { nextBirthday(it.month, it.day, today) == today }

        val lines = buildList {
            birthdaysToday.forEach { add("🎂 יום הולדת ל${it.name}") }
            todays.take(3).forEach { o ->
                add("📅 ${hm(o.startMin)} ${o.activity.name} · ${o.activity.who}" + if (o.needsPickup()) " ⚠" else "")
            }
            if (openChores > 0) add("🧹 $openChores מטלות להיום")
            deliveries.take(if (todays.isEmpty()) 2 else 1).forEach { d ->
                add("📦 ${d.carrier}" + (d.pickupPoint?.let { " · $it" } ?: ""))
            }
            coupons.take(if (todays.isEmpty()) 2 else 1).forEach { c ->
                add("🎟 ${c.store}" + (c.remaining?.let { " · ${fmtMoney(it)}" } ?: "") + (c.expiry?.let { " · עד ${fmtDate(it)}" } ?: ""))
            }
        }
        provideContent { WidgetContent(deliveries.size, coupons.size, fmtMoney(balance), lines.take(6)) }
    }
}

@Composable
private fun StatBox(value: String, label: String, bg: Color, fg: Color, modifier: GlanceModifier) {
    Column(modifier.background(ColorProvider(bg)).cornerRadius(16.dp).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(value, maxLines = 1, style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, color = ColorProvider(fg)))
        Text(label, maxLines = 1, style = TextStyle(fontSize = 11.sp, color = ColorProvider(fg)))
    }
}

@Composable
private fun WidgetContent(dCount: Int, cCount: Int, balance: String, lines: List<String>) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Cream))
            .cornerRadius(24.dp)
            .padding(12.dp)
            .clickable(actionStartActivity(Intent(LocalContext.current, MainActivity::class.java)))
    ) {
        Text(
            "משפחה 🏠",
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = ColorProvider(Ink))
        )
        Spacer(GlanceModifier.height(8.dp))
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            StatBox("$dCount", "משלוחים מחכים", Color(0xFFFFE1D6), Color(0xFF5A1A0A), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            StatBox("$cCount", "קופונים פעילים", Color(0xFFD3F3EF), Color(0xFF053F3C), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            StatBox(balance, "יתרה כוללת", Color(0xFFFFEFC7), Color(0xFF4D3300), GlanceModifier.defaultWeight())
        }
        Spacer(GlanceModifier.height(8.dp))
        lines.forEach {
            Text(it, maxLines = 1, style = TextStyle(fontSize = 12.sp, color = ColorProvider(Muted)))
        }
    }
}

class FamilyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FamilyWidget()
}
