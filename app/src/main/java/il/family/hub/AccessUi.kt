package il.family.hub

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val APK_LINK = Updater.RELEASES + "family-hub-lite.apk"

/** Sign-in, joining and managing the people of the family. Shown at the top of the settings. */
@Composable
fun AccessCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var signedIn by remember { mutableStateOf(Account.signedIn()) }
    var secure by remember { mutableStateOf(Access.secure(ctx)) }
    val role by Access.role.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(Sync.deviceName(ctx)) }
    var confirmLeave by remember { mutableStateOf(false) }
    val legacy = Sync.familyCode(ctx)

    fun run(block: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            val err = withContext(Dispatchers.IO) { block() }
            busy = false
            if (err != null) toast(ctx, err)
            signedIn = Account.signedIn()
            secure = Access.secure(ctx)
        }
    }

    SectionCard("החשבון שלי", "🔐") {
        // No family yet, or an admin removed this person: one way in, the same as on a new phone.
        if (legacy == null) {
            Text("פותחים משפחה חדשה או מצטרפים עם הזמנה, וכולם רואים אותו לוז, צ'אט ומשימות.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { Welcome.open.value = true }, modifier = Modifier.fillMaxWidth()) { Text("פתיחת משפחה או הצטרפות") }
            return@SectionCard
        }
        if (!signedIn) {
            Text(
                "כדי לשמור על הפרטיות של המשפחה, כל אחד נכנס עם חשבון גוגל משלו, ורואה ועושה רק מה שהתפקיד שלו מאפשר.",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = { run { Account.signIn(ctx) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "מתחבר..." else "התחברות עם גוגל")
            }
            if (!secure) {
                Text(
                    "כרגע האפליקציה עובדת במצב ישן: כל מי שיש לו את קוד המשפחה רואה ועורך הכול. מומלץ להתחבר ולעבור למצב מאובטח.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.error
                )
            }
            return@SectionCard
        }

        Text("מחובר כ-${Account.email() ?: Account.name()}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (secure && role == null) {
            Text("אין לך גישה למשפחה הזו.", fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
            Button(onClick = { confirmLeave = true }, modifier = Modifier.fillMaxWidth()) { Text("מעבר למשפחה אחרת") }
            TextButton(onClick = { scope.launch { Account.signOut(ctx); signedIn = false } }) { Text("התנתקות") }
            // The dialog below is outside this card.
            return@SectionCard
        }
        if (!secure) {
            Button(onClick = {
                run {
                    val err = Access.createFamily(ctx, legacy)
                    if (err == null) CoroutineScope(Dispatchers.IO).launch { Live.begin(ctx.applicationContext); Sync.pushAllLocal(ctx) }
                    err
                }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("הפיכה למשפחה מאובטחת (אני המנהל)") }
            Text(
                "המשפחה הקיימת שלכם נשמרת עם כל הקופונים והלוז. מי שיצטרף אחר כך צריך הזמנה ממך.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = { Welcome.step.value = Welcome.Step.JOIN; Welcome.open.value = true }, modifier = Modifier.fillMaxWidth()) { Text("קיבלתי הזמנה") }
            TextButton(onClick = { scope.launch { Account.signOut(ctx); signedIn = false } }) { Text("התנתקות") }
            return@SectionCard
        }

        // A member of a secure family.
        val r = role!!
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Pill(r.label, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            Spacer(Modifier.width(8.dp))
            Text(r.blurb, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        }
        OutlinedTextField(
            value = name, onValueChange = { name = it; Sync.setDeviceName(ctx, it) }, singleLine = true,
            label = { Text("השם שלך (מוצג לשאר המשפחה)") }, shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { confirmLeave = true }) { Text("עזיבת המשפחה") }
            TextButton(onClick = { scope.launch { Account.signOut(ctx); signedIn = false } }) { Text("התנתקות") }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("לעזוב את המשפחה?") },
            text = { Text("כל נתוני המשפחה יימחקו מהטלפון הזה (אצל השאר הם נשארים). אפשר להצטרף שוב רק עם הזמנה חדשה.") },
            confirmButton = {
                Button(onClick = {
                    confirmLeave = false
                    scope.launch { withContext(Dispatchers.IO) { Access.leave(ctx) }; Access.restartApp(ctx) }
                }) { Text("עזיבה") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("ביטול") } }
        )
    }
}

/** Family management (admin): who is in the family, their roles, and inviting someone new. */
@Composable
fun PeopleCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val role by Access.role.collectAsState()
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var showInvite by remember { mutableStateOf(false) }
    val ready = Account.signedIn() && Access.secure(ctx) && role != null
    fun refresh() {
        scope.launch { people = withContext(Dispatchers.IO) { Access.refresh(ctx); Access.people(ctx) } }
    }
    LaunchedEffect(ready) { if (ready) refresh() }
    SectionCard("אנשים והרשאות", "👥") {
        if (!ready) {
            Text("קודם עוברים למשפחה מאובטחת: הגדרות ← החשבון שלי.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SectionCard
        }
        for (p in people) PersonRow(p, canManage = role.isAdmin() && p.uid != Account.user()?.uid, isMe = p.uid == Account.user()?.uid) { refresh() }
        if (role.isAdmin()) Button(onClick = { showInvite = true }, modifier = Modifier.fillMaxWidth()) { Text("➕ הזמנת בן משפחה") }
    }
    if (showInvite) InviteDialog(onDismiss = { showInvite = false })
}

@Composable
private fun PersonRow(p: Person, canManage: Boolean, isMe: Boolean, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.name + if (isMe) " (אני)" else "", fontWeight = FontWeight.SemiBold)
            p.email?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Box {
            if (canManage) OutlinedButton(onClick = { menu = true }) { Text(p.role.label + " ▾") }
            else Pill(p.role.label, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (r in Role.values()) {
                    DropdownMenuItem(text = { Text(r.label) }, onClick = {
                        menu = false
                        if (r != p.role) scope.launch {
                            val ok = withContext(Dispatchers.IO) { Access.setRole(ctx, p.uid, r) }
                            toast(ctx, if (ok) "התפקיד עודכן" else "העדכון נכשל")
                            onChanged()
                        }
                    })
                }
                DropdownMenuItem(text = { Text("הסרה מהמשפחה") }, onClick = { menu = false; confirmRemove = true })
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("להסיר את ${p.name}?") },
            text = { Text("הוא/היא יפסיקו לראות את נתוני המשפחה מיד.") },
            confirmButton = {
                Button(onClick = {
                    confirmRemove = false
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { Access.remove(ctx, p.uid) }
                        toast(ctx, if (ok) "הוסר" else "ההסרה נכשלה")
                        onChanged()
                    }
                }) { Text("הסרה") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("ביטול") } }
        )
    }
}

