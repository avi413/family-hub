package il.family.hub

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Coupon
import il.family.hub.data.CouponUse
import il.family.hub.data.logEntries

fun couponExpired(c: Coupon): Boolean = !c.used && c.expiry != null && c.expiry < System.currentTimeMillis()

@Composable
fun CouponsScreen(
    list: List<Coupon>,
    uses: List<CouponUse>,
    onUse: (Coupon, Double?) -> Unit,
    onDelete: (Coupon) -> Unit,
    onUndo: (Coupon) -> Unit,
    onBarcode: (Coupon, String, String) -> Unit,
    onScanVoucher: () -> Unit
) {
    val canEdit = Access.role.collectAsState().value.canEdit()
    var query by remember { mutableStateOf("") }
    var byStore by remember { mutableStateOf(true) }
    var open by remember { mutableStateOf(setOf<String>()) }
    val q = query.trim().lowercase()
    fun matches(c: Coupon): Boolean = q.isEmpty() || q.split(' ').filter { it.isNotEmpty() }.all { w ->
        listOf(c.store, c.code.orEmpty(), c.note, c.owner, c.initialAmount?.toInt()?.toString().orEmpty()).any { it.lowercase().contains(w) }
    }
    val active = list.filter { !it.used && !couponExpired(it) && matches(it) }
    val finished = list.filter { (it.used || couponExpired(it)) && matches(it) }
    val allActive = list.filter { !it.used && !couponExpired(it) }
    var showFinished by remember { mutableStateOf(false) }
    var using by remember { mutableStateOf<Coupon?>(null) }
    var showCode by remember { mutableStateOf<Coupon?>(null) }
    var attachFor by remember { mutableStateOf<Coupon?>(null) }
    val total = allActive.sumOf { it.remaining ?: 0.0 }
    val groups = active.groupBy { it.store.trim().lowercase() }.toList().sortedBy { it.first }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ScreenTitle(
                "קופונים",
                if (allActive.isEmpty()) "אין קופונים פעילים" else "${allActive.size} פעילים · ${allActive.map { it.store.trim().lowercase() }.distinct().size} חנויות · יתרה כוללת ${fmtMoney(total)}"
            )
        }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("🔎 חיפוש לפי חנות, קוד או סכום") },
                trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("✕") } },
                modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = byStore, onClick = { byStore = true }, label = { Text("לפי חנות") })
                FilterChip(selected = !byStore, onClick = { byStore = false }, label = { Text("לפי תוקף") })
                if (canEdit) AssistChip(onClick = onScanVoucher, label = { Text("📷 סריקה") })
            }
        }
        if (active.isEmpty()) {
            if (list.isEmpty()) item { EmptyState("🎟", "אין קופונים עדיין", "הודעות עם שוברים וקופונים יופיעו כאן אוטומטית") }
            else item { EmptyState("🔎", "לא נמצא", "נסו חיפוש אחר") }
        }
        if (byStore) {
            for ((key, items) in groups) {
                val expanded = q.isNotEmpty() || key in open
                item(key = "g:$key") {
                    StoreHeader(items, expanded, Modifier.animateItem()) { open = if (key in open) open - key else open + key }
                }
                if (expanded) items(items, key = { it.id }) { c ->
                    SwipeCard(
                        actionLabel = "השתמשתי", onAction = { using = c }, onDelete = { onDelete(c) },
                        modifier = Modifier.animateItem().padding(start = 12.dp)
                    ) { CouponCard(c, uses.filter { it.couponId == c.id }, onUseClick = { using = c }, onBarcode = { if (c.barcode != null) showCode = c else attachFor = c }) }
                }
            }
        } else items(active, key = { it.id }) { c ->
            SwipeCard(
                actionLabel = "השתמשתי", onAction = { using = c }, onDelete = { onDelete(c) },
                modifier = Modifier.animateItem()
            ) { CouponCard(c, uses.filter { it.couponId == c.id }, onUseClick = { using = c }, onBarcode = { if (c.barcode != null) showCode = c else attachFor = c }) }
        }
        if (finished.isNotEmpty()) {
            item {
                TextButton(onClick = { showFinished = !showFinished }) {
                    Text(if (showFinished) "הסתר שנוצלו ופגו (${finished.size})" else "הצג שנוצלו ופגו (${finished.size})")
                }
            }
            if (showFinished) {
                items(finished, key = { it.id }) { c ->
                    SwipeCard(actionLabel = null, onAction = null, onDelete = { onDelete(c) }, modifier = Modifier.animateItem()) {
                        CouponCard(c, uses.filter { it.couponId == c.id }, onUseClick = {}, onUndo = if (c.used) ({ onUndo(c) }) else null, onBarcode = { if (c.barcode != null) showCode = c else attachFor = c })
                    }
                }
            }
        }
    }

    showCode?.let { c ->
        BarcodeDialog(c.store, c.barcode ?: "", c.barcodeFormat ?: "QR_CODE") { showCode = null }
    }
    attachFor?.let { c ->
        AttachBarcodeDialog(c.code.orEmpty(), onDismiss = { attachFor = null }) { text, format ->
            attachFor = null
            onBarcode(c, text, format)
        }
    }
    using?.let { c ->
        UseDialog(
            c,
            onDismiss = { using = null },
            onConfirm = { amount ->
                using = null
                onUse(c, amount)
            }
        )
    }
}

