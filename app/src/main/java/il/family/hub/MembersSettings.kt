package il.family.hub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.AppDb
import il.family.hub.sched.hm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MembersCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val members by AppDb.get(ctx).members().all().collectAsState(initial = emptyList())
    var me by remember { mutableStateOf(Alerts.meKey(ctx)) }
    var name by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("parent") }
    SectionCard("בני המשפחה", "👨‍👩‍👧‍👦") {
        Text("הגדירו מי הורה ומי ילד, ובחרו מי משתמש בטלפון הזה. לפי זה ההתראות מנותבות.", fontSize = 14.sp)
        members.forEach { m ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = me == m.key, onClick = { me = m.key; Alerts.setMe(ctx, m.key, m.name) })
                Column(Modifier.weight(1f)) {
                    Text(m.name, fontWeight = FontWeight.Bold)
                    Text(
                        (if (m.role == "parent") "הורה" else "ילד/ה") + if (me == m.key) " · הטלפון הזה" else "",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = {
                    if (me == m.key) { me = null; Alerts.setMe(ctx, null) }
                    scope.launch(Dispatchers.IO) { ScheduleActions.deleteMember(ctx, m) }
                }) { Text("הסר") }
            }
        }
        if (members.isNotEmpty() && members.none { it.key == me }) {
            Text("טרם בחרתם מי משתמש בטלפון הזה, ועד אז תגיעו כל ההתראות.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("שם") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = role == "parent", onClick = { role = "parent" }, label = { Text("הורה") })
            FilterChip(selected = role == "child", onClick = { role = "child" }, label = { Text("ילד/ה") })
        }
        Button(
            enabled = name.isNotBlank(),
            onClick = {
                val n = name
                val r = role
                scope.launch(Dispatchers.IO) { ScheduleActions.addMember(ctx, n, r) }
                name = ""
            }
        ) { Text("הוספה") }
    }
}

