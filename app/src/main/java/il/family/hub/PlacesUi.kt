package il.family.hub

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import il.family.hub.data.Activity
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.wantsRide
import il.family.hub.sched.baseName
import il.family.hub.sched.mergedName
import il.family.hub.sched.mergeCandidates
import il.family.hub.sched.duplicateGroups
import il.family.hub.sched.rankSpots
import il.family.hub.sched.FIXED
import il.family.hub.sched.NONE
import il.family.hub.sched.NeedsAddress
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.SchoolWay
import il.family.hub.sched.Spot
import il.family.hub.sched.drives
import il.family.hub.sched.needsAddress
import il.family.hub.sched.remote
import kotlinx.coroutines.launch

/** Opens the phone's map on a point, to check that it is the right place. */
fun showOnMap(ctx: android.content.Context, lat: Double, lon: Double, label: String) {
    try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) { }
}

/**
 * Adds or edits a saved place. The address is never guessed: the parent searches and picks one of the results (or
 * uses the phone's position while standing there), and can open it on the map before saving.
 */
@Composable
fun PlaceEditDialog(initial: Spot?, prefillName: String, onDismiss: () -> Unit, onSaved: (Spot) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val book by Places.book.collectAsState()
    var name by remember { mutableStateOf(initial?.name ?: prefillName) }
    var q by remember { mutableStateOf(initial?.address ?: "") }
    var found by remember { mutableStateOf<List<Spot>>(emptyList()) }
    var chosen by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var askDelete by remember { mutableStateOf(false) }
    fun useHere() {
        busy = true; msg = ""
        scope.launch {
            val h = Places.here(ctx)
            busy = false
            if (h == null) msg = "לא הצלחתי לקבל מיקום. בדקו שהמיקום בטלפון פועל" else { found = listOf(h); chosen = h }
        }
    }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Nearby.hasForeground(ctx)) useHere() else msg = "בלי הרשאת מיקום אפשר לחפש לפי כתובת"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "📍 מקום חדש" else "📍 עריכת מקום") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("שם (למשל: בית הספר של נועה, גן קורל)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(q, { q = it }, label = { Text("כתובת: רחוב, מספר ועיר") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && q.trim().length >= 3, onClick = {
                        busy = true; msg = ""
                        scope.launch {
                            found = Places.search(ctx, q)
                            busy = false
                            chosen = null
                            if (found.isEmpty()) msg = "לא נמצא. נסו לכתוב רחוב, מספר ועיר, או ״אני שם עכשיו״"
                        }
                    }) { Text("🔍 חיפוש") }
                    OutlinedButton(enabled = !busy, onClick = {
                        if (Nearby.hasForeground(ctx)) useHere()
                        else askLocation.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    }) { Text("📍 אני שם עכשיו") }
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                if (found.size > 1) Text("בחרו את הכתובת הנכונה:", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                for (c in found) Row(
                    Modifier.fillMaxWidth().clickable { chosen = c }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = chosen == c, onClick = { chosen = c })
                    Text(c.address, fontSize = 14.sp)
                }
                chosen?.let { c ->
                    Text("✓ ${c.address}", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                    TextButton(onClick = { showOnMap(ctx, c.lat, c.lon, name.ifBlank { c.address }) }) { Text("🗺 לבדוק במפה") }
                }
                if (initial != null) TextButton(onClick = { askDelete = true }) { Text("מחיקת המקום", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && chosen != null, onClick = {
                val n = name.trim()
                if (book.spots.any { it.id != initial?.id && it.name.trim().equals(n, true) }) { msg = "כבר יש מקום בשם הזה"; return@Button }
                busy = true
                val c = chosen!!
                val s = Spot(initial?.id ?: "", n, c.address, c.lat, c.lon)
                scope.launch {
                    val err = Places.saveSpot(ctx, s, initial?.name)
                    busy = false
                    if (err == null) onSaved(s) else msg = err
                }
            }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
    if (askDelete && initial != null) AlertDialog(
        onDismissRequest = { askDelete = false },
        title = { Text("למחוק את ״${initial.name}״?") },
        text = { Text("פעילויות שנוסעים אליו יופיעו שוב ברשימת ״צריך כתובת״.") },
        confirmButton = { Button(onClick = { scope.launch { Places.deleteSpot(ctx, initial); askDelete = false; onDismiss() } }) { Text("מחיקה") } },
        dismissButton = { TextButton(onClick = { askDelete = false }) { Text("ביטול") } }
    )
}

/**
 * Chooses where an activity takes place: the chosen place on one line, and a search window with the family's places
 * (the ones used most and those close to the activity's name first; schools only for the way to school, or when typed).
 * Warns when the place has no checked address.
 */
@Composable
fun PlacePicker(place: String, prefillName: String, required: Boolean, schools: Boolean = false, onPlace: (String) -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Places.pullIfOld(ctx) }
    val book by Places.book.collectAsState()
    var adding by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("לאן?", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { if (book.spots.isEmpty()) adding = prefillName else choosing = true }) {
                Text(if (place.isBlank()) "📍 בחירת מקום" else "📍 $place")
            }
            if (book.spots.isNotEmpty()) TextButton(onClick = { adding = prefillName }) { Text("➕ חדש") }
        }
        when {
            place.isNotBlank() && book.find(place) == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "❗ ל״$place״ אין כתובת" + if (required) ", אז אי אפשר לחשב נסיעה" else "",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { adding = place }) { Text("הוספת כתובת") }
            }
            place.isNotBlank() -> Text("✓ ${book.find(place)!!.address}", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            required -> Text("בחרו מקום או הוסיפו חדש", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        }
    }
    if (choosing) PlaceChooser(prefillName, place, schools, onDismiss = { choosing = false }, onNew = { choosing = false; adding = prefillName }) {
        choosing = false; onPlace(it)
    }
    adding?.let { pre ->
        PlaceEditDialog(null, pre, onDismiss = { adding = null }) { s -> adding = null; onPlace(s.name) }
    }
}

