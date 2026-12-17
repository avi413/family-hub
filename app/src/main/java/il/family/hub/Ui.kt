package il.family.hub

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import il.family.hub.data.AppDb
import il.family.hub.data.Coupon
import il.family.hub.data.CouponUse
import il.family.hub.data.Delivery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Red = Color(0xFFB00020)

@Composable
fun HubApp() {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    LaunchedEffect(Unit) {
        val wanted = buildList {
            if (BuildConfig.HAS_SMS) {
                add(Manifest.permission.RECEIVE_SMS)
                add(Manifest.permission.READ_SMS)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                    icon = { Text("📦") }, label = { Text("משלוחים") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                    icon = { Text("🎟") }, label = { Text("קופונים") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 },
                    icon = { Text("⚙") }, label = { Text("הגדרות") })
            }
        },
        floatingActionButton = {
            if (tab < 2) FloatingActionButton(onClick = { showAdd = true }) { Text("+", fontSize = 24.sp) }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> DeliveriesScreen()
                1 -> CouponsScreen()
                else -> SettingsScreen()
            }
        }
    }
    if (showAdd) AddDialog(onDone = { showAdd = false })
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(vertical = 12.dp))
}

// ---------------------------------------------------------------- deliveries

@Composable
fun DeliveriesScreen() {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val list by db.deliveries().all().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Header("משלוחים לאיסוף")
        if (list.isEmpty()) Text("אין משלוחים עדיין. הודעות על חבילות יופיעו כאן אוטומטית.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { d ->
                DeliveryCard(
                    d,
                    onCollected = {
                        scope.launch(Dispatchers.IO) {
                            val now = System.currentTimeMillis()
                            val upd = d.copy(
                                collected = true, collectedAt = now,
                                collectedBy = Sync.deviceName(ctx), updatedAt = now
                            )
                            db.deliveries().update(upd)
                            Sync.pushDelivery(ctx, upd)
                            FamilyWidget().updateAll(ctx)
                        }
                    },
                    onDelete = {
                        scope.launch(Dispatchers.IO) {
                            Sync.pushDelivery(ctx, d.copy(updatedAt = System.currentTimeMillis()), deleted = true)
                            db.deliveries().delete(d)
                            FamilyWidget().updateAll(ctx)
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun DeliveryCard(d: Delivery, onCollected: () -> Unit, onDelete: () -> Unit) {
    val clip = LocalClipboardManager.current
    val urgent = !d.collected && d.deadline != null && d.deadline - System.currentTimeMillis() < 2 * DAY_MS
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (d.collected) Color(0xFFEEEEEE) else MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(d.carrier, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            d.pickupPoint?.let { Text("📍 $it") }
            d.pickupCode?.let { code ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("קוד: $code")
                    TextButton(onClick = { clip.setText(AnnotatedString(code)) }) { Text("העתק") }
                }
            }
            d.deadline?.let { Text("לאסוף עד ${fmtDate(it)}", color = if (urgent) Red else Color.Unspecified) }
            Text(
                "התקבל ${fmtDate(d.createdAt)}" + if (d.owner.isNotBlank()) " · אצל ${d.owner}" else "",
                fontSize = 12.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d.collected) Text(
                    "נאסף ✓ ${fmtDate(d.collectedAt)}" + if (d.collectedBy.isNotBlank()) " · ${d.collectedBy}" else ""
                )
                else Button(onClick = onCollected) { Text("נאסף ✓") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDelete) { Text("מחק") }
            }
        }
    }
}

// ------------------------------------------------------------------ coupons

suspend fun useCoupon(ctx: Context, db: AppDb, c: Coupon, amount: Double?) {
    val now = System.currentTimeMillis()
    val rem = c.remaining
    val spent = amount ?: rem ?: 0.0
    val newRem = if (rem != null) maxOf(0.0, rem - spent) else null
    val full = amount == null || (newRem != null && newRem <= 0.0)
    if (spent > 0) {
        db.coupons().insertUse(CouponUse(couponId = c.id, amount = spent, usedAt = now, who = Sync.deviceName(ctx)))
    }
    val updated = c.copy(remaining = newRem, used = full, updatedAt = now)
    db.coupons().update(updated)
    Sync.pushCoupon(ctx, updated)
}

@Composable
fun CouponsScreen() {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val list by db.coupons().all().collectAsState(initial = emptyList())
    val uses by db.coupons().allUses().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var using by remember { mutableStateOf<Coupon?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Header("קופונים")
        if (list.isEmpty()) Text("אין קופונים עדיין. הודעות עם שוברים וקופונים יופיעו כאן אוטומטית.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { c ->
                CouponCard(
                    c,
                    uses.filter { it.couponId == c.id },
                    onUse = { using = c },
                    onDelete = {
                        scope.launch(Dispatchers.IO) {
                            Sync.pushCoupon(ctx, c.copy(updatedAt = System.currentTimeMillis()), deleted = true)
                            db.coupons().deleteUses(c.id)
                            db.coupons().delete(c)
                            FamilyWidget().updateAll(ctx)
                        }
                    }
                )
            }
        }
    }

    using?.let { c ->
        UseDialog(
            c,
            onDismiss = { using = null },
            onConfirm = { amount ->
                using = null
                scope.launch(Dispatchers.IO) {
                    useCoupon(ctx, db, c, amount)
                    FamilyWidget().updateAll(ctx)
                }
            }
        )
    }
}

@Composable
fun CouponCard(c: Coupon, uses: List<CouponUse>, onUse: () -> Unit, onDelete: () -> Unit) {
    val clip = LocalClipboardManager.current
    val now = System.currentTimeMillis()
    val expired = !c.used && c.expiry != null && c.expiry < now
    val soon = !c.used && !expired && c.expiry != null && c.expiry - now < 7 * DAY_MS
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (c.used || expired) Color(0xFFEEEEEE) else MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(c.store, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            if (c.initialAmount != null) {
                val rem = c.remaining ?: c.initialAmount
                Text(if (c.used) "נוצל במלואו (מתוך ${fmtMoney(c.initialAmount)})" else "יתרה: ${fmtMoney(rem)} מתוך ${fmtMoney(c.initialAmount)}")
            } else if (c.used) {
                Text("נוצל")
            }
            c.code?.let { code ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("קוד: $code")
                    TextButton(onClick = { clip.setText(AnnotatedString(code)) }) { Text("העתק") }
                }
            }
            c.expiry?.let {
                Text(
                    if (expired) "פג תוקף ב-${fmtDate(it)}" else "בתוקף עד ${fmtDate(it)}",
                    color = if (expired || soon) Red else Color.Unspecified
                )
            }
            if (uses.isNotEmpty()) {
                Text(
                    "שימושים: " + uses.joinToString(" · ") {
                        fmtMoney(it.amount) + " (" + fmtDate(it.usedAt) + (if (it.who.isNotBlank()) " · " + it.who else "") + ")"
                    },
                    fontSize = 12.sp
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!c.used && !expired) Button(onClick = onUse) { Text("השתמשתי") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDelete) { Text("מחק") }
            }
        }
    }
}

