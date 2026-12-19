package il.family.hub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import il.family.hub.data.AppDb
import il.family.hub.sched.choreOccurrences
import kotlinx.coroutines.delay
import java.time.LocalDate

/** The TV menu (▲ on the remote): layout, music, notifications over other apps, all tasks, screensaver. */
@Composable
fun TvMenu(onDismiss: () -> Unit, onMusic: () -> Unit, onTasks: () -> Unit, onAmbient: () -> Unit) {
    val ctx = LocalContext.current
    val layout by TvPrefs.layout.collectAsState()
    var overlayOk by remember { mutableStateOf(TvOverlay.allowed(ctx)) }
    var note by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); try { first.requestFocus() } catch (_: Exception) { } }
    // Coming back from the TV's settings: check the permission again.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            overlayOk = TvOverlay.allowed(ctx)
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.5f).fillMaxHeight(0.92f), shape = RoundedCornerShape(28.dp)) {
            LazyColumn(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("תפריט", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold) }
                item { Text("תצוגה", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                items(TvPrefs.LAYOUTS.size) { i ->
                    val (key, name) = TvPrefs.LAYOUTS[i]
                    TvRow(
                        onClick = { TvPrefs.set(ctx, key) },
                        if (i == 0) Modifier.focusRequester(first) else Modifier
                    ) {
                        Text(if (layout == key) "●" else "○", fontSize = 20.sp)
                        Text(name, fontSize = 20.sp, fontWeight = if (layout == key) FontWeight.Bold else FontWeight.Normal)
                    }
                }
                item { Text("עוד", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp)) }
                item { TvRow(onClick = onMusic) { Text("🎵", fontSize = 20.sp); Text("מוזיקה", fontSize = 20.sp) } }
                item { TvRow(onClick = onTasks) { Text("📌", fontSize = 20.sp); Text("כל המשימות", fontSize = 20.sp) } }
                item {
                    TvRow(onClick = {
                        if (overlayOk) {
                            TvOverlay.show(ctx, "🔔", "בדיקה", "כך תיראה התראה מעל כל אפליקציה", TvOverlay.TEAL, 4_000)
                            note = "נשלחה התראת בדיקה"
                        } else note = TvOverlay.requestPermission(ctx)
                    }) {
                        Text("🔔", fontSize = 20.sp)
                        Column {
                            Text("התראות מעל אפליקציות אחרות", fontSize = 20.sp)
                            Text(
                                if (overlayOk) "פעיל · לחיצה שולחת התראת בדיקה" else "כבוי · לחיצה פותחת את ההרשאה בטלוויזיה",
                                fontSize = 14.sp
                            )
                        }
                    }
                }
                if (note.isNotBlank()) item { Text(note, fontSize = 15.sp) }
                item { TvRow(onClick = onAmbient) { Text("🌙", fontSize = 20.sp); Text("שומר מסך עכשיו", fontSize = 20.sp) } }
                item { TvRow(onClick = onDismiss) { Text("✕", fontSize = 20.sp); Text("סגירה", fontSize = 20.sp) } }
            }
        }
    }
}

/** Every open task and today's chores, on a full screen (the board shows only the most urgent). */
@Composable
fun TvTasksDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val chat by FamilyChat.messages.collectAsState()
    val chores by db.chores().all().collectAsState(initial = emptyList())
    val items by db.choreItems().all().collectAsState(initial = emptyList())
    val today = LocalDate.now().toEpochDay()
    val list = remember(chat, chores, items) { tvTasks(chat, choreOccurrences(chores, items, today, today).filter { !it.done }) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); try { first.requestFocus() } catch (_: Exception) { } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.7f).fillMaxHeight(0.92f), shape = RoundedCornerShape(28.dp)) {
            LazyColumn(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("📌 כל המשימות (${list.size})", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold) }
                if (list.isEmpty()) item { Text("אין משימות פתוחות", fontSize = 20.sp) }
                items(list.size) { i ->
                    val t = list[i]
                    TvRow(onClick = {}, if (i == 0) Modifier.focusRequester(first) else Modifier) {
                        Column {
                            Text(t.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                            Text(t.side, fontSize = 15.sp, color = if (t.warn) Tv.warn else androidx.compose.ui.graphics.Color.Unspecified)
                        }
                    }
                }
                item {
                    TvRow(onClick = onDismiss, if (list.isEmpty()) Modifier.focusRequester(first) else Modifier) {
                        Text("✕", fontSize = 20.sp); Text("סגירה", fontSize = 20.sp)
                    }
                }
            }
        }
    }
}
