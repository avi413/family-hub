package il.family.hub

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Delivery
import il.family.hub.parse.SmsParser

@Composable
fun DeliveriesScreen(list: List<Delivery>, onCollected: (Delivery) -> Unit, onDelete: (Delivery) -> Unit) {
    val waiting = list.filter { !it.collected }
    val done = list.filter { it.collected }
    var showDone by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScreenTitle("משלוחים", if (waiting.isEmpty()) "אין חבילות מחכות" else "${waiting.size} מחכים לאיסוף") }
        if (waiting.isEmpty()) {
            item { EmptyState("📭", "הכול נאסף", "הודעות על משלוחים יופיעו כאן אוטומטית") }
        }
        items(waiting, key = { it.id }) { d ->
            SwipeCard(
                actionLabel = "נאסף", onAction = { onCollected(d) }, onDelete = { onDelete(d) },
                modifier = Modifier.animateItem()
            ) { DeliveryCard(d, onCollected) }
        }
        if (done.isNotEmpty()) {
            item {
                TextButton(onClick = { showDone = !showDone }) {
                    Text(if (showDone) "הסתר שנאספו (${done.size})" else "הצג שנאספו (${done.size})")
                }
            }
            if (showDone) {
                items(done, key = { it.id }) { d ->
                    SwipeCard(
                        actionLabel = null, onAction = null, onDelete = { onDelete(d) },
                        modifier = Modifier.animateItem()
                    ) { DeliveryCard(d, onCollected) }
                }
            }
        }
    }
}

/** Everything else needed at the pickup point: locker, shelf, numbers, opening hours, and the message itself. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickupDetailsBlock(d: Delivery) {
    val details = remember(d.rawText, d.pickupCode) { SmsParser.pickupDetails(d.rawText, d.pickupCode) }
    var showMessage by remember(d.id) { mutableStateOf(false) }
    val gray = MaterialTheme.colorScheme.onSurfaceVariant
    if (details.numbers.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            details.numbers.forEach { (label, value) ->
                Column {
                    Text(label, fontSize = 12.sp, color = gray)
                    Text(value, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }
    }
    if (details.hours.isNotBlank()) {
        Spacer(Modifier.height(10.dp))
        Text("שעות פתיחה", fontSize = 12.sp, color = gray)
        Text(details.hours, fontSize = 14.sp)
    }
    if (d.rawText.isNotBlank()) {
        TextButton(onClick = { showMessage = !showMessage }, contentPadding = PaddingValues(0.dp)) {
            Text(if (showMessage) "הסתרת ההודעה" else "ההודעה המלאה")
        }
        if (showMessage) SelectionContainer { Text(d.rawText, fontSize = 14.sp) }
    }
}

@Composable
fun DeliveryCard(d: Delivery, onCollected: (Delivery) -> Unit) {
    Card(
        Modifier.fillMaxWidth().animateContentSize().alpha(if (d.collected) 0.6f else 1f),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreAvatar(d.carrier, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.carrier, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        "📍 " + (d.pickupPoint ?: "נקודת האיסוף לא זוהתה"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 2
                    )
                }
                if (!d.collected && d.deadline != null) {
                    val (bg, fg) = dueColors(d.deadline)
                    Pill(dueText(d.deadline), bg, fg)
                }
            }
            d.pickupCode?.let {
                Spacer(Modifier.height(12.dp))
                CodePill(it)
            }
            PickupDetailsBlock(d)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d.collected) {
                    Text(
                        "✓ נאסף" + (if (d.collectedBy.isNotBlank()) " על ידי ${d.collectedBy}" else "") + " · " + fmtDate(d.collectedAt),
                        color = Palette.Teal, fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                    )
                } else {
                    Button(onClick = { onCollected(d) }) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text("נאסף")
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "התקבל " + fmtDate(d.createdAt) + if (d.owner.isNotBlank()) " · ${d.owner}" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
                )
            }
        }
    }
}