/** Sends an invitation through the share sheet. [name] and [asRole] are filled in when the person is already known. */
@Composable
fun InviteDialog(name: String = "", asRole: Role = Role.PARENT, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf(name) }
    var role by remember { mutableStateOf(asRole) }
    var code by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (code == null) "הזמנת בן משפחה" else "ההזמנה מוכנה") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val c = code
                if (c == null) {
                    OutlinedTextField(
                        value = label, onValueChange = { label = it }, singleLine = true,
                        label = { Text("שם (למשל דנה)") }, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
                    )
                    Chips(Role.values().map { it.label to it.key }, role.key) { role = Role.of(it) ?: Role.PARENT }
                    Text(role.blurb, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(c, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                    Text("ההזמנה תקפה שבוע ולשימוש חד-פעמי. שלחו אותה רק לאדם שהזמנתם.", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            val c = code
            if (c == null) {
                Button(enabled = !busy && label.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        code = withContext(Dispatchers.IO) {
                            // Someone invited is also in the family's list, so the schedule and tasks know them.
                            if (role != Role.VIEWER) ScheduleActions.ensureMember(ctx, label, if (role == Role.CHILD) "child" else "parent")
                            Access.invite(ctx, role, label)
                        }
                        busy = false
                        code?.let { shareInvite(ctx, it) } ?: toast(ctx, "יצירת ההזמנה נכשלה. בדקו את החיבור לאינטרנט.")
                    }
                }) { Text("שליחת הזמנה") }
            } else {
                Button(onClick = { shareInvite(ctx, c) }) { Text("שליחה שוב") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (code == null) "ביטול" else "סגירה") } }
    )
}

private fun shareInvite(ctx: Context, code: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(
            Intent.EXTRA_TEXT,
            "הוזמנת להצטרף למשפחה שלנו באפליקציית \"משפחה\" 🏠\n\n" +
                "1. מתקינים: $APK_LINK\n" +
                "2. פותחים ונכנסים עם חשבון גוגל\n" +
                "3. מעתיקים את ההודעה הזו, לוחצים \"קיבלתי הזמנה\" ומדביקים\n\n$code"
        )
    }
    ctx.startActivity(Intent.createChooser(send, null))
}