@Composable
fun UseDialog(c: Coupon, onDismiss: () -> Unit, onConfirm: (Double?) -> Unit) {
    var amount by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("שימוש בקופון ${c.store}") },
        text = {
            Column {
                Text(if (c.remaining != null) "יתרה: ${fmtMoney(c.remaining)}" else "לא זוהתה יתרה")
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    label = { Text("סכום שנוצל (ריק = הכול)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(amount.replace(',', '.').toDoubleOrNull()) }) { Text("אישור") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

// ---------------------------------------------------------------- add dialog

@Composable
fun AddDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }

    fun submit(force: String?) {
        val body = text
        scope.launch {
            val r = withContext(Dispatchers.IO) { Ingest.handle(ctx, "ידני", body, notify = false, force = force) }
            val msg = when (r) {
                Ingest.Result.COUPON -> "נוסף קופון"
                Ingest.Result.DELIVERY -> "נוסף משלוח"
                Ingest.Result.DUPLICATE -> "ההודעה כבר קיימת"
                Ingest.Result.IGNORED -> "לא זוהה כקופון או משלוח. נסו לבחור סוג ידנית"
            }
            toast(ctx, msg)
            if (r != Ingest.Result.IGNORED) onDone()
        }
    }

    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("הוספה מהודעה") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("הדבק כאן הודעה (SMS / וואטסאפ)") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4
                )
                Spacer(Modifier.padding(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { submit("coupon") }, enabled = text.isNotBlank()) { Text("קופון") }
                    OutlinedButton(onClick = { submit("delivery") }, enabled = text.isNotBlank()) { Text("משלוח") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { submit(null) }, enabled = text.isNotBlank()) { Text("זיהוי אוטומטי") } },
        dismissButton = { TextButton(onClick = onDone) { Text("ביטול") } }
    )
}