private val OFFSET_OPTIONS = listOf(
    120 to "שעתיים", 90 to "שעה וחצי", 60 to "שעה", 45 to "45 דקות",
    30 to "חצי שעה", 15 to "רבע שעה", 0 to "בתחילת החוג"
)

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val SCHOOL_OFFSETS = listOf(90 to "שעה וחצי", 60 to "שעה", 45 to "45 דקות", 30 to "חצי שעה", 15 to "רבע שעה", 0 to "בתחילת השיעור")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OffsetChips(options: List<Pair<Int, String>>, selected: Set<Int>, onChange: (Set<Int>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (min, label) ->
            FilterChip(
                selected = min in selected,
                onClick = { onChange(if (min in selected) selected - min else selected + min) },
                label = { Text(label) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertsCard() {
    val ctx = LocalContext.current
    var activityOn by remember { mutableStateOf(Alerts.activityOn(ctx)) }
    var offsets by remember { mutableStateOf(Alerts.offsets(ctx).toSet()) }
    var pickupOn by remember { mutableStateOf(Alerts.pickupOn(ctx)) }
    var equipOn by remember { mutableStateOf(Alerts.equipOn(ctx)) }
    var wxOn by remember { mutableStateOf(Alerts.wxOn(ctx)) }
    var leaveOn by remember { mutableStateOf(Alerts.leaveOn(ctx)) }
    var equipMin by remember { mutableIntStateOf(Alerts.equipMin(ctx)) }
    var seOn by remember { mutableStateOf(Alerts.schoolEachOn(ctx)) }
    var seMin by remember { mutableIntStateOf(Alerts.schoolEachMin(ctx)) }
    var sfOn by remember { mutableStateOf(Alerts.schoolFirstOn(ctx)) }
    var sfOffsets by remember { mutableStateOf(Alerts.schoolFirstOffsets(ctx).toSet()) }
    var slOn by remember { mutableStateOf(Alerts.schoolLastOn(ctx)) }
    var slOffsets by remember { mutableStateOf(Alerts.schoolLastOffsets(ctx).toSet()) }
    var slKids by remember { mutableStateOf(Alerts.schoolLastKids(ctx)) }
    var choresOn by remember { mutableStateOf(Alerts.choresOn(ctx)) }
    var bdOn by remember { mutableStateOf(Alerts.birthdaysOn(ctx)) }
    var bdOffsets by remember { mutableStateOf(Alerts.bdOffsets(ctx).toSet()) }
    // Rides, pickups, leave times and the weather message are the parents' business: hidden on a child's phone.
    val parent = Access.role.collectAsState().value.canEdit()
    SectionCard("התראות", "🔔") {
        SwitchRow("תזכורת לפני חוג או פעילות", activityOn) { activityOn = it; Alerts.setActivityOn(ctx, it) }
        if (activityOn) {
            Text(
                "כמה זמן לפני? כל בחירה היא התראה נוספת, אפשר לבחור כמה שרוצים.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OFFSET_OPTIONS.forEach { (min, label) ->
                    FilterChip(
                        selected = min in offsets,
                        onClick = {
                            offsets = if (min in offsets) offsets - min else offsets + min
                            Alerts.setOffsets(ctx, offsets)
                        },
                        label = { Text(label) }
                    )
                }
            }
            if (offsets.isEmpty()) Text("לא נבחר זמן, ולכן לא יגיעו תזכורות.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        }
        if (parent) SwitchRow("התרעה כשאין מי שאוסף (להורים)", pickupOn) { pickupOn = it; Alerts.setPickupOn(ctx, it) }
        SwitchRow("לפני השיעור הראשון (ילד והורים)", sfOn) { sfOn = it; Alerts.setSchoolFirstOn(ctx, it) }
        if (sfOn) {
            Text("הילד מקבל את שלו וההורים של כל הילדים. אפשר לבחור כמה זמנים.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OffsetChips(SCHOOL_OFFSETS, sfOffsets) { sfOffsets = it; Alerts.setSchoolFirstOffsets(ctx, it) }
        }
        if (parent) SwitchRow("לפני השיעור האחרון (הורים)", slOn) { slOn = it; Alerts.setSchoolLastOn(ctx, it) }
        if (parent && slOn) {
            Text("ההתראה כוללת את שעת סוף היום, כדי לדעת מתי לאסוף.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OffsetChips(SCHOOL_OFFSETS, slOffsets) { slOffsets = it; Alerts.setSchoolLastOffsets(ctx, it) }
            SwitchRow("גם לילד", slKids) { slKids = it; Alerts.setSchoolLastKids(ctx, it) }
        }
        SwitchRow("לפני כל שיעור (לפי בחירה)", seOn) { seOn = it; Alerts.setSchoolEachOn(ctx, it) }
        if (seOn) {
            Text("התראה קצרה לפני כל שיעור באמצע היום, עם שם השיעור והחדר. רק בטלפון הזה." +
                if (parent) " הורה מקבל את של כל הילדים." else "", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Chips(listOf("דקה לפני" to "1", "5 דקות לפני" to "5", "10 דקות לפני" to "10"), seMin.toString()) {
                seMin = it.toInt(); Alerts.setSchoolEachMin(ctx, seMin)
            }
        }
        SwitchRow("ציוד לבית הספר, בערב שלפני", equipOn) { equipOn = it; Alerts.setEquipOn(ctx, it) }
        if (equipOn) {
            OutlinedButton(onClick = {
                android.app.TimePickerDialog(ctx, { _, h, m -> equipMin = h * 60 + m; Alerts.setEquipMin(ctx, equipMin) }, equipMin / 60, equipMin % 60, true).show()
            }) { Text("שעת ההתראה ${hm(equipMin)}") }
        }
        if (parent) SwitchRow("🚗 מתי לצאת, לנהג של ההסעה (לפי עומסי תנועה)", leaveOn) { leaveOn = it; Alerts.setLeaveOn(ctx, it) }
        if (parent) SwitchRow("🌤 מזג אוויר בבוקר, רק כשצריך משהו (מטרייה, מעיל, מים)", wxOn) { wxOn = it; Alerts.setWxOn(ctx, it) }
        SwitchRow("תזכורות למשימות (שלי, שעבר זמנן, ושמחכות שמישהו ייקח)", choresOn) { choresOn = it; Alerts.setChoresOn(ctx, it) }
        SwitchRow("ימי הולדת", bdOn) { bdOn = it; Alerts.setBirthdaysOn(ctx, it) }
        if (bdOn) {
            Text("מתי להתריע? אפשר לבחור כמה (בשעה 9:00).", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "ביום עצמו", 1 to "יום לפני", 3 to "3 ימים לפני", 7 to "שבוע לפני").forEach { (d, label) ->
                    FilterChip(
                        selected = d in bdOffsets,
                        onClick = {
                            bdOffsets = if (d in bdOffsets) bdOffsets - d else bdOffsets + d
                            Alerts.setBdOffsets(ctx, bdOffsets)
                        },
                        label = { Text(label) }
                    )
                }
            }
        }
        Text(
            "התזכורות נבדקות בערך כל רבע שעה, לכן הזמן מדויק עד כ-15 דקות.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun AppCheckCard() {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var token by remember { mutableStateOf(AppCheckInfo.debugToken(ctx)) }
    SectionCard("אימות מול גוגל (לסריקת תמונות)", "🔐") {
        Text(
            "כדי שגוגל תקרא תמונות מהאפליקציה, צריך לאשר את הטלפון הזה פעם אחת. מעתיקים את המזהה, ובקונסול של Firebase נכנסים ל-App Check ← Apps ← Family Hub ← שלוש נקודות ← Manage debug tokens ← Add, ומדביקים.",
            fontSize = 14.sp
        )
        val t = token
        if (t == null) {
            Text("המזהה עוד לא נוצר. פתחו את האפליקציה כשיש אינטרנט ולחצו רענון.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { token = AppCheckInfo.debugToken(ctx) }) { Text("רענון") }
        } else {
            Text(t, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            Button(onClick = { clip.setText(AnnotatedString(t)); toast(ctx, "המזהה הועתק") }) { Text("העתקת המזהה") }
        }
    }
}
