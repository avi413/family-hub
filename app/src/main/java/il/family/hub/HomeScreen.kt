package il.family.hub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import il.family.hub.data.Coupon
import il.family.hub.data.Delivery
import il.family.hub.data.Member
import il.family.hub.data.Session
import il.family.hub.sched.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.util.Calendar

private fun greeting(): String {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (h) {
        in 5..11 -> "בוקר טוב"
        in 12..16 -> "צהריים טובים"
        in 17..20 -> "ערב טוב"
        else -> "לילה טוב"
    }
}

/** Minutes since midnight, refreshed every minute so "now" stays true while the screen is open. */
@Composable
fun rememberNowMin(): Int {
    var now by remember { mutableIntStateOf(LocalTime.now().let { it.hour * 60 + it.minute }) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = LocalTime.now().let { it.hour * 60 + it.minute }
        }
    }
    return now
}

fun rideText(r: Ride): String = if (r.pickup) "איסוף ${r.who} מ${r.title}" else "הבאה של ${r.who} ל${r.title}"

fun driverLabel(r: Ride): String = when {
    r.driver == ALONE -> if (r.pickup) "חוזר/ת לבד" else "הולך/ת לבד"
    r.driver.isBlank() -> "לא נקבע"
    r.walk -> "👣 ${r.driver} ברגל"
    else -> r.driver
}

/** Saves who drives one leg of one day (only that day changes). */
fun setDriver(ctx: android.content.Context, r: Ride, driver: String) {
    val o = r.occ
    val s = o.session ?: Session(
        key = o.key, activityKey = o.activity.key, date = o.date, startMin = o.startMin, endMin = o.endMin,
        dropoff = o.dropoff, pickup = o.pickup, note = o.note, cancelled = o.cancelled
    )
    val upd = if (r.pickup) s.copy(pickup = driver) else s.copy(dropoff = driver)
    bgScope.launch {
        ScheduleActions.saveSession(ctx, upd)
        if (driver.isNotBlank() && driver != ALONE && o.date == LocalDate.now().toEpochDay()) {
            FamilyChat.system(ctx, "${if (r.walk) "👣" else "🚗"} $driver ${if (r.pickup) "אוסף/ת את ${r.who} מ${r.title}" else "מביא/ה את ${r.who} ל${r.title}"}${if (r.walk) " ברגל" else ""} ב-${hm(r.time)}")
        }
    }
}

/** The activity happens at home or online: no rides on any day (and none for the session of that day). */
fun noRides(ctx: android.content.Context, r: Ride) {
    val o = r.occ
    bgScope.launch {
        ScheduleActions.saveActivity(ctx, o.activity.copy(defDrop = NONE, defPickup = NONE))
        o.session?.let { ScheduleActions.saveSession(ctx, it.copy(dropoff = NONE, pickup = NONE)) }
    }
}

fun peopleOf(members: List<Member>) = members.map { it.name to it.role }

@Composable
fun PersonDot(name: String, size: Int = 36) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(storeBrush(name)),
        contentAlignment = Alignment.Center
    ) { Text(storeInitial(name), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = (size / 2.4).sp) }
}