// ------------------------------------------------------------------ settings

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Header("הגדרות")
        if (BuildConfig.HAS_SMS) {
            Text("האפליקציה קוראת הודעות SMS נכנסות באופן אוטומטי ושומרת רק הודעות שנראות כקופון או כמשלוח.")
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { InboxScan.run(ctx) }
                        busy = false
                        toast(ctx, if (n < 0) "חסרה הרשאת SMS" else "נקלטו $n פריטים חדשים")
                    }
                }
            ) { Text("סרוק הודעות מ-90 הימים האחרונים") }
        } else {
            Text("בגרסה הזו אין קריאת SMS אוטומטית. כדי להוסיף הודעה: באפליקציית ההודעות לחצו ארוכות על ההודעה ← שתף ← משפחה. אפשר גם להדביק הודעה בכפתור +.")
        }
        Text("טיפ: הוסיפו את האפליקציה לרשימת האפליקציות שאינן מוגבלות בסוללה, כדי שהתראות התזכורת יגיעו בזמן.")
        Text("ווידג'ט: לחיצה ארוכה על מסך הבית ← ווידג'טים ← משפחה.")
        FamilySection()
    }
}

@Composable
fun FamilySection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf(Sync.familyCode(ctx)) }
    var name by remember { mutableStateOf(Sync.deviceName(ctx)) }
    var joinCode by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(Sync.status(ctx)) }

    fun join(c: String) {
        val clean = c.trim().uppercase()
        if (clean.length < 6) {
            toast(ctx, "קוד קצר מדי")
            return
        }
        Sync.setFamily(ctx, clean)
        code = clean
        scope.launch(Dispatchers.IO) {
            Sync.start(ctx)
            Sync.pushAllLocal(ctx)
            Sync.pullOnce(ctx, notifyNew = false)
            status = Sync.status(ctx)
        }
    }

    Text("שיתוף משפחתי", style = MaterialTheme.typography.titleLarge)
    OutlinedTextField(
        value = name,
        onValueChange = {
            name = it
            Sync.setDeviceName(ctx, it)
        },
        label = { Text("השם שלך (מוצג לשאר המשפחה)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    val current = code
    if (current == null) {
        Text("כל קופון ומשלוח שנקלט אצל אחד מכם יופיע אצל כולם.")
        Button(onClick = { join(Sync.newCode()) }) { Text("יצירת משפחה חדשה") }
        OutlinedTextField(
            value = joinCode,
            onValueChange = { joinCode = it },
            label = { Text("או הצטרפות עם קוד מבן משפחה") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(onClick = { join(joinCode) }, enabled = joinCode.isNotBlank()) { Text("הצטרף") }
    } else {
        Text("קוד המשפחה: $current", fontWeight = FontWeight.Bold)
        Text("סטטוס סנכרון: $status")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "הצטרפו למשפחה באפליקציית משפחה. קוד: $current")
                }
                ctx.startActivity(Intent.createChooser(send, null))
            }) { Text("שתף קוד") }
            OutlinedButton(onClick = {
                scope.launch(Dispatchers.IO) {
                    Sync.pullOnce(ctx, notifyNew = false)
                    status = Sync.status(ctx)
                }
            }) { Text("סנכרן עכשיו") }
            TextButton(onClick = {
                Sync.stop()
                Sync.setFamily(ctx, null)
                code = null
            }) { Text("עזוב") }
        }
    }
}

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
