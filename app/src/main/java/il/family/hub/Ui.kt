package il.family.hub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalShipping
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import il.family.hub.data.AppDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

@Composable
fun HubApp() {
    val ctx = LocalContext.current
    PendingInstall()
    // A phone without a family starts here (and nothing else asks for anything until it is done).
    LaunchedEffect(Unit) { if (Sync.familyCode(ctx) == null && !Welcome.skipped(ctx)) Welcome.open.value = true }
    val welcome by Welcome.open.collectAsState()
    if (welcome || (Sync.familyCode(ctx) == null && !Welcome.skipped(ctx))) {
        WelcomeScreen()
        return
    }
    val db = remember { AppDb.get(ctx) }
    val deliveries by db.deliveries().all().collectAsState(initial = emptyList())
    val allCoupons by db.coupons().all().collectAsState(initial = emptyList())
    // Only the vouchers this person may see (a child: theirs and what a parent shared with them).
    val coupons = remember(allCoupons) { Sync.visibleCoupons(ctx, allCoupons) }
    val uses by db.coupons().allUses().collectAsState(initial = emptyList())
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val sessions by db.sessions().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val chores by db.chores().all().collectAsState(initial = emptyList())
    val choreItems by db.choreItems().all().collectAsState(initial = emptyList())
    val birthdays by db.birthdays().all().collectAsState(initial = emptyList())
    var weekMode by remember { mutableIntStateOf(0) }
    var showScan by remember { mutableStateOf(false) }
    var scanVoucher by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val role by Access.role.collectAsState()
    val money = role.canSeeMoney()
    val editor = role.canEdit()
    // Tabs: 0 today, 1 schedule, 2 chat, 3 vouchers, 4 deliveries, 5 settings (opened from the gear on the today screen).
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Nav.tab) { Nav.tab?.let { if (it == 12) { tab = 1; weekMode = 2 } else tab = it; Nav.tab = null } }
    // 99 = the emergency screen (from the 🆘 button, the app icon's shortcut or an emergency notification).
    var sosOpen by remember { mutableStateOf(false) }
    LaunchedEffect(tab) { if (tab == 99) { sosOpen = true; tab = 0 } }
    LaunchedEffect(tab, weekMode) {
        val names = mapOf(0 to "today", 1 to "schedule", 2 to "chat", 3 to "vouchers", 4 to "deliveries", 5 to "settings")
        names[tab]?.let { Health.screen(ctx, if (tab == 1 && weekMode == 2) "tasks" else it) }
    }
    if (sosOpen) EmergencyScreen { sosOpen = false }
    // A viewer has no vouchers or deliveries: send them back to the today tab if one was selected.
    if (!money && (tab == 3 || tab == 4)) tab = 0
    BackHandler(enabled = tab != 0) { tab = 0 }
    val chatMsgs by FamilyChat.messages.collectAsState()
    LaunchedEffect(chatMsgs) { Sos.fromChat(ctx, chatMsgs) }
    val chatRead by FamilyChat.readAt.collectAsState()
    val meName = Sync.deviceName(ctx)
    val unread = chatMsgs.count { it.at > chatRead && it.kind != "system" && !it.hidden && !it.from.trim().equals(meName.trim(), true) }
    var showAdd by remember { mutableStateOf(false) }
    var showAddActivity by remember { mutableStateOf(false) }

    fun inBackground(block: suspend () -> Unit) {
        scope.launch(Dispatchers.IO) { block() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    LaunchedEffect(Unit) { UpdateState.refresh() }
    LaunchedEffect(coupons.size) { withContext(Dispatchers.IO) { Actions.mergeDuplicates(ctx) } }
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

    val hiddenParts by FamilyConfig.off.collectAsState()
    LaunchedEffect(Unit) { FamilyConfig.load(ctx) }
    val waitingCount = deliveries.count { !it.collected }
    val navColors = NavigationBarItemDefaults.colors(
        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedTextColor = MaterialTheme.colorScheme.primary
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = tab == 0 || tab == 5, onClick = { tab = 0 }, colors = navColors,
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) }, label = { Text("היום") }
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1 }, colors = navColors,
                    icon = { Icon(Icons.Rounded.CalendarMonth, contentDescription = null) }, label = { Text("לוז") }
                )
                NavigationBarItem(
                    selected = tab == 2, onClick = { tab = 2 }, colors = navColors,
                    icon = {
                        BadgedBox(badge = { if (unread > 0 && tab != 2) Badge { Text("$unread") } }) {
                            Icon(Icons.Rounded.Forum, contentDescription = null)
                        }
                    },
                    label = { Text("צ'אט") }
                )
                if (money && Feature.VOUCHERS.id !in hiddenParts) NavigationBarItem(
                    selected = tab == 3, onClick = { tab = 3 }, colors = navColors,
                    icon = { Icon(Icons.Rounded.ConfirmationNumber, contentDescription = null) }, label = { Text("שוברים") }
                )
                // Parcels have their own tab again (owner); the ones to collect also show among the tasks.
                if (money && Feature.DELIVERIES.id !in hiddenParts) NavigationBarItem(
                    selected = tab == 4, onClick = { tab = 4 }, colors = navColors,
                    icon = {
                        BadgedBox(badge = { if (waitingCount > 0) Badge { Text("$waitingCount") } }) {
                            Icon(Icons.Rounded.LocalShipping, contentDescription = null)
                        }
                    },
                    label = { Text("משלוחים") }
                )
            }
        },
        floatingActionButton = {
            if (editor && (tab == 1 || tab == 3 || tab == 4)) {
                ExtendedFloatingActionButton(
                    onClick = { if (tab == 1) showAddActivity = true else showAdd = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text(if (tab == 1) when (weekMode) { 0 -> "פעילות חדשה"; 1 -> "שיעור חדש"; 2 -> "משימה חדשה"; 4 -> "גן / צהרון חדש"; 5 -> "חופשה חדשה"; else -> "יום הולדת" } else "הוסף הודעה") }
                )
            }
        }
    ) { pad ->
        // The keyboard pushes the screen up (the chat's input row and last message stay above it).
        Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            Crossfade(targetState = tab, label = "tab") { t ->
                when (t) {
                    0 -> HomeScreen(
                        deliveries, coupons, activities, sessions, members, chores, choreItems,
                        money = money, canEdit = editor,
                        goTo = { tab = it },
                        onBoard = { ctx.startActivity(android.content.Intent(ctx, BoardActivity::class.java)) },
                        onCollected = { d -> inBackground { Actions.collect(ctx, d) } },
                        onUse = { c -> inBackground { Actions.useCoupon(ctx, c, null) } }
                    )
                    1 -> WeekScreen(activities, sessions, members, chores, choreItems, birthdays, weekMode, { weekMode = it }, { showScan = true }, showAddActivity) { showAddActivity = false }
                    2 -> ChatScreen(members)
                    3 -> CouponsScreen(
                        coupons, uses,
                        onUse = { c, amount -> inBackground { Actions.useCoupon(ctx, c, amount) } },
                        onDelete = { c -> inBackground { Actions.deleteCoupon(ctx, c) } },
                        onUndo = { c -> inBackground { Actions.undoUse(ctx, c) } },
                        onBarcode = { c, text, format -> inBackground { Actions.setBarcode(ctx, c, text, format) } },
                        onScanVoucher = { scanVoucher = true; showScan = true }
                    )
                    4 -> DeliveriesScreen(
                        deliveries,
                        onCollected = { d -> inBackground { Actions.collect(ctx, d) } },
                        onDelete = { d -> inBackground { Actions.deleteDelivery(ctx, d) } }
                    )
                    else -> SettingsScreen()
                }
            }
            CelebrationLayer()
        }
    }
    if (showAdd) AddDialog(onDone = { showAdd = false })
    val sharedPhoto = ScanInbox.uri
    if (showScan || sharedPhoto != null) {
        ScanDialog(sharedPhoto, members, activities, scanVoucher) { showScan = false; scanVoucher = false; ScanInbox.uri = null }
    }
}

