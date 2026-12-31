package il.family.hub

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Delivery
import il.family.hub.parse.SPOTS
import il.family.hub.parse.SmsParser
import il.family.hub.parse.hasStreet
import il.family.hub.parse.openNow
import il.family.hub.parse.pickupAddress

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

/** Re-reads the clock twice a minute, so "open now" stays true while the screen is open. */
@Composable
private fun rememberNow(): java.time.LocalDateTime {
    val now by produceState(java.time.LocalDateTime.now()) {
        while (true) { kotlinx.coroutines.delay(30_000); value = java.time.LocalDateTime.now() }
    }
    return now
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NumbersRow(numbers: List<Pair<String, String>>, size: Int) {
    if (numbers.isEmpty()) return
    Spacer(Modifier.height(12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        numbers.forEach { (label, value) ->
            Column {
                Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, fontWeight = FontWeight.Bold, fontSize = size.sp)
            }
        }
    }
}

/**
 * What a person standing at the pickup point needs, with nothing to open (owner, Dec 2026): open or closed, where the
 * parcel lies, the code, all opening hours, the way there and the message's own link.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickupBlock(d: Delivery, point: String?) {
    val ctx = LocalContext.current
    val details = remember(d.rawText) { SmsParser.pickupDetails(d.rawText) }
    val open = openNow(details.hours, rememberNow())
    var showMessage by remember(d.id) { mutableStateOf(false) }
    val gray = MaterialTheme.colorScheme.onSurfaceVariant
    if (!d.collected && open != null) {
        val (bg, fg) = when {
            !open.open -> Palette.UrgentBg to Palette.UrgentFg
            open.closingSoon -> Palette.SoonBg to Palette.SoonFg
            else -> Palette.OkBg to Palette.OkFg
        }
        Spacer(Modifier.height(12.dp))
        Text(
            open.text, color = fg, fontWeight = FontWeight.Bold, fontSize = 16.sp,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
    if (details.item.isNotBlank()) {
        Spacer(Modifier.height(12.dp))
        Text("מה אוספים", fontSize = 12.sp, color = gray)
        Text(details.item, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
    // Where it lies comes first: it is what the clerk asks for.
    val (spots, others) = details.numbers.partition { it.first in SPOTS }
    NumbersRow(spots.filter { it.second != d.pickupCode }, 24)
    // With no code, the parcel's number is the one to show and copy.
    val main = d.pickupCode ?: others.firstOrNull { it.first == "משלוח" }?.second
    main?.let { code ->
        Spacer(Modifier.height(12.dp))
        // Some messages have no code, only the parcel's number: call it what it is.
        CodePill(code, label = details.numbers.firstOrNull { it.second == code }?.first ?: "קוד איסוף")
    }
    NumbersRow(others.filter { it.second != main }, 16)
    if (!d.collected && details.bookFirst) {
        Spacer(Modifier.height(12.dp))
        Text("בסניפי דואר צריך לזמן תור מראש", fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    if (details.hours.isNotBlank()) {
        Spacer(Modifier.height(12.dp))
        Text("שעות פתיחה", fontSize = 12.sp, color = gray)
        Text(details.hours, fontSize = 14.sp)
    } else if (!d.collected) {
        Spacer(Modifier.height(12.dp))
        Text(
            "שעות הפתיחה לא כתובות בהודעה" + if (details.link != null) ", אפשר לבדוק בקישור" else "",
            fontSize = 13.sp, color = gray
        )
    }
    // Stays after "collected": that is when the call is needed.
    details.phone?.let { phone ->
        Spacer(Modifier.height(12.dp))
        if (details.callAfter) Text("אחרי הקבלה צריך להתקשר", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = {
            runCatching {
                ctx.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", phone, null))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }) { Text("חיוג \u2066$phone\u2069") }
    }
    if (!d.collected && (point != null || details.link != null)) {
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (point != null) OutlinedButton(onClick = { navigateTo(ctx, pickupAddress(point)) }) {
                Text(if (hasStreet(point)) "ניווט" else "חיפוש במפה")
            }
            details.link?.let { link ->
                OutlinedButton(onClick = { openUrl(ctx, link) }) {
                    Text(
                        when {
                            details.linkHasHours -> "שעות ופרטי הנקודה"
                            details.receivedLink != null -> "מידע נוסף"
                            else -> "הקישור מההודעה"
                        }
                    )
                }
            }
        }
    }
    // Pressed after collecting, so it stays on a collected parcel too.
    details.receivedLink?.let { link ->
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = { openUrl(ctx, link) }, contentPadding = PaddingValues(0.dp)) { Text("אחרי האיסוף: אישור קבלה") }
    }
    if (d.rawText.isNotBlank()) {
        TextButton(onClick = { showMessage = !showMessage }, contentPadding = PaddingValues(0.dp)) {
            Text(if (showMessage) "הסתרת ההודעה" else "ההודעה המלאה")
        }
        if (showMessage) SelectionContainer { Text(linked(d.rawText), fontSize = 14.sp) }
    }
}

@Composable
fun DeliveryCard(d: Delivery, onCollected: (Delivery) -> Unit) {
    // A parcel saved by an older version may lack the point although its message has it.
    // or keep the shop and the street as one piece ("(בית עסק)" in the middle).
    val fresh = remember(d) { SmsParser.parseDelivery("", d.rawText, d.createdAt) }
    val point = d.pickupPoint?.takeIf { !it.contains("(בית עסק") && !it.startsWith("חנות:") } ?: fresh.pickupPoint ?: d.pickupPoint
    val carrier = if (d.carrier == "hfd") fresh.carrier else d.carrier
    Card(
        Modifier.fillMaxWidth().animateContentSize().alpha(if (d.collected) 0.6f else 1f),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreAvatar(carrier, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(carrier, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        "📍 " + (point ?: "נקודת האיסוף לא זוהתה"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, maxLines = 3
                    )
                }
                if (!d.collected && d.deadline != null) {
                    val (bg, fg) = dueColors(d.deadline)
                    Pill(dueText(d.deadline), bg, fg)
                }
            }
            PickupBlock(d, point)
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
