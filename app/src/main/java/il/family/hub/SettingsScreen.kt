package il.family.hub

import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SectionCard(title: String, emoji: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(emoji, fontSize = 22.sp)
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

/**
 * Settings = what belongs to this phone and its user (4 to 6 cards). Everything set up once for the whole family
 * (people, places, TomTom, TV, push script, App Check, AI, emergency standby, tags) is under "ניהול המשפחה",
 * which only the admin sees (in the legacy family-code mode everyone is admin, as before).
 */
@Composable
fun SettingsScreen() {
    val role by Access.role.collectAsState()
    var manage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (manage && role.isAdmin()) {
        androidx.activity.compose.BackHandler { manage = false }
        ManageScreen { manage = false }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenTitle("הגדרות", "הטלפון הזה וההעדפות שלי")
        if (role.isAdmin()) ManageEntry { manage = true }
        UpdateCard(full = true)
        AccessCard()
        AlertsCard()
        CalendarCard(role.canEdit())
        if (role.canSeeMoney()) NearbyCard()
        WakeCard()
        EmergencyCard(role.canEdit()) { Nav.tab = 99 }
        AgentsCard()
        if (role.canEdit()) MessagesCard()
        if (BuildConfig.HAS_SMS && role.canEdit()) SourcesCard()
        Spacer(Modifier.height(100.dp))
    }
}

/** The admin's way into family management, at the top of the settings. */
@Composable
private fun ManageEntry(onOpen: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🛠", fontSize = 22.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("ניהול המשפחה", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text("אנשים, מקומות, טלוויזיה, חירום ועוד. רק המנהל רואה את זה.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Text("‹", fontSize = 24.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

/** Family management (admin only): what is set up once for everyone, in five groups. */
@Composable
private fun ManageScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("→ חזרה להגדרות") }
        ScreenTitle("ניהול המשפחה", "מה שמגדירים פעם אחת לכולם")
        DashboardCard()
        SectionLabel("אנשים והרשאות")
        PeopleCard()
        if (!Access.secure(ctx)) FamilyCard()
        MembersCard()
        SectionLabel("מקומות, דרכים ומזג אוויר")
        WeatherCard(true)
        RouteCard()
        PlacesCard()
        SectionLabel("קשר בלי קליטה ותגים")
        EmergencyFamilyCard()
        TagsCard(true)
        SectionLabel("טלוויזיה והתראות מיידיות")
        TvCard()
        PushCard()
        SectionLabel("סוכני AI")
        AgentsAdminCard()
        SectionLabel("מתקדם")
        BriefCard()
        AppCheckCard()
        Spacer(Modifier.height(100.dp))
    }
}

@Composable
private fun MessagesCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    SectionCard("קליטת הודעות", "💬") {
        var ai by remember { mutableStateOf(MessageAi.enabled(ctx)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("✨ עזרה של AI בהודעות לא ברורות", fontWeight = FontWeight.SemiBold)
                Text(
                    "כשהאפליקציה לא מבינה שובר או משלוח, הטקסט של ההודעה נשלח ל-Gemini של גוגל לקריאה. הודעות אחרות לא נשלחות.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = ai, onCheckedChange = { ai = it; MessageAi.setEnabled(ctx, it) })
        }
        if (BuildConfig.HAS_SMS) {
            Text("האפליקציה קוראת הודעות SMS נכנסות באופן אוטומטי ושומרת רק הודעות שנראות כקופון או כמשלוח.", fontSize = 14.sp)
            OutlinedButton(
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
            Text(
                "בגרסה הזו אין קריאת SMS אוטומטית. אפשר לחבר אוטומציה (MacroDroid או Tasker) ששולחת כל הודעה לאפליקציה ברקע: שידור (Broadcast) עם הפעולה il.family.hub.INGEST, והמשתנים text ו-sender. או להוסיף ידנית: שתף ← משפחה, או הדבקה בכפתור +.",
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun SourcesCard() {
    val ctx = LocalContext.current
    val on = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    SectionCard("וואטסאפ ואימייל", "📲") {
        Text(
            "הגישה להתראות קולטת הודעות חדשות מוואטסאפ ומג'ימייל, ושומרת רק את מה שנראה כקופון או כמשלוח. " +
                "מאימייל נקלטים רק השולח, הנושא והשורות הראשונות, ומקבוצה מושתקת לא מגיעות התראות.",
            fontSize = 14.sp
        )
        Text(
            if (on) "הגישה להתראות פעילה ✓" else "הגישה להתראות כבויה",
            fontSize = 13.sp,
            color = if (on) Palette.Teal else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (on) "ניהול הגישה להתראות" else "הפעלת הגישה להתראות") }
        Text(
            "קופונים ישנים מקבוצה: בוואטסאפ פותחים את הקבוצה ← שלוש נקודות ← עוד ← ייצוא צ'אט ← ללא מדיה ← משפחה. " +
                "קופון ששלחתם כתמונה לא ייקלט.",
            fontSize = 14.sp
        )
    }
}

@Composable
private fun FamilyCard() {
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

    SectionCard("שיתוף משפחתי", "👨‍👩‍👧‍👦") {
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                Sync.setDeviceName(ctx, it)
            },
            label = { Text("השם שלך (מוצג לשאר המשפחה)") },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        val current = code
        if (current == null) {
            Text("כל קופון ומשלוח שנקלט אצל אחד מכם יופיע אצל כולם.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { join(Sync.newCode()) }, modifier = Modifier.fillMaxWidth()) { Text("יצירת משפחה חדשה") }
            OutlinedTextField(
                value = joinCode,
                onValueChange = { joinCode = it },
                label = { Text("או הצטרפות עם קוד מבן משפחה") },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { join(joinCode) }, enabled = joinCode.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text("הצטרף")
            }
        } else {
            Box(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("קוד המשפחה", fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(
                        current, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold,
                        fontSize = 26.sp, letterSpacing = 3.sp, color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            val dot = when {
                status.startsWith("מסונכרן") -> Palette.Teal
                status.startsWith("שגיאה") || status.startsWith("שגיאת") -> MaterialTheme.colorScheme.error
                else -> Color.Gray
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "הצטרפו למשפחה באפליקציית משפחה. קוד: $current")
                    }
                    ctx.startActivity(Intent.createChooser(send, null))
                }) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("שתף קוד")
                }
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        Sync.pullOnce(ctx, notifyNew = false)
                        status = Sync.status(ctx)
                    }
                }) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("סנכרן")
                }
                TextButton(onClick = {
                    Sync.stop()
                    Sync.setFamily(ctx, null)
                    code = null
                }) { Text("עזוב") }
            }
        }
    }
}

