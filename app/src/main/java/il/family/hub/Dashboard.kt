package il.family.hub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.AppDb
import il.family.hub.sched.WeekStats
import il.family.hub.sched.buildDay
import il.family.hub.sched.needsAddress
import il.family.hub.sched.weekStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private val WARN = Color(0xFFC62828)

private fun ago(at: Long, now: Long): String {
    if (at <= 0) return "אף פעם"
    val m = (now - at) / 60_000
    return when {
        m < 2 -> "עכשיו"
        m < 60 -> "לפני $m דק׳"
        m < 48 * 60 -> "לפני ${m / 60} שע׳"
        else -> "לפני ${m / 1440} ימים"
    }
}

private fun hours(min: Int) = if (min % 60 == 0) "${min / 60}" else String.format("%.1f", min / 60.0)

/** What needs the admin's attention on one phone, in plain Hebrew (empty = all good). */
private fun warnings(d: Health.Device, latest: Int, now: Long): List<String> = buildList {
    if (now - d.at > 2 * 86_400_000L) add("לא נפתח ${(now - d.at) / 86_400_000L} ימים")
    if (latest > 0 && d.version in 1 until latest) add("גרסה ישנה (${d.version}, יש $latest)")
    if (!d.tv && !d.notif) add("התראות כבויות")
    if (!d.tv && !d.battery) add("חיסכון סוללה עלול לעכב תזכורות")
    if (d.errors.isNotEmpty()) add("${d.errors.size} שגיאות אחרונות")
}

/** "📊 לוח בקרה" for the admin: each phone's state, recent errors, and the family's week in numbers. */
@Composable
fun DashboardCard() {
    val ctx = LocalContext.current
    var devices by remember { mutableStateOf<List<Health.Device>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var latest by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<WeekStats?>(null) }
    var noAddress by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(reload) {
        Health.publish(ctx)
        val list = Health.all(ctx)
        devices = list
        failed = list == null
        latest = try { Updater.latestBuild() ?: 0 } catch (_: Exception) { 0 }
        withContext(Dispatchers.IO) {
            val db = AppDb.get(ctx)
            val acts = db.activities().everything()
            val sess = db.sessions().everything()
            val members = db.members().everything()
            val pairs = members.map { it.name to it.role }
            val zone = ZoneId.of("Asia/Jerusalem")
            val today = LocalDate.now(zone).toEpochDay()
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val school = Places.book.value.school
            val boards = (0..6).map { buildDay(today + it, acts, sess, pairs, school) }
            stats = weekStats(boards, members.filter { it.role == "child" }.map { it.name }, today, nowMin)
            noAddress = needsAddress(acts, Places.book.value, members.filter { it.role == "parent" }.map { it.name }).size
        }
    }

    SectionCard("לוח בקרה", "📊") {
        val now = System.currentTimeMillis()
        Text("קריסות ושימוש בפירוט מלא: באתר Firebase (Crashlytics, Analytics).", fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("📱 מכשירים", fontWeight = FontWeight.SemiBold)
        val list = devices
        when {
            failed -> Text("אין גישה לדוחות. אחרי פרסום חוקי האבטחה החדשים זה יעבוד.", fontSize = 13.sp, color = WARN)
            list == null -> Text("טוען…", fontSize = 13.sp)
            list.isEmpty() -> Text("עוד אין דוחות. כל טלפון ישלח דוח כשיפתחו בו את האפליקציה בגרסה הזו.", fontSize = 13.sp)
            else -> {
                val bad = list.count { warnings(it, latest, now).isNotEmpty() }
                Text(if (bad == 0) "✅ ${list.size} מכשירים, הכול תקין" else "⚠️ $bad מתוך ${list.size} מכשירים צריכים תשומת לב",
                    fontSize = 13.sp)
                list.forEach { d ->
                    val w = warnings(d, latest, now)
                    val title = (if (d.tv) "📺 " else "📱 ") + d.name.ifBlank { d.model } +
                        (if (d.me.isNotBlank() && d.me != d.name) " (${d.me})" else "")
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text(ago(d.at, now), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("גרסה ${d.version} · ${d.model} · Android ${d.android}", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (w.isEmpty()) Text("✓ תקין", fontSize = 12.sp)
                        else w.forEach { Text("• $it", fontSize = 12.sp, color = WARN) }
                        if (open == d.uid) {
                            Text(
                                listOf(
                                    "התראות: " + if (d.notif) "פועלות" else "כבויות",
                                    "חיסכון סוללה: " + if (d.battery) "לא מגביל" else "מגביל",
                                    "יומן גוגל: " + if (d.cal) d.calStatus.ifBlank { "מחובר" } else "לא מחובר",
                                    "קשר בלי קליטה: " + if (d.offline) "מוכן" else "לא מוכן",
                                    "התראה אחרונה שהגיעה: " + d.push.ifBlank { "אין" }
                                ).joinToString("\n"), fontSize = 12.sp
                            )
                            d.errors.forEach { e ->
                                val parts = e.split('\t')
                                val at = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                                Text("⚠️ ${ago(at, now)} · ${parts.getOrNull(1).orEmpty()}: ${parts.getOrNull(2).orEmpty()}",
                                    fontSize = 12.sp, color = WARN)
                            }
                        }
                        TextButton(onClick = { open = if (open == d.uid) null else d.uid }) {
                            Text(if (open == d.uid) "פחות" else "פרטים", fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }

        val s = stats
        if (s != null) {
            Text("🗓 השבוע הקרוב (7 ימים)", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            if (s.classes.isEmpty()) Text("אין ילדים ברשימת בני המשפחה.", fontSize = 13.sp)
            s.classes.forEach { (child, c) ->
                Text("• $child: " + if (c.count == 0) "אין חוגים" else "${c.count} חוגים, ${hours(c.minutes)} שעות", fontSize = 13.sp)
            }
            Text("🚗 הסעות", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            if (s.drives.isEmpty()) Text("אין הסעות עם נהג השבוע.", fontSize = 13.sp)
            s.drives.entries.sortedByDescending { it.value }.forEach { (who, n) -> Text("• $who: $n", fontSize = 13.sp) }
            if (s.noDriver > 0) Text("• ${s.noDriver} הסעות עדיין בלי נהג", fontSize = 13.sp, color = WARN)
            if (s.clashes > 0) Text("• ${s.clashes} התנגשויות בלוז", fontSize = 13.sp, color = WARN)
            if (noAddress > 0) Text("• $noAddress מקומות בלי כתובת (בהגדרות → מקומות וכתובות)", fontSize = 13.sp, color = WARN)
        }
        OutlinedButton(onClick = { devices = null; failed = false; reload++ }) { Text("רענון") }
    }
}