@Composable
private fun StoreHeader(items: List<Coupon>, expanded: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val store = items.first().store
    val sum = items.sumOf { it.remaining ?: 0.0 }
    val soon = items.mapNotNull { it.expiry }.minOrNull()
    Card(
        modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(RoundedCornerShape(50)).background(storeBrush(store)).padding(horizontal = 14.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(storeInitial(store), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(store, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, maxLines = 1)
                Text(
                    (if (items.size == 1) "שובר אחד" else "${items.size} שוברים") + (if (sum > 0) " · ${fmtMoney(sum)}" else ""),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp
                )
            }
            if (soon != null) {
                val (bg, fg) = dueColors(soon)
                Pill(dueText(soon), bg, fg)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (expanded) "▴" else "▾", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun CouponCard(c: Coupon, uses: List<CouponUse>, onUseClick: () -> Unit, onUndo: (() -> Unit)? = null, onBarcode: () -> Unit = {}) {
    val expired = couponExpired(c)
    val inactive = c.used || expired
    val gradient = if (inactive) Brush.linearGradient(listOf(Color(0xFF9E9488), Color(0xFFC9C0B4))) else storeBrush(c.store)

    Card(
        Modifier.fillMaxWidth().animateContentSize().alpha(if (inactive) 0.7f else 1f),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column {
            // Gift-card banner
            Box(Modifier.fillMaxWidth().background(gradient).padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.28f)).padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(storeInitial(c.store), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.store, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, maxLines = 1)
                        Text(
                            when {
                                c.used -> "נוצל במלואו"
                                expired -> "פג תוקף ב-${fmtDate(c.expiry ?: 0)}"
                                c.expiry != null -> "בתוקף עד ${fmtDate(c.expiry)}"
                                else -> "ללא תאריך תפוגה"
                            },
                            color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp
                        )
                    }
                    if (!inactive && c.expiry != null) {
                        val (bg, fg) = dueColors(c.expiry)
                        Pill(dueText(c.expiry), bg, fg)
                    }
                }
            }
            Column(Modifier.padding(16.dp)) {
                if (c.initialAmount != null && c.initialAmount > 0) {
                    val rem = if (c.used) 0.0 else (c.remaining ?: c.initialAmount)
                    val fraction by animateFloatAsState((rem / c.initialAmount).toFloat().coerceIn(0f, 1f), label = "balance")
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(fmtMoney(rem), fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "מתוך ${fmtMoney(c.initialAmount)}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                        color = if (fraction < 0.25f) Palette.Coral else Palette.Teal,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        strokeCap = StrokeCap.Round
                    )
                    Spacer(Modifier.height(12.dp))
                }
                c.code?.let {
                    CodePill(it)
                    Spacer(Modifier.height(if (c.note.isBlank()) 12.dp else 4.dp))
                }
                if (c.note.isNotBlank()) {
                    Text(c.note, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                }
                if (uses.isNotEmpty()) {
                    Text(
                        "שימושים: " + uses.joinToString(" · ") {
                            fmtMoney(it.amount) + " (" + fmtDate(it.usedAt) + (if (it.who.isNotBlank()) " · " + it.who else "") + ")"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!inactive) Button(onClick = onUseClick) { Text("השתמשתי") }
                    if (onUndo != null) Button(onClick = onUndo) { Text("↩ ביטול שימוש") }
                    if (c.barcode != null || Access.role.collectAsState().value.canEdit()) {
                        OutlinedButton(onClick = onBarcode) { Text(if (c.barcode != null) "▦ הצגת ברקוד" else "➕ ברקוד") }
                    }
                }
                val link = Regex("""https?://[^\s]+""").find(c.rawText)?.value?.trimEnd('.', ',', ')', ';')
                if (link != null) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = {
                        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text("🔗 פתיחת השובר באתר") }
                }
                if (c.owner.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("התקבל אצל ${c.owner}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                val entries = remember(c.log) { c.logEntries() }
                if (entries.isNotEmpty()) {
                    var showLog by remember { mutableStateOf(false) }
                    TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "▴ הסתר היסטוריה" else "📜 היסטוריה (${entries.size})") }
                    if (showLog) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((at, who, what) in entries) {
                            Text("${fmtDate(at)} ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at))} · $who · $what", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UseDialog(c: Coupon, onDismiss: () -> Unit, onConfirm: (Double?) -> Unit) {
    var amount by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("שימוש בקופון ${c.store}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (c.remaining != null) "יתרה: ${fmtMoney(c.remaining)}" else "לא זוהתה יתרה")
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    label = { Text("כמה נוצל? (ריק = הכול)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(amount.replace(',', '.').toDoubleOrNull()) }) { Text("אישור") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
