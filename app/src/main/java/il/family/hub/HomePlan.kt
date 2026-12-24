package il.family.hub

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backpack
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.sched.ChoreOcc
import il.family.hub.sched.Leave
import il.family.hub.sched.PlanStep
import il.family.hub.sched.PlanTask
import il.family.hub.sched.Ride
import il.family.hub.sched.StepKind
import il.family.hub.sched.drivenRide
import il.family.hub.sched.hm
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** My tasks of [day] that have an hour (23:59 means "some time that day"), for the day plan. */
fun planTasks(tasks: List<ChatMsg>, me: String, day: Long): List<PlanTask> = tasks.mapNotNull { t ->
    if (!t.mine(me) || t.dueAt <= 0) return@mapNotNull null
    val d = Instant.ofEpochMilli(t.dueAt).atZone(ZoneId.systemDefault())
    val min = d.hour * 60 + d.minute
    if (d.toLocalDate().toEpochDay() != day || min == 23 * 60 + 59) null else PlanTask(t.id, t.text, t.place, min, t.notes)
}

/** "מהבית", "מבית הספר", "מ-Gym" */
fun fromText(from: String): String {
    val f = from.trim()
    return if (f.isEmpty()) "מהבית" else if (f.first() in 'א'..'ת') "מ$f" else "מ-$f"
}

/** The address to navigate to: a saved place's checked address, else the text as typed. */
private fun addressOf(place: String): String = Places.book.value.find(place)?.address?.ifBlank { null } ?: place

@Composable
private fun Line(icon: ImageVector, text: String, color: Color, bold: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, fontSize = 14.sp, lineHeight = 19.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * One step of my day: when, what, where, when to leave and from where, what to take. [next] = the coming one, larger
 * and with its action as a button. [label] is a word above the title ("עכשיו", "הבא בתור").
 */
@Composable
fun PlanCard(
    s: PlanStep, next: Boolean, label: String, leave: Leave?, nowMin: Int, today: Boolean, rain: Int?, canFix: Boolean,
    onOpen: () -> Unit, onFix: () -> Unit, onDone: (() -> Unit)?
) {
    val ctx = LocalContext.current
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val main = MaterialTheme.colorScheme.primary
    val now = s.now(nowMin) && today
    val unsaved = s.kind != StepKind.TASK && (s.goes || s.ride?.let { drivenRide(it) } == true) && Places.book.value.find(s.place) == null
    FlatCard(onOpen) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(54.dp)) {
                    Text(hm(s.start), fontWeight = FontWeight.ExtraBold, fontSize = if (next) 19.sp else 16.sp, color = if (next) main else MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    if (s.end > s.start) Text("עד ${hm(s.end)}", fontSize = 12.sp, color = quiet, maxLines = 1)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (label.isNotEmpty()) Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = main)
                    Text(s.title, fontWeight = FontWeight.Bold, fontSize = if (next) 18.sp else 16.sp, lineHeight = 23.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (s.place.isNotBlank()) Line(Icons.Rounded.Place, s.place, quiet)
                    if (s.goes && !now) {
                        val late = today && leave != null && nowMin >= leave.leaveMin
                        Line(
                            Icons.Rounded.DirectionsCar,
                            when {
                                leave == null -> "צריך לנסוע לשם ${fromText(s.from)}"
                                late -> "צריך לצאת עכשיו · ${leave.travelMin} דק׳ ${fromText(s.from)}"
                                else -> "לצאת ב-${hm(leave.leaveMin)} · ${leave.travelMin} דק׳ ${fromText(s.from)}"
                            } + if (leave != null && leave.delayMin >= 5) " (כולל ${leave.delayMin} עומס)" else "",
                            if (late) MaterialTheme.colorScheme.error else main, bold = true
                        )
                    }
                    if (unsaved && canFix && !now) Line(Icons.Rounded.Place, "אין כתובת. להוסיף, כדי לדעת מתי לצאת", MaterialTheme.colorScheme.error, onClick = onFix)
                    if (s.bring.isNotBlank()) Line(Icons.Rounded.Backpack, (if (s.kind == StepKind.TASK) "" else "לקחת: ") + s.bring, MaterialTheme.colorScheme.onSurface)
                    if (rain != null && s.place.isNotBlank()) Line(Icons.Rounded.WaterDrop, "צפוי גשם ($rain%): לקחת מטרייה", quiet)
                    if (s.escort.isNotBlank()) Line(Icons.Rounded.Group, s.escort, quiet)
                }
                val canGo = s.place.isNotBlank() && (s.goes || s.ride != null)
                if (!next && canGo) IconButton(onClick = { navigateTo(ctx, addressOf(s.place)) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Directions, contentDescription = "ניווט אל ${s.place}", tint = main)
                }
                if (onDone != null) RoundCheck(false, s.title, onDone)
            }
            if (next && s.place.isNotBlank() && (s.goes || s.ride != null)) FilledTonalButton(
                onClick = { navigateTo(ctx, addressOf(s.place)) }, modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  ניווט ל${s.place}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A ride nobody took yet: one line and one button. */
@Composable
fun OpenRideRow(r: Ride, onOpen: () -> Unit, onTake: () -> Unit) {
    FlatCard(onOpen) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(hm(r.time), fontWeight = FontWeight.Bold, modifier = Modifier.width(54.dp), maxLines = 1)
            Text(rideText(r), modifier = Modifier.weight(1f), fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FilledTonalButton(onClick = onTake) { Text("אני לוקח") }
        }
    }
}

/** One of my repeating tasks today. */
@Composable
fun MyChoreRow(o: ChoreOcc) {
    val ctx = LocalContext.current
    FlatCard {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(o.chore.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            RoundCheck(o.done, o.chore.name) { bgScope.launch { HomeActions.toggleDone(ctx, o) } }
        }
    }
}

/** A quiet one-line link to another screen. */
@Composable
fun LinkRow(text: String, onClick: () -> Unit) {
    FlatCard(onClick) {
        Text("$text ←", modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