@Composable
private fun PushCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(Push.url(ctx)) }
    var busy by remember { mutableStateOf(false) }
    val active = Push.url(ctx).isNotBlank()
    SectionCard("התראות מיידיות", "⚡") {
        Text(
            if (active) "פעיל ✓ הודעות ומשימות בצ'אט מגיעות תוך שניות."
            else "בלי זה הודעות מהצ'אט מגיעות עד רבע שעה באיחור. מגדירים פעם אחת, בטלפון אחד, וזה עובד לכל המשפחה.",
            fontSize = 14.sp, color = if (active) Palette.Teal else MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = url, onValueChange = { url = it.trim() }, singleLine = true,
            label = { Text("כתובת הסקריפט (https://script.google.com/…)") },
            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
        )
        Button(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { Push.setUrl(ctx, url) }
                busy = false
                toast(ctx, err ?: if (url.isBlank()) "ההתראות המיידיות כובו" else "מעולה, ההתראות המיידיות פעילות")
            }
        }) { Text(if (busy) "בודק…" else "שמירה ובדיקה") }
        var report by remember { mutableStateOf("") }
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            report = "בודק…"
            scope.launch {
                report = withContext(Dispatchers.IO) { Push.diagnose(ctx) }
                busy = false
            }
        }) { Text("🔔 בדיקת התראות") }
        if (report.isNotBlank()) Text(report, fontSize = 13.sp)
        LaunchedEffect(Unit) { Push.loadLast(ctx) }
        val got by Push.lastReceived.collectAsState()
        Text("התראה אחרונה שהגיעה לטלפון הזה: " + (got ?: "עוד לא הגיעה"), fontSize = 13.sp, color = if (got != null) Palette.Teal else MaterialTheme.colorScheme.error)
        val last = ctx.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE).getString("push_last", null)
        if (last != null && report.isBlank()) Text("שליחה אחרונה: $last", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "📣 קריאות מגיעות לטלפון הזה בשם: " + Intercom.myNames(ctx).joinToString(" / ") +
                ". אם השם שלכם ברשימת המשפחה שונה, סמנו את עצמכם ב״בני המשפחה״ למעלה.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Phone alarms from the school timetable: easy to find here, not only in the timetable screen. */
@Composable
private fun WakeCard() {
    val ctx = LocalContext.current
    val db = remember { il.family.hub.data.AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    val kids = remember(members, activities) {
        (members.filter { it.role == "child" }.map { it.name } + activities.filter { it.kind == il.family.hub.sched.SCHOOL }.map { it.who })
            .filter { it.isNotBlank() }.distinct()
    }
    var open by remember { mutableStateOf(false) }
    SectionCard("שעון מעורר לפי מערכת השעות", "⏰") {
        Text(
            "מכוון שעונים מעוררים בטלפון הזה לפי שעת ההתחלה של כל יום בבית הספר. מתאים לטלפון של הילד.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (kids.isEmpty()) Text("קודם מוסיפים מערכת שעות (לוז ← מערכת שעות).", fontSize = 14.sp)
        else Button(onClick = { open = true }) { Text("⏰ הגדרת שעון מעורר") }
    }
    if (open) {
        val me = ctx.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE).getString("me_name", null).orEmpty()
        WakeDialog(kids, if (me in kids) me else "", activities) { open = false }
    }
}

@Composable
private fun TvCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    SectionCard("מסך משפחתי (טלוויזיה)", "📺") {
        Text(
            "מתקינים את האפליקציה בגוגל TV, פותחים אותה, ומופיע קוד בן 6 ספרות. מקלידים אותו כאן, " +
                "והטלוויזיה תציג את הלוז, ההסעות, המשימות והודעות הצ'אט של כל המשפחה (בלי שוברים).",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = code, onValueChange = { code = it.filter { c -> c.isDigit() }.take(6) }, singleLine = true,
            label = { Text("הקוד שעל המסך") }, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        )
        Button(enabled = !busy && code.length == 6, onClick = {
            busy = true
            scope.launch {
                result = ""
                val err = withContext(Dispatchers.IO) { Access.pairDisplay(ctx, code) }
                busy = false
                result = err ?: "✓ המסך חובר"
                if (err == null) code = ""
            }
        }) { Text(if (busy) "מחבר…" else "חיבור המסך") }
        // The full answer stays on screen (a toast cuts long messages).
        if (result.isNotBlank()) Text(
            result, fontSize = 13.sp,
            color = if (result.startsWith("✓")) Palette.OkFg else MaterialTheme.colorScheme.error
        )
    }
}