@Composable
fun HomeScreen(
    deliveries: List<Delivery>,
    coupons: List<Coupon>,
    activities: List<Activity>,
    sessions: List<Session>,
    members: List<Member>,
    chores: List<Chore>,
    choreItems: List<ChoreItem>,
    money: Boolean,
    canEdit: Boolean,
    goTo: (Int) -> Unit,
    onBoard: () -> Unit,
    onCollected: (Delivery) -> Unit,
    onUse: (Coupon) -> Unit
) {
    val ctx = LocalContext.current
    val nowMs = System.currentTimeMillis()
    val nowMin = rememberNowMin()
    val today = LocalDate.now().toEpochDay()
    var offset by remember { mutableIntStateOf(0) }
    val day = today + offset
    LaunchedEffect(Unit) { Places.pullIfOld(ctx) }
    val book by Places.book.collectAsState()
    val board = remember(day, activities, sessions, members, book) { buildDay(day, activities, sessions, peopleOf(members), book.school) }
    LaunchedEffect(activities, sessions, members, book) { delay(4_000); AgentWeek.publish(ctx) }
    var fixRide by remember { mutableStateOf<Ride?>(null) }
    val me = remember(members) { Alerts.meKey(ctx)?.let { k -> members.firstOrNull { it.key == k }?.name } }
    var editRide by remember { mutableStateOf<Ride?>(null) }
    var calling by remember { mutableStateOf(false) }
    val chat by FamilyChat.messages.collectAsState()
    val myName = Sync.deviceName(ctx)
    val wx by WeatherRepo.wx.collectAsState()
    val leaves by Routes.leaves.collectAsState()
    var taskOpen by remember { mutableStateOf<String?>(null) }
    taskOpen?.let { id ->
        val t = chat.firstOrNull { it.id == id }
        if (t == null || t.done) taskOpen = null else TaskDetailDialog(t, myName, canEdit) { taskOpen = null }
    }
    val allTasks = chat.filter { it.kind == "task" && !it.done }.sortedBy { if (it.dueAt > 0) it.dueAt else Long.MAX_VALUE }
    // A child sees only their own day: where they are, their rides, their tasks (and tasks anyone can take).
    // If this phone is not linked to a family member, everything shows as before.
    val kidView = !canEdit && me != null && Access.role.collectAsState().value == Role.CHILD
    fun isMe(name: String) = me != null && name.trim().equals(me.trim(), true)
    val people = if (kidView) board.people.filter { isMe(it) }.ifEmpty { board.people } else board.people
    val rides = if (kidView) board.rides.filter { r -> whoList(r.who).any { isMe(it) } } else board.rides
    val openTasks = if (kidView) allTasks.filter { it.open || it.mine(me!!) } else allTasks

    val waiting = deliveries.filter { !it.collected }
    val active = coupons.filter { !it.used && !couponExpired(it) }
    val urgentDeliveries = if (!FamilyConfig.shows(Feature.DELIVERIES)) emptyList() else waiting.filter { d -> (d.deadline != null && d.deadline - nowMs < 3 * DAY_MS) || nowMs - d.createdAt > 2 * DAY_MS }
    val expiring = if (!FamilyConfig.shows(Feature.VOUCHERS)) emptyList() else active.filter { it.expiry != null && it.expiry - nowMs < 14 * DAY_MS }.sortedBy { it.expiry }
    val dayChores = remember(day, chores, choreItems) { choreOccurrences(chores, choreItems, day, day) }

    // My day as one list: what, when, where, when to leave and what to take. The family's day is one tap away.
    val hubPrefs = remember { ctx.getSharedPreferences("hub", android.content.Context.MODE_PRIVATE) }
    var familyView by remember { mutableStateOf(hubPrefs.getBoolean("home_family", false)) }
    val linked = me != null && board.people.any { isMe(it) }
    val mine = linked && (kidView || !familyView)
    val plan = if (!linked) emptyList() else dayPlan(
        board, me!!, canEdit, planTasks(allTasks, myName, day).filter { offset > 0 || it.dueMin >= nowMin },
        schoolGear(day, activities)
    ) { book.find(it) != null }
    LaunchedEffect(day, board.rides, plan, nowMin / 10) { if (canEdit) Routes.refresh(ctx, day, board.rides, if (offset == 0) nowMin else -1, plan) }
    var showPast by remember(day) { mutableStateOf(false) }
    val hasHome by Routes.home.collectAsState()
    val hasKey by Routes.hasKey.collectAsState()

    // My habits and how much of my day is done.
    LaunchedEffect(Unit) { FamilyConfig.load(ctx); MyDay.load(ctx) }
    val off by FamilyConfig.off.collectAsState()
    val habits by FamilyConfig.habits.collectAsState()
    val finished by MyDay.doneIds.collectAsState()
    val myself = me ?: myName
    val itemByKey = remember(choreItems) { choreItems.associateBy { it.key } }
    val habitRows = remember(habits, members, off, today) {
        if (Feature.HABITS.id in off) emptyList() else habits.filter { it.on(today) }.flatMap { h -> h.people(members.map { it.name.trim() }.ifEmpty { listOf(myself) }).map { h to it } }
    }
    val progress = myProgress(allTasks, chat, if (offset == 0) dayChores else emptyList(), habitRows, itemByKey, myName, myself, finished, today, true)

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { UpdateCard(full = false) }
        item {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${greeting()}${me?.let { ", $it" } ?: ""}", style = MaterialTheme.typography.headlineSmall)
                    Text(dayLabel(day), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                }
                if (Feature.OFFLINE.id !in off) IconButton(onClick = { goTo(99) }) { Text("🆘", fontSize = 20.sp) }
                IconButton(onClick = { calling = true }) { Text("📣", fontSize = 22.sp) }
                IconButton(onClick = onBoard) { Icon(Icons.Rounded.Fullscreen, contentDescription = "תצוגת מסך מלא") }
                IconButton(onClick = { goTo(5) }) { Icon(Icons.Rounded.Settings, contentDescription = "הגדרות") }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0..6) {
                    val label = when (i) { 0 -> "היום"; 1 -> "מחר"; else -> DAY_NAMES[weekdayOf(today + i)] }
                    FilterChip(selected = offset == i, onClick = { offset = i }, label = { Text(label) })
                }
            }
        }
        if (linked && !kidView) item {
            Segments(listOf("היום שלי", "כל המשפחה"), if (mine) 0 else 1) { i ->
                familyView = i == 1
                hubPrefs.edit().putBoolean("home_family", familyView).apply()
            }
        }
        if (offset == 0) item {
            val until by Sos.outingUntil.collectAsState()
            LaunchedEffect(Unit) { Sos.load(ctx) }
            if (until > nowMs) {
                val t = java.time.Instant.ofEpochMilli(until).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                val meet = il.family.hub.sched.latestMeet(Sos.msgs.collectAsState().value, nowMs)
                Card(
                    Modifier.fillMaxWidth().clickable { goTo(99) }, shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("🎡 יציאה משפחתית עד ${"%02d:%02d".format(t.hour, t.minute)}", fontWeight = FontWeight.Bold)
                        Text(meet?.let { "📍 נקודת המפגש: ${it.text}" } ?: "הולכים לאיבוד? לוחצים כאן", fontSize = 13.sp)
                    }
                }
            }
        }
        if (offset == 0 && !mine) item { BriefBlock() }
        item { WeatherBlock(board, offset, nowMin, canEdit, maxTips = if (mine) 0 else 3) }
        if (Sync.familyCode(ctx) == null) {
            item {
                Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("חברו את המשפחה", style = MaterialTheme.typography.titleMedium)
                            Text("כל אחד יראה את הלוז, השוברים והמשלוחים", fontSize = 13.sp)
                        }
                        Button(onClick = { goTo(5) }) { Text("חיבור") }
                    }
                }
            }
        }

        if (board.holidays.isNotEmpty()) item {
            Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Text(
                    "🏖 " + board.holidays.joinToString(", ") + " · אין לימודים",
                    modifier = Modifier.padding(14.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
        val notes = if (kidView) board.events.filter { n -> n.who.trim() == il.family.hub.sched.EVERYONE || whoList(n.who).any { isMe(it) } } else board.events
        if (notes.isNotEmpty()) item {
            Card(shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Text(
                    notes.joinToString("\n") { "📅 " + it.label() },
                    modifier = Modifier.padding(14.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        if (offset == 0 && progress.total > 0 && (!mine || kidView)) item { ProgressCard(progress) }
        if (mine) {
            val coming = if (offset == 0) plan.filter { !it.past(nowMin) } else plan
            val over = plan.size - coming.size
            val next = if (offset == 0) coming.firstOrNull { !it.now(nowMin) } else null
            if (coming.isEmpty()) item {
                val tomorrow = if (offset == 0) dayPlan(buildDay(today + 1, activities, sessions, peopleOf(members), book.school), me!!, canEdit).firstOrNull() else null
                FlatCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (over > 0) "סיימת את מה שתוכנן להיום" else if (offset == 0) "אין לך שום דבר מתוכנן היום" else "אין לך שום דבר מתוכנן ביום הזה", fontWeight = FontWeight.Bold)
                        if (tomorrow != null) Text("מחר מתחילים ב-${hm(tomorrow.start)}: ${tomorrow.title}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (over > 0) item { TextButton(onClick = { showPast = !showPast }) { Text(if (showPast) "להסתיר מה שעבר" else "מה שעבר היום ($over)") } }
            items(if (showPast) plan else coming, key = { "p" + it.key + it.kind }) { s ->
                val past = offset == 0 && s.past(nowMin)
                Box(Modifier.alpha(if (past) 0.5f else 1f)) {
                    PlanCard(
                        s, next = s === next, label = if (past) "" else if (offset == 0 && s.now(nowMin)) "עכשיו" else if (s === next) "הבא בתור" else "",
                        leave = if (s.goes && !past) leaves[Routes.id(day, s)] else null, nowMin = nowMin, today = offset == 0,
                        rain = wx?.hourAt(day, s.start)?.rain?.takeIf { it >= 50 && !past }, canFix = canEdit && !past,
                        onOpen = {
                            when {
                                s.taskId.isNotEmpty() -> taskOpen = s.taskId
                                s.ride != null && canEdit -> editRide = s.ride
                                else -> goTo(1)
                            }
                        },
                        onFix = { s.occ?.let { o -> fixRide = s.ride ?: Ride(o, false, s.start, me!!, s.title, s.place, me) } },
                        onDone = if (s.kind == StepKind.TASK) ({ chat.firstOrNull { it.id == s.taskId }?.let { completeTask(ctx, it) } }) else null
                    )
                }
            }
            if (plan.any { leaves[Routes.id(day, it)] != null && it.goes }) item {
                Text(Routes.CREDIT, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (canEdit && plan.any { it.goes } && (hasHome == null || !hasKey)) item {
                Text("כדי לראות מתי לצאת: הגדרות ← ניהול המשפחה ← מתי לצאת", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // What waits for a decision: rides nobody took, and being needed in two places.
            val open = if (canEdit) rides.filter { it.open && !(offset == 0 && it.time < nowMin) } else emptyList()
            val myClashes = if (kidView) emptyList() else board.clashes.filter { it.startsWith(me!!.trim() + " ") }
            if (open.isNotEmpty() || myClashes.isNotEmpty()) {
                item { GroupLabel("צריך להחליט", warn = true) }
                items(myClashes) { c -> Text(c, color = MaterialTheme.colorScheme.error, fontSize = 14.sp) }
                items(open, key = { "o" + it.key }) { r -> OpenRideRow(r, { editRide = r }) { setDriver(ctx, r, me!!) } }
            }

            // To do today, without an hour: a few, and the rest in the tasks screen.
            if (offset == 0) {
                val inPlan = plan.map { it.taskId }.toSet()
                val todo = openTasks.filter { (it.open || it.mine(myName)) && it.id !in inPlan && (it.dueAt <= endOfToday()) }
                val myChores = dayChores.filter { !it.done && isMe(it.assignee) }
                if (todo.isNotEmpty() || myChores.isNotEmpty()) item { GroupLabel("לעשות היום") }
                items(todo.take(3), key = { "t" + it.id }) { t -> TaskCard(t, myName, canEdit) { taskOpen = t.id } }
                items(myChores.take(3), key = { "ch" + it.key }) { MyChoreRow(it) }
                val myHabits = habitRows.filter { (_, p) -> isMe(p) }
                if (kidView) items(myHabits, key = { (h, _) -> "hb" + h.id }) { (h, p) -> HabitRow(h, p, habitCount(itemByKey[habitKey(h.id, today, p)]), false, null) }
                val hidden = (todo.size - 3).coerceAtLeast(0) + (myChores.size - 3).coerceAtLeast(0)
                if (hidden > 0) item { LinkRow("עוד $hidden משימות") { Nav.tab = 12 } }
                if (!kidView && myHabits.isNotEmpty()) item {
                    LinkRow("הרגלים: ${myHabits.count { (h, p) -> habitCount(itemByKey[habitKey(h.id, today, p)]) >= h.target }} מתוך ${myHabits.size} היום") { Nav.tab = 12 }
                }
                if (money && urgentDeliveries.isNotEmpty()) item { LinkRow("משלוחים שמחכים לאיסוף: ${urgentDeliveries.size}") { goTo(4) } }
                if (money && expiring.isNotEmpty()) item { LinkRow("שוברים שעומדים לפוג: ${expiring.size}") { goTo(3) } }
            }
        } else {
        if (!linked && members.isNotEmpty()) item {
            Text("כדי לראות כאן את היום שלך: הגדרות ← התראות ← ״מי אני״", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // My tasks first: things to do now, before the plans (everything else is in the schedule tab → משימות).
        val myTasks = openTasks.filter { it.open || it.mine(myName) }
        if (offset == 0 && openTasks.isNotEmpty()) {
            item { SectionLabel(if (myTasks.isEmpty()) "משימות" else "המשימות שלי") }
            if (openTasks.size > myTasks.size) item {
                TextButton(onClick = { Nav.tab = 12 }) { Text("כל המשימות (${openTasks.size}) ←") }
            }
            items(myTasks, key = { "t" + it.id }) { t -> TaskCard(t, myName, canEdit) { taskOpen = t.id } }
        }
        val myHabits = habitRows.filter { (_, p) -> p.trim().equals(myself.trim(), true) }
        if (offset == 0 && myHabits.isNotEmpty()) {
            item { SectionLabel("ההרגלים שלי") }
            items(myHabits, key = { (h, _) -> "hb" + h.id }) { (h, p) -> HabitRow(h, p, habitCount(itemByKey[habitKey(h.id, today, p)]), false, null) }
        }

        // Who is where
        item { SectionLabel(if (kidView) (if (offset == 0) "היום שלי" else "התוכנית שלי") else if (offset == 0) "מי איפה עכשיו" else "מי עסוק ב${if (offset == 1) "מחר" else "יום " + DAY_NAMES[weekdayOf(day)]}") }
        if (people.isEmpty()) {
            item {
                Text(
                    "עוד אין בני משפחה. מוסיפים בהגדרות ← ניהול המשפחה ← בני המשפחה, ואז חוגים ומערכת שעות בלשונית לוז.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp
                )
            }
        }
        items(people.chunked(2)) { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (p in pair) {
                    val (a, b) = statusText(board.slots[p].orEmpty(), nowMin, offset == 0)
                    val busyNow = offset == 0 && nowAndNext(board.slots[p].orEmpty(), nowMin).first != null
                    Card(
                        Modifier.weight(1f).clickable { goTo(1) },
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                            PersonDot(p, 34)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(p, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text(
                                    a, fontSize = 13.sp, maxLines = 2,
                                    color = if (busyNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (b.isNotBlank()) Text(b, fontSize = 12.sp, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        // Rides
        item {
            val open = rides.count { it.open && !(offset == 0 && it.time < nowMin) }
            SectionLabel((if (kidView) "ההסעות שלי" else "הסעות ואיסופים") + if (open > 0) " · $open בלי נהג" else "")
        }
        if (rides.isEmpty()) {
            item { Text("אין הסעות ${if (offset == 0) "היום" else "ביום הזה"}.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) }
        } else item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column {
                    rides.forEachIndexed { i, r ->
                        val past = offset == 0 && r.time < nowMin
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Row(
                            Modifier.fillMaxWidth().alpha(if (past) 0.45f else 1f)
                                .clickable(enabled = canEdit) { editRide = r }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(hm(r.time), fontWeight = FontWeight.Bold, modifier = Modifier.width(52.dp))
                            Column(Modifier.weight(1f)) {
                                Text(rideText(r), maxLines = 2)
                                val wet = wx?.hourAt(day, r.time)?.takeIf { it.rain >= 50 }?.let { "☔ גשם ${it.rain}%" }.orEmpty()
                                val sub = listOf(r.place, wet).filter { it.isNotBlank() }.joinToString(" · ")
                                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                if (canEdit && !past && drivenRide(r) && book.find(r.place) == null) Text(
                                    "📍 אין כתובת · להוספה", fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.clickable { fixRide = r }
                                )
                                val lv = if (!past && needsDrive(r)) leaves[Routes.id(day, r)] else null
                                if (lv != null) {
                                    val late = offset == 0 && nowMin >= lv.leaveMin
                                    Text(
                                        (if (late) "⚠ " else "") + leaveText(lv), fontSize = 12.sp, maxLines = 1,
                                        color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (r.place.isNotBlank() && !past) IconButton(onClick = { navigateTo(ctx, r.place) }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.Directions, contentDescription = "ניווט אל ${r.place}", tint = MaterialTheme.colorScheme.primary)
                            }
                            when {
                                r.open && canEdit && !past -> FilledTonalButton(
                                    onClick = { if (me != null) setDriver(ctx, r, me) else editRide = r },
                                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = Palette.SoonBg, contentColor = Palette.SoonFg),
                                    contentPadding = PaddingValues(horizontal = 12.dp)
                                ) { Text(if (me != null) "אני לוקח" else "מי לוקח?") }
                                r.open -> Pill("לא נקבע", Palette.SoonBg, Palette.SoonFg)
                                r.driver == ALONE -> Pill(driverLabel(r), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                                else -> Pill(r.driver, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        }
                    }
                    if (rides.any { leaves[Routes.id(day, it)] != null }) Text(
                        Routes.CREDIT + " · מהבית", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    )
                }
            }
        }
        if (!kidView) items(board.clashes) { c ->
            Text("⚠️ $c", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }

        // Chores
        if (dayChores.isNotEmpty()) item {
            val done = dayChores.count { it.done }
            Card(
                Modifier.fillMaxWidth().clickable { Nav.tab = 12 },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("🔁 משימות קבועות · $done מתוך ${dayChores.size} בוצעו", fontWeight = FontWeight.Bold)
                    dayChores.filter { !it.done }.take(4).forEach {
                        Text("• ${it.chore.name}" + if (it.assignee.isNotBlank()) " · ${it.assignee}" else " · לא שובץ", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Needs attention (vouchers and deliveries)
        if (money && offset == 0 && (urgentDeliveries.isNotEmpty() || expiring.isNotEmpty())) {
            item { SectionLabel("דורש תשומת לב") }
            items(urgentDeliveries, key = { "d" + it.id }) { d ->
                val (bg, fg) = if (d.deadline != null) dueColors(d.deadline) else Palette.SoonBg to Palette.SoonFg
                val chip = if (d.deadline != null) dueText(d.deadline) else "מחכה ${((nowMs - d.createdAt) / DAY_MS).toInt()} ימים"
                AttentionRow(d.carrier, d.pickupPoint ?: "חבילה ממתינה לאיסוף", chip, bg, fg, "נאסף") { onCollected(d) }
            }
            items(expiring.take(3), key = { "c" + it.id }) { c ->
                val (bg, fg) = dueColors(c.expiry ?: nowMs)
                AttentionRow(c.store, c.remaining?.let { "יתרה ${fmtMoney(it)}" } ?: "שובר עומד לפוג", dueText(c.expiry ?: nowMs), bg, fg, "השתמשתי") { onUse(c) }
            }
        }
        }
    }

    if (calling) IntercomDialog(members) { calling = false }
    fixRide?.let { r -> RidePlaceFix(r) { fixRide = null } }
    editRide?.let { r ->
        RideDialog(r, members, onDismiss = { editRide = null }, onNoRides = {
            editRide = null
            noRides(ctx, r)
        }) { driver ->
            editRide = null
            setDriver(ctx, r, driver)
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun RideDialog(r: Ride, members: List<Member>, onDismiss: () -> Unit, onNoRides: () -> Unit, onSave: (String) -> Unit) {
    var driver by remember { mutableStateOf(r.driver) }
    val parents = members.filter { it.role == "parent" }.map { it.name }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(rideText(r)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${dayLabel(r.occ.date)} · ${hm(r.time)}" + if (r.place.isNotBlank()) " · ${r.place}" else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
                PersonPicker(if (r.pickup) "מי אוסף" else "מי מביא", driver, members.map { it.name }, parents) { driver = it }
                Text("משנה רק את היום הזה. לשינוי קבוע ערכו את החוג בלשונית לוז.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (r.occ.activity.key.startsWith("school-")) Text("הדרך הקבועה לבית הספר: הגדרות ← ניהול המשפחה ← מקומות וכתובות.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else OutlinedButton(onClick = onNoRides, modifier = Modifier.fillMaxWidth()) { Text("🏠 מהבית או אונליין · בלי הסעות בכלל") }
            }
        },
        confirmButton = { Button(onClick = { onSave(driver) }) { Text("שמירה") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

@Composable
private fun AttentionRow(
    title: String, subtitle: String, chip: String, chipBg: Color, chipFg: Color,
    actionLabel: String, onAction: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            StoreAvatar(title, 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                Spacer(Modifier.height(6.dp))
                Pill(chip, chipBg, chipFg)
            }
            TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold) }
        }
    }
}