@Composable
fun AddDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }

    var busy by remember { mutableStateOf(false) }

    fun submit(force: String?) {
        val body = text
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { Ingest.handle(ctx, "ידני", body, notify = false, force = force, allowAi = true) }
            busy = false
            val msg = when (r) {
                Ingest.Result.COUPON -> "נוסף קופון"
                Ingest.Result.DELIVERY -> "נוסף משלוח"
                Ingest.Result.UPDATED -> "הפרטים עודכנו"
                Ingest.Result.DUPLICATE -> "ההודעה כבר קיימת"
                Ingest.Result.SOS -> "עודכן במסך החירום"
                Ingest.Result.IGNORED -> "לא זוהה כקופון או משלוח, גם לא בעזרת AI. נסו לבחור סוג ידנית"
            }
            toast(ctx, msg)
            if (r != Ingest.Result.IGNORED) onDone()
        }
    }

    AlertDialog(
        onDismissRequest = onDone,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("הוספה מהודעה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("הדביקו כאן הודעה (SMS או וואטסאפ)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    minLines = 4
                )
                if (busy) Text("✨ קורא את ההודעה...", color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { submit("coupon") }, enabled = text.isNotBlank() && !busy) { Text("🎟 קופון") }
                    OutlinedButton(onClick = { submit("delivery") }, enabled = text.isNotBlank() && !busy) { Text("📦 משלוח") }
                }
            }
        },
        confirmButton = { Button(onClick = { submit(null) }, enabled = text.isNotBlank() && !busy) { Text("זיהוי אוטומטי") } },
        dismissButton = { TextButton(onClick = onDone) { Text("ביטול") } }
    )
}
