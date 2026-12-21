package il.family.hub

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.AppDb
import il.family.hub.data.Member
import il.family.hub.sched.inviteCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The first screens on a phone without a family: sign in with Google, then open a family (my name, who is in it, town,
 * invitations) or join one with an invitation. An account that is already in a family goes straight back to it.
 */
object Welcome {
    /** CHOOSE is the start; WHO asks "who are you?" after joining; READY = invitations and town for a new family. */
    enum class Step { CHOOSE, NEW, JOIN, WHO, READY }

    val open = MutableStateFlow(false)
    val step = MutableStateFlow(Step.CHOOSE)

    private fun p(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
    fun skipped(ctx: Context) = p(ctx).getBoolean("welcome_skipped", false)
    fun skip(ctx: Context) { p(ctx).edit().putBoolean("welcome_skipped", true).apply(); close() }
    fun close() { open.value = false; step.value = Step.CHOOSE }
}

@Composable
fun WelcomeScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val step by Welcome.step.collectAsState()
    var signedIn by remember { mutableStateOf(Account.signedIn()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    /** Runs one step; it returns a message when something needs the person's attention. */
    fun act(block: suspend () -> String?) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            error = block().orEmpty()
            busy = false
        }
    }

    fun back() {
        error = ""
        when (step) {
            Welcome.Step.NEW, Welcome.Step.JOIN -> if (Sync.familyCode(ctx) != null) Welcome.close() else Welcome.step.value = Welcome.Step.CHOOSE
            Welcome.Step.WHO, Welcome.Step.READY -> Welcome.close()
            Welcome.Step.CHOOSE -> Welcome.skip(ctx)
        }
    }
    BackHandler(enabled = step != Welcome.Step.CHOOSE) { back() }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        when (step) {
            Welcome.Step.CHOOSE -> Choose(signedIn, busy,
                onSignIn = {
                    act {
                        val err = Account.signIn(ctx)
                        if (err == null) {
                            signedIn = true
                            // A new phone of someone who is already in a family.
                            if (withContext(Dispatchers.IO) { Access.restore(ctx) }) {
                                begin(ctx, pushLocal = false)
                                Welcome.step.value = Welcome.Step.WHO
                            }
                        }
                        err
                    }
                },
                onSkip = { Welcome.skip(ctx) })
            Welcome.Step.NEW -> NewFamily(busy) { me, others ->
                act {
                    val err = withContext(Dispatchers.IO) {
                        Access.createFamily(ctx, myName = me) ?: run {
                            val mine = ScheduleActions.ensureMember(ctx, me, "parent")
                            Alerts.setMe(ctx, mine.key, mine.name)
                            others.forEach { (n, r) -> ScheduleActions.ensureMember(ctx, n, r) }
                            null
                        }
                    }
                    if (err == null) {
                        begin(ctx, pushLocal = true)
                        Welcome.step.value = Welcome.Step.READY
                    }
                    err
                }
            }
            Welcome.Step.JOIN -> Join(busy) { text ->
                act {
                    val err = withContext(Dispatchers.IO) { Access.join(ctx, text) }
                    if (err == null) {
                        begin(ctx, pushLocal = false)
                        Welcome.step.value = Welcome.Step.WHO
                    }
                    err
                }
            }
            Welcome.Step.WHO -> Who()
            Welcome.Step.READY -> Ready()
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        if (step == Welcome.Step.NEW || step == Welcome.Step.JOIN) TextButton(onClick = { back() }, enabled = !busy) { Text("חזרה") }
    }
}

/** Connects the screens to the family that was just created or joined. */
private fun begin(ctx: Context, pushLocal: Boolean) {
    val app = ctx.applicationContext
    CoroutineScope(Dispatchers.IO).launch {
        if (pushLocal) Sync.pushAllLocal(app)
        Live.begin(app)
        Sync.pullOnce(app, notifyNew = false)
    }
}

@Composable
private fun Title(emoji: String, title: String, text: String) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(emoji, fontSize = 52.sp)
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(text, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Choose(signedIn: Boolean, busy: Boolean, onSignIn: () -> Unit, onSkip: () -> Unit) {
    Title("🏠", "ברוכים הבאים למשפחה", "הלוז, ההסעות, המשימות והצ'אט של הבית, במקום אחד.")
    if (!signedIn) {
        Button(onClick = onSignIn, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "רגע..." else "כניסה עם גוגל", fontSize = 17.sp, modifier = Modifier.padding(6.dp))
        }
        Text(
            "כך רק מי שהזמנתם רואה את המשפחה שלכם. הנתונים נשמרים בענן של מי שמפעיל את האפליקציה.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        Button(onClick = { Welcome.step.value = Welcome.Step.NEW }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("פתיחת משפחה חדשה", fontSize = 17.sp, modifier = Modifier.padding(6.dp))
        }
        OutlinedButton(onClick = { Welcome.step.value = Welcome.Step.JOIN }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("קיבלתי הזמנה", fontSize = 17.sp, modifier = Modifier.padding(6.dp))
        }
    }
    TextButton(onClick = onSkip, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("אחר כך") }
}