/** A window with a search box over the saved places; a tap picks one. */
@Composable
private fun PlaceChooser(hint: String, selected: String, schools: Boolean, onDismiss: () -> Unit, onNew: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    val book by Places.book.collectAsState()
    val activities by remember { AppDb.get(ctx) }.activities().all().collectAsState(initial = emptyList())
    var q by remember { mutableStateOf("") }
    val usage = remember(activities, book) {
        val m = mutableMapOf<String, Int>()
        for (a in activities) if (a.place.isNotBlank()) m.merge(a.place.trim().lowercase(), 1, Int::plus)
        for (w in book.school.values) if (w.place.isNotBlank()) m.merge(w.place.trim().lowercase(), 1, Int::plus)
        m
    }
    val list = remember(book, usage, hint, q, schools, selected) { rankSpots(book, usage, hint, q, schools, selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("בחירת מקום") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = q, onValueChange = { q = it }, label = { Text("חיפוש מקום") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    if (list.isEmpty()) Text("לא נמצא מקום בשם הזה.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (s in list) {
                        val on = s.name.trim().equals(selected.trim(), true)
                        Row(Modifier.fillMaxWidth().clickable { onPick(s.name) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("📍 ${s.name}", fontSize = 15.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                                Text(s.address, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            if (on) Text("✓", color = MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNew) { Text("➕ מקום חדש") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

/**
 * "How do they get there?" for an activity. For children: someone drives (needs a place with an address and who brings
 * or collects), walks with them (an escort, no drive time), they go alone, or it is at home / online. For a parent-only
 * activity (work, a workout) nothing is needed by default; "needs a ride" is an opt-in.
 * [onWalk] null = no walking option (kindergarten frames).
 */
@Composable
fun TravelSection(
    activityName: String, place: String, drop: String, pickup: String, known: List<String>, parents: List<String>,
    dropLabel: String, pickupLabel: String,
    onPlace: (String) -> Unit, onDrop: (String) -> Unit, onPickup: (String) -> Unit,
    parentOnly: Boolean = false, walk: Boolean = false, onWalk: ((Boolean) -> Unit)? = null, showTitle: Boolean = true
) {
    val isRemote = Activity(key = "", name = activityName, who = "", kind = FIXED, place = place).remote()
    val initialMode = when {
        isRemote -> if (place.contains("בית")) "home" else "online"
        parentOnly -> if (wantsRide(drop) || wantsRide(pickup)) "drive" else "none"
        walk && onWalk != null && listOf(drop, pickup).any { it != ALONE && it != NONE } -> "walk"
        listOf(drop, pickup).any { it != ALONE && it != NONE } -> "drive"
        else -> "alone"
    }
    var mode by remember(parentOnly) { mutableStateOf(initialMode) }
    val options = when {
        parentOnly -> listOf("✅ אין צורך בהסעה" to "none", "🚗 צריך הסעה" to "drive")
        onWalk != null -> listOf("🚗 מסיעים" to "drive", "👣 ברגל עם מלווה" to "walk", "🚶 לבד" to "alone", "🏠 בבית" to "home", "💻 אונליין" to "online")
        else -> listOf("🚗 מסיעים" to "drive", "🚶 לבד" to "alone", "🏠 בבית" to "home", "💻 אונליין" to "online")
    }
    if (showTitle) Text("איך מגיעים?", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Chips(options, mode) { m ->
        mode = m
        onWalk?.invoke(m == "walk")
        when (m) {
            "drive", "walk" -> {
                if (isRemote) onPlace("")
                if (drop == ALONE || drop == NONE) onDrop("")
                if (pickup == ALONE || pickup == NONE) onPickup("")
            }
            "none" -> { onDrop(NONE); onPickup(NONE) }
            "alone" -> { if (isRemote) onPlace(""); onDrop(ALONE); onPickup(ALONE) }
            "home" -> { onPlace("בבית"); onDrop(NONE); onPickup(NONE) }
            "online" -> { onPlace("אונליין"); onDrop(NONE); onPickup(NONE) }
        }
    }
    when (mode) {
        "drive" -> {
            PlacePicker(place, activityName, required = true, onPlace = onPlace)
            PersonPicker(dropLabel, drop, known, parents, onDrop)
            PersonPicker(pickupLabel, pickup, known, parents, onPickup)
        }
        "walk" -> {
            PlacePicker(place, activityName, required = false, onPlace = onPlace)
            PersonPicker("מי מלווה ברגל (הלוך)", drop, known, parents, onDrop)
            PersonPicker("מי מלווה ברגל (חזור)", pickup, known, parents, onPickup)
            Text("ברגל: בלי כתובת ובלי חישוב זמן נסיעה. עדיין מופיע אם אין מי שמלווה.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        "none", "alone" -> {
            PlacePicker(place, activityName, required = false, onPlace = onPlace)
            Text("אין הסעות ולא צריך כתובת. אפשר לבחור מקום כדי שיופיע בלוז.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> Text("אין הסעות ולא צריך כתובת.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Fixes one item of "needs an address": add the address, pick a saved place, or say that nobody drives there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FixDialog(n: NeedsAddress, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val book by Places.book.collectAsState()
    var adding by remember { mutableStateOf<String?>(null) }
    fun assignAll(name: String) = scope.launch { for (a in n.activities) Places.assign(ctx, a, name); onDismiss() }
    fun legs(drop: String, pickup: String) = scope.launch {
        val all = AppDb.get(ctx).activities().everything()
        for (a in n.activities) {
            val group = if (a.key.startsWith("frame-")) a.key.substringBeforeLast("-") + "-" else null
            val targets = if (group != null) all.filter { it.key.startsWith(group) } else all.filter { it.key == a.key }
            for (t in targets) ScheduleActions.saveActivity(ctx, t.copy(defDrop = drop, defPickup = pickup))
        }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (n.place.isBlank()) n.activities.joinToString(", ") { it.name } else "״${n.place}״") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(n.activities.joinToString(" · ") { "${it.name} (${it.who})" }, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (n.place.isNotBlank()) Button(onClick = { adding = n.place }, modifier = Modifier.fillMaxWidth()) { Text("📍 הוספת כתובת ל״${n.place}״") }
                if (book.spots.isNotEmpty()) {
                    Text(if (n.place.isBlank()) "לאן נוסעים?" else "או שזה אחד המקומות השמורים:", fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in book.spots) FilterChip(selected = false, onClick = { assignAll(s.name) }, label = { Text("📍 ${s.name}") })
                    }
                }
                OutlinedButton(onClick = { adding = n.activities.first().name }, modifier = Modifier.fillMaxWidth()) { Text("➕ מקום חדש") }
                HorizontalDivider()
                Text("לא נוסעים לשם?", fontSize = 13.sp)
                OutlinedButton(onClick = { legs(ALONE, ALONE) }, modifier = Modifier.fillMaxWidth()) { Text("🚶 מגיעים לבד") }
                OutlinedButton(onClick = { legs(NONE, NONE) }, modifier = Modifier.fillMaxWidth()) { Text("🏠 בבית / אונליין / בלי הסעה") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("סגירה") } }
    )
    adding?.let { pre ->
        PlaceEditDialog(null, pre, onDismiss = { adding = null }) { s ->
            adding = null
            if (!s.name.trim().equals(n.place.trim(), true)) assignAll(s.name) else onDismiss()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SchoolDialog(child: String, known: List<String>, parents: List<String>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val book by Places.book.collectAsState()
    val w = book.schoolOf(child) ?: SchoolWay()
    var place by remember { mutableStateOf(w.place) }
    var drop by remember { mutableStateOf(w.drop) }
    var pickup by remember { mutableStateOf(w.pickup) }
    var msg by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🏫 הדרך של $child לבית הספר") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val others = book.school.filter { !it.key.trim().equals(child.trim(), true) && it.value.place.isNotBlank() }
                    .map { it.key to it.value.place }.distinctBy { it.second.lowercase() }
                if (others.isNotEmpty()) {
                    Text("לומד/ת באותו בית ספר כמו:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((k, pl) in others) FilterChip(selected = place.trim().equals(pl.trim(), true), onClick = { place = pl }, label = { Text("🏫 $k ($pl)") })
                    }
                }
                PlacePicker(place, "בית הספר", required = drop != NONE || pickup != NONE, schools = true) { place = it }
                PersonPicker("מי מביא בבוקר", drop, known, parents) { drop = it }
                PersonPicker("מי אוסף בסוף היום", pickup, known, parents) { pickup = it }
                Text("״ללא הסעה״ = הולך ברגל או בהסעה של בית הספר: לא מופיע ברשימת ההסעות.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(onClick = { scope.launch { val e = Places.setSchool(ctx, child, SchoolWay(place.trim(), drop, pickup)); if (e == null) onDismiss() else msg = e } }) { Text("שמירה") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}

private fun legText(v: String, pickup: Boolean) = when (v) {
    NONE -> if (pickup) "בלי איסוף" else "בלי הסעה"
    ALONE -> "לבד"
    "" -> "לא נקבע"
    else -> v
}

/** Settings: saved places, what still needs an address, and each child's way to school. */
@Composable
fun PlacesCard() {
    val ctx = LocalContext.current
    val db = remember { AppDb.get(ctx) }
    val activities by db.activities().all().collectAsState(initial = emptyList())
    val members by db.members().all().collectAsState(initial = emptyList())
    LaunchedEffect(Unit) { Places.pull(ctx) }
    val book by Places.book.collectAsState()
    val parents = members.filter { it.role == "parent" }.map { it.name }
    val kids = (members.filter { it.role == "child" }.map { it.name } + activities.filter { it.kind == SCHOOL }.map { it.who })
        .map { it.trim() }.filter { it.isNotBlank() }.distinct()
    val need = remember(activities, book, parents) { needsAddress(activities, book, parents) }
    val noDrive = remember(activities, parents) {
        activities.filter { (it.kind == il.family.hub.sched.FIXED || it.kind == il.family.hub.sched.FLEX) && !it.drives(parents) }
            .distinctBy { it.name.trim() + "|" + it.who.trim() }.size
    }
    var edit by remember { mutableStateOf<Spot?>(null) }
    var adding by remember { mutableStateOf(false) }
    var fix by remember { mutableStateOf<NeedsAddress?>(null) }
    var school by remember { mutableStateOf<String?>(null) }
    var merging by remember { mutableStateOf<List<Spot>?>(null) }
    val dups = remember(book) { duplicateGroups(book.spots) }
    SectionCard("מקומות וכתובות", "📍") {
        Text(
            "לכל פעילות שמסיעים אליה צריך מקום עם כתובת שבחרתם. ממנו מחושבים זמן היציאה והניווט.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val missing = need.sumOf { if (it.place.isBlank()) it.activities.size else 1 }
        if (missing == 0) Text("✓ לכל הפעילויות שמסיעים אליהן יש כתובת", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
        else {
            Text("❗ צריך כתובת ($missing)", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
            for (n in need) {
                val rows = if (n.place.isBlank()) n.activities.map { NeedsAddress("", listOf(it)) } else listOf(n)
                for (r in rows) Row(Modifier.fillMaxWidth().clickable { fix = r }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (r.place.isBlank()) "${r.activities[0].name} · ${r.activities[0].who}: לא נבחר מקום" else "״${r.place}״", fontSize = 14.sp)
                        if (r.place.isNotBlank()) Text(r.activities.joinToString(" · ") { "${it.name} (${it.who})" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("סידור", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (kids.isNotEmpty()) {
            Spacer(Modifier.size(4.dp))
            Text("🏫 הדרך לבית הספר", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            for (k in kids) {
                val w = book.schoolOf(k)
                Row(Modifier.fillMaxWidth().clickable { school = k }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(k, fontSize = 14.sp)
                        Text(
                            if (w == null) "לא הוגדר (בלי הסעות)"
                            else "${w.place.ifBlank { "לא נבחר בית ספר" }} · בבוקר: ${legText(w.drop, false)} · איסוף: ${legText(w.pickup, true)}",
                            fontSize = 12.sp,
                            color = if (w != null && (w.drop != NONE || w.pickup != NONE) && book.find(w.place) == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("עריכה", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        for (g in dups) Row(Modifier.fillMaxWidth().clickable { merging = g }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🔀 נראה שאלה אותו מקום: ${g.joinToString(", ") { it.name }}", fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("איחוד", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.size(4.dp))
        Text("המקומות השמורים", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        if (book.spots.isEmpty()) Text("עוד אין. הוסיפו את בית הספר, הגן והחוגים.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (s in book.spots) Row(Modifier.fillMaxWidth().clickable { edit = s }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("📍 ${s.name}", fontSize = 14.sp)
                Text(s.address, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { showOnMap(ctx, s.lat, s.lon, s.name) }) { Text("🗺") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { adding = true }) { Text("➕ מקום חדש") }
            if (book.spots.size >= 2) OutlinedButton(onClick = { merging = emptyList() }) { Text("🔀 איחוד מקומות") }
        }
        if (noDrive > 0) Text("$noDrive פעילויות בלי נסיעה (לבד, בבית או אונליין): להן לא צריך כתובת.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    edit?.let { s -> PlaceEditDialog(s, s.name, onDismiss = { edit = null }) { edit = null } }
    if (adding) PlaceEditDialog(null, "", onDismiss = { adding = false }) { adding = false }
    fix?.let { n -> FixDialog(n) { fix = null } }
    merging?.let { g -> MergeDialog(book.spots, g) { merging = null } }
    school?.let { k -> SchoolDialog(k, (members.map { it.name } + kids).distinct(), parents) { school = null } }
}

/** Home screen: a driven ride without an address can be fixed right there. */
@Composable
fun RidePlaceFix(r: il.family.hub.sched.Ride, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    if (r.place.isNotBlank()) {
        PlaceEditDialog(null, r.place, onDismiss = onDismiss) { s ->
            if (!s.name.trim().equals(r.place.trim(), true)) scope.launch { Places.assign(ctx, r.occ.activity, s.name) }
            onDismiss()
        }
    } else {
        var place by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("לאן נוסעים ל${r.title}?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { PlacePicker(place, r.title, required = true) { place = it } } },
            confirmButton = {
                Button(enabled = place.isNotBlank(), onClick = { scope.launch { Places.assign(ctx, r.occ.activity, place); onDismiss() } }) { Text("שמירה") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
        )
    }
}

/** Merges saved places that are really one: tick them, choose the name, and everything that used them moves to it. */
@Composable
private fun MergeDialog(all: List<Spot>, group: List<Spot>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val preset = remember(group) { mergeCandidates(group).map { it.id }.toSet() }
    var picked by remember { mutableStateOf(preset) }
    var name by remember { mutableStateOf(if (group.isEmpty()) "" else mergedName(mergeCandidates(group))) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val chosen = all.filter { it.id in picked }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🔀 איחוד מקומות") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("סמנו את המקומות שהם אותו מקום. כל הפעילויות והדרכים לבית הספר יעברו למקום המאוחד.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (s in (if (group.isEmpty()) all else all.sortedByDescending { it in group })) {
                    Row(Modifier.fillMaxWidth().clickable { picked = if (s.id in picked) picked - s.id else picked + s.id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = s.id in picked, onCheckedChange = { picked = if (it) picked + s.id else picked - s.id })
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontSize = 14.sp)
                            Text(s.address, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("שם המקום המאוחד") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium
                )
                Text("הכתובת תישאר זו של ${chosen.firstOrNull()?.name ?: "המקום הראשון שסומן"}.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (msg.isNotEmpty()) Text(msg, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(enabled = chosen.size >= 2 && name.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    val err = Places.merge(ctx, chosen.first(), chosen.drop(1), name)
                    busy = false
                    if (err == null) onDismiss() else msg = err
                }
            }) { Text("איחוד") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ביטול") } }
    )
}
