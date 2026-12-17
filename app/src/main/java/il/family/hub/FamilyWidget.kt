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
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import il.family.hub.data.AppDb

class FamilyWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val db = AppDb.get(context)
        val now = System.currentTimeMillis()
        val deliveries = db.deliveries().waiting()
        val coupons = db.coupons().active()
            .filter { c -> c.expiry == null || c.expiry > now }
            .sortedBy { c -> c.expiry ?: Long.MAX_VALUE }

        val dLines = deliveries.take(3).map { d ->
            val where = d.pickupPoint?.let { " · $it" } ?: ""
            "${d.carrier}$where"
        }
        val cLines = coupons.take(3).map { c ->
            val bal = c.remaining?.let { " · ${fmtMoney(it)}" } ?: ""
            val exp = c.expiry?.let { " · עד ${fmtDate(it)}" } ?: ""
            "${c.store}$bal$exp"
        }
        provideContent { WidgetContent(deliveries.size, dLines, coupons.size, cLines) }
    }
}

@Composable
private fun WidgetContent(dCount: Int, dLines: List<String>, cCount: Int, cLines: List<String>) {
    val black = ColorProvider(Color.Black)
    val gray = ColorProvider(Color(0xFF555555))
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Color.White))
            .padding(12.dp)
            .clickable(actionStartActivity(Intent(LocalContext.current, MainActivity::class.java)))
    ) {
        Text(
            "📦 משלוחים לאיסוף: $dCount",
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp, color = black)
        )
        dLines.forEach { Text(it, maxLines = 1, style = TextStyle(fontSize = 12.sp, color = gray)) }
        Spacer(GlanceModifier.height(8.dp))
        Text(
            "🎟 קופונים פעילים: $cCount",
            style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp, color = black)
        )
        cLines.forEach { Text(it, maxLines = 1, style = TextStyle(fontSize = 12.sp, color = gray)) }
    }
}

class FamilyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FamilyWidget()
}
