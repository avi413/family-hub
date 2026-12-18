package il.family.hub

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.sched.DAY_NAMES
import il.family.hub.sched.FIXED
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.hm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** When a person has to be at school or kindergarten each weekday (Sunday = 0), from the timetable and frames. */
fun firstStarts(person: String, activities: List<Activity>): Map<Int, Pair<Int, String>> {
    fun same(a: String) = a.trim().equals(person.trim(), true)
    val out = mutableMapOf<Int, Pair<Int, String>>()
    for (a in activities) {
        if (!same(a.who) || a.startMin < 0) continue
        val label = when {
            a.kind == SCHOOL -> "בית ספר"
            a.kind == FIXED && a.key.startsWith("frame-") -> a.name
            else -> continue
        }
        val cur = out[a.weekday]
        if (cur == null || a.startMin < cur.first) out[a.weekday] = a.startMin to label
    }
    return out
}

/** Sets alarms in the phone's clock app, one per distinct wake time, repeating on its days. */
suspend fun setPhoneAlarms(ctx: Context, person: String, wake: Map<Int, Int>): Int {
    var n = 0
    for ((time, days) in wake.entries.groupBy({ it.value }, { it.key })) {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, time / 60)
            .putExtra(AlarmClock.EXTRA_MINUTES, time % 60)
            .putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days.sorted().map { it + 1 }))
            .putExtra(AlarmClock.EXTRA_MESSAGE, "⏰ $person · לבית הספר")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(i)
            n++
        } catch (_: Exception) {
            return -1
        }
        // The clock app handles one request at a time.
        delay(900)
    }
    return n
}

private val SHORT = listOf("א׳", "ב׳", "ג׳", "ד׳", "ה׳", "ו׳", "ש׳")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakeDialog(people: List<String>, initial: String, activities: List<Activity>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
    var person by remember { mutableStateOf(initial.ifBlank { people.firstOrNull().orEmpty() }) }
    var before by remember(person) { mutableIntStateOf(prefs.getInt("wake_before_$person", 60)) }
    var busy by remember { mutableStateOf(false) }
    val starts = remember(person, activities) { firstStarts(person, activities) }
    val wake = starts.mapValues { (it.value.first - before).coerceAtLeast(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("⏰ שעון מעורר לפי הלוז") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (people.size > 1) {
                    Text("למי", fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (p in people) FilterChip(selected = p == person, onClick = { person = p }, label = { Text(p) })
                    }
                }
                Text("כמה זמן לפני תחילת הלימודים", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in listOf(30, 45, 60, 75, 90)) FilterChip(
                        selected = before == m, onClick = { before = m; prefs.edit().putInt("wake_before_$person", m).apply() },
                        label = { Text(if (m < 60) "$m דק׳" else if (m == 60) "שעה" else "שעה ו-${m - 60}") }
                    )
                }
                if (starts.isEmpty()) {
                    Text("ל$person עוד אין מערכת שעות או גן. מוסיפים בלשונית לוז, ואז חוזרים לכאן.", color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                } else {
                    for (d in 0..6) {
                        val s = starts[d] ?: continue
                        Text("יום ${DAY_NAMES[d]}: השכמה ${hm(wake.getValue(d))} · ${s.second} ב-${hm(s.first)}", fontSize = 14.sp)
                    }
                    Text(
                        "השעונים נוספים לאפליקציית השעון של הטלפון. אם המערכת משתנה, מוחקים את הישנים בשעון ולוחצים כאן שוב. " +
                            "כדאי לעשות את זה בטלפון של מי שמתעורר.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(enabled = starts.isNotEmpty() && !busy, onClick = {
                busy = true
                bgScope.launch {
                    val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { setPhoneAlarms(ctx, person, wake) }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        busy = false
                        toast(ctx, if (n < 0) "אפליקציית השעון בטלפון לא מקבלת שעונים מאפליקציות אחרות" else "נוספו $n שעונים מעוררים לשעון של הטלפון")
                        if (n >= 0) onDismiss()
                    }
                }
            }) { Text(if (busy) "מוסיף…" else "הוספה לשעון של הטלפון") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
