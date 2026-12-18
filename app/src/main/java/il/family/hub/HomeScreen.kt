package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Coupon
import il.family.hub.data.Delivery
import java.util.Calendar

private fun greeting(): String {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when {
        h in 5..11 -> "בוקר טוב"
        h in 12..17 -> "צהריים טובים"
        h in 18..21 -> "ערב טוב"
        else -> "לילה טוב"
    }
}

@Composable
fun HomeScreen(
    deliveries: List<Delivery>,
    coupons: List<Coupon>,
    goTo: (Int) -> Unit,
    onCollected: (Delivery) -> Unit,
    onUse: (Coupon) -> Unit
) {
    val ctx = LocalContext.current
    val now = System.currentTimeMillis()
    val waiting = deliveries.filter { !it.collected }
    val active = coupons.filter { !it.used && !couponExpired(it) }
    val balance = active.sumOf { it.remaining ?: 0.0 }
    val urgentDeliveries = waiting.filter { d ->
        (d.deadline != null && d.deadline - now < 3 * DAY_MS) || now - d.createdAt > 2 * DAY_MS
    }
    val expiring = active.filter { it.expiry != null && it.expiry - now < 14 * DAY_MS }
        .sortedBy { it.expiry }
    val nothingUrgent = urgentDeliveries.isEmpty() && expiring.isEmpty()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { UpdateCard(full = false) }
        item {
            Column(Modifier.padding(top = 12.dp)) {
                Text("${greeting()}, ${Sync.deviceName(ctx)} 👋", style = MaterialTheme.typography.headlineSmall)
                Text("הנה מה שקורה אצל המשפחה היום", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    "📦", "${waiting.size}", "משלוחים מחכים",
                    MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer,
                    Modifier.weight(1f)
                ) { goTo(1) }
                StatTile(
                    "🎟", "${active.size}", "קופונים פעילים",
                    MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
                    Modifier.weight(1f)
                ) { goTo(2) }
                StatTile(
                    "💰", fmtMoney(balance), "יתרה כוללת",
                    MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer,
                    Modifier.weight(1f)
                ) { goTo(2) }
            }
        }
        if (Sync.familyCode(ctx) == null) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("👨‍👩‍👧‍👦", fontSize = 32.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("שתפו עם המשפחה", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "כל קופון ומשלוח יופיעו אצל כולם",
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp
                            )
                        }
                        Button(onClick = { goTo(4) }) { Text("הצטרפות") }
                    }
                }
            }
        }
        if (nothingUrgent) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
                ) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("🎉", fontSize = 44.sp)
                        Text("הכול תחת שליטה", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Text(
                            "אין חבילות שמחכות ואין קופונים שעומדים לפוג",
                            color = MaterialTheme.colorScheme.onTertiaryContainer, fontSize = 13.sp
                        )
                    }
                }
            }
        } else {
            item { Text("דורש תשומת לב", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
            items(urgentDeliveries, key = { "d" + it.id }) { d ->
                val (bg, fg) = if (d.deadline != null) dueColors(d.deadline) else Palette.SoonBg to Palette.SoonFg
                val chip = if (d.deadline != null) dueText(d.deadline)
                else "מחכה ${((now - d.createdAt) / DAY_MS).toInt()} ימים"
                AttentionRow(
                    d.carrier, d.pickupPoint ?: "חבילה ממתינה לאיסוף", chip, bg, fg,
                    "נאסף"
                ) { onCollected(d) }
            }
            items(expiring, key = { "c" + it.id }) { c ->
                val (bg, fg) = dueColors(c.expiry ?: now)
                AttentionRow(
                    c.store,
                    c.remaining?.let { "יתרה ${fmtMoney(it)}" } ?: "קופון עומד לפוג",
                    dueText(c.expiry ?: now), bg, fg, "השתמשתי"
                ) { onUse(c) }
            }
        }
    }
}

@Composable
private fun StatTile(
    emoji: String, value: String, label: String,
    container: Color, content: Color, modifier: Modifier, onClick: () -> Unit
) {
    Card(
        modifier.clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(emoji, fontSize = 22.sp)
            Spacer(Modifier.height(6.dp))
            Text(value, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = content, maxLines = 1)
            Text(label, fontSize = 12.sp, color = content.copy(alpha = 0.8f), maxLines = 1)
        }
    }
}

@Composable
private fun AttentionRow(
    title: String, subtitle: String, chip: String, chipBg: Color, chipFg: Color,
    actionLabel: String, onAction: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            StoreAvatar(title, 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                Spacer(Modifier.height(6.dp))
                Pill(chip, chipBg, chipFg)
            }
            TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold) }
        }
    }
}