@Composable
private fun NewFamily(busy: Boolean, onCreate: (String, List<Pair<String, String>>) -> Unit) {
    var me by rememberSaveable { mutableStateOf(Account.name().substringBefore(' ')) }
    // One "role|name" per person, so the list survives a turned screen.
    var others by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var name by rememberSaveable { mutableStateOf("") }
    var role by rememberSaveable { mutableStateOf("child") }
    fun withTyped(): ArrayList<String> {
        val n = name.trim().replace(",", " ")
        val taken = n.equals(me.trim(), true) || others.any { it.substringAfter('|').equals(n, true) }
        return if (n.isEmpty() || taken) others else ArrayList(others + "$role|$n")
    }
    Title("👨‍👩‍👧‍👦", "מי במשפחה?", "אפשר להוסיף ולשנות גם אחר כך.")
    OutlinedTextField(
        value = me, onValueChange = { me = it }, singleLine = true, label = { Text("איך קוראים לך בבית?") },
        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
    )
    others.forEach { o ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(o.substringAfter('|'), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(if (o.startsWith("parent")) "הורה" else "ילד/ה", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { others = ArrayList(others - o) }) { Text("הסרה") }
        }
    }
    OutlinedTextField(
        value = name, onValueChange = { name = it }, singleLine = true, label = { Text("עוד מישהו בבית") },
        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = role == "child", onClick = { role = "child" }, label = { Text("ילד/ה") })
        FilterChip(selected = role == "parent", onClick = { role = "parent" }, label = { Text("הורה") })
        OutlinedButton(onClick = { others = withTyped(); name = "" }, enabled = name.isNotBlank()) { Text("הוספה") }
    }
    Button(
        // A name typed without pressing "add" counts too.
        onClick = { others = withTyped(); name = ""; onCreate(me.trim(), others.map { it.substringAfter('|') to it.substringBefore('|') }) },
        enabled = !busy && me.isNotBlank(), modifier = Modifier.fillMaxWidth()
    ) { Text(if (busy) "רגע..." else "פתיחת המשפחה", fontSize = 17.sp, modifier = Modifier.padding(6.dp)) }
}

@Composable
private fun Join(busy: Boolean, onJoin: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    Title("✉️", "הצטרפות למשפחה", "מעתיקים את הודעת ההזמנה שקיבלתם, ולוחצים כאן.")
    Button(onClick = {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val code = inviteCode(cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty())
        if (code == null) toast(ctx, "לא מצאתי הזמנה במה שהעתקתם. העתיקו את כל ההודעה ונסו שוב.")
        else { text = code; onJoin(code) }
    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(if (busy) "מצטרף..." else "הדבקת ההזמנה והצטרפות", fontSize = 17.sp, modifier = Modifier.padding(6.dp))
    }
    OutlinedTextField(
        value = text, onValueChange = { text = it }, label = { Text("או מקלידים את הקוד") }, singleLine = true,
        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
    )
    if (inviteCode(text) != null) OutlinedButton(onClick = { onJoin(text) }, enabled = !busy) { Text("הצטרפות") }
}

/** Links this phone to one of the family's members: by itself when the invitation had the name, else by a tap. */
@Composable
private fun Who() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val members by remember { AppDb.get(ctx).members().all() }.collectAsState(initial = emptyList())
    fun choose(m: Member) {
        Alerts.setMe(ctx, m.key, m.name)
        CoroutineScope(Dispatchers.IO).launch { Push.register(ctx.applicationContext) }
        Welcome.close()
    }
    LaunchedEffect(members) {
        val mine = Sync.deviceName(ctx).trim()
        members.firstOrNull { it.name.trim().equals(mine, true) }?.let { choose(it) }
    }
    Title("👋", "מי משתמש בטלפון הזה?", if (members.isEmpty()) "טוען את המשפחה..." else "כדי שתראו את היום שלכם ותקבלו את ההתראות שלכם.")
    members.forEach { m ->
        OutlinedButton(onClick = { choose(m) }, modifier = Modifier.fillMaxWidth()) { Text(m.name, fontSize = 17.sp, modifier = Modifier.padding(4.dp)) }
    }
    TextButton(onClick = {
        // Only parents may add a member; a child or a viewer just goes on.
        if (Access.role.value.canEdit()) scope.launch {
            choose(withContext(Dispatchers.IO) { ScheduleActions.ensureMember(ctx, Sync.deviceName(ctx), "parent") })
        } else Welcome.close()
    }, modifier = Modifier.fillMaxWidth()) { Text("אני לא ברשימה") }
}

/** The family exists: send invitations, choose the town, start. */
@Composable
private fun Ready() {
    val ctx = LocalContext.current
    val members by remember { AppDb.get(ctx).members().all() }.collectAsState(initial = emptyList())
    val place by WeatherRepo.place.collectAsState()
    var invite by remember { mutableStateOf<Member?>(null) }
    var town by remember { mutableStateOf(false) }
    val me = Alerts.meKey(ctx)
    val rest = members.filter { it.key != me }
    Title("🎉", "המשפחה מוכנה", if (rest.isEmpty()) "אפשר להתחיל." else "שולחים הזמנה לכל מי שיש לו טלפון.")
    rest.forEach { m ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.name, fontWeight = FontWeight.SemiBold)
                Text(if (m.role == "parent") "הורה" else "ילד/ה", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { invite = m }) { Text("הזמנה") }
        }
    }
    OutlinedButton(onClick = { town = true }, modifier = Modifier.fillMaxWidth()) {
        Text(place?.let { "🌤 העיר שלנו: ${it.name}" } ?: "🌤 בחירת עיר, למזג האוויר")
    }
    Button(onClick = { Welcome.close() }, modifier = Modifier.fillMaxWidth()) {
        Text("מתחילים", fontSize = 17.sp, modifier = Modifier.padding(6.dp))
    }
    Text("עוד הזמנות, מקומות וטלוויזיה: ⚙️ ← ניהול המשפחה.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    invite?.let { m -> InviteDialog(m.name, if (m.role == "parent") Role.PARENT else Role.CHILD) { invite = null } }
    if (town) PlaceDialog { town = false }
}
