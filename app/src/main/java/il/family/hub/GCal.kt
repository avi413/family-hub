package il.family.hub

import android.accounts.Account as GAccount
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import il.family.hub.data.Activity
import il.family.hub.data.AppDb
import il.family.hub.data.Session
import il.family.hub.sched.CAL_DAYS
import il.family.hub.sched.CalIn
import il.family.hub.sched.DAY
import il.family.hub.sched.EVERYONE
import il.family.hub.sched.FLEX
import il.family.hub.sched.NONE
import il.family.hub.sched.calKey
import il.family.hub.sched.calOut
import il.family.hub.sched.calRelevant
import il.family.hub.sched.calTag
import il.family.hub.sched.calTagOf
import il.family.hub.sched.occurrences
import il.family.hub.sched.sessionKey
import il.family.hub.sched.taskDocId
import il.family.hub.sched.taskTime
import il.family.hub.sched.weekdayOf
import il.family.hub.sched.whoFromTitle
import il.family.hub.sched.whoList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * Two-way sync of this phone's person with their Google Calendar (the rules are in sched/CalSync.kt).
 * The Google account already signed in to the app gives calendar access once (Google's own consent screen); the
 * access token stays with Google Play services on this phone and is never stored or sent anywhere but to Google.
 * Runs from the 15-minute worker and when the app opens; a parent's chosen calendars come into the family schedule,
 * and the family's events that concern this person go out to the calendar they chose.
 */
object GCal {
    private val SCOPES = listOf(
        Scope("https://www.googleapis.com/auth/calendar.events"),
        Scope("https://www.googleapis.com/auth/calendar.calendarlist.readonly"),
        Scope("https://www.googleapis.com/auth/tasks")
    )
    private const val TASKS = "https://tasks.googleapis.com/tasks/v1/"
    private const val API = "https://www.googleapis.com/calendar/v3/"
    private val ZONE: ZoneId = ZoneId.of("Asia/Jerusalem")

    /** A calendar of the connected account. */
    data class Cal(val id: String, val name: String, val writable: Boolean, val primary: Boolean)

    val calendars = MutableStateFlow<List<Cal>>(emptyList())
    val imports = MutableStateFlow<Set<String>>(emptySet())
    val export = MutableStateFlow("")
    val connected = MutableStateFlow(false)
    /** Google Tasks of this account into the app (and the app's tasks for this person into Google Tasks). */
    val tasksOn = MutableStateFlow(true)
    val status = MutableStateFlow("")
    private val lock = Mutex()

    private fun p(ctx: Context) = ctx.getSharedPreferences("gcal", Context.MODE_PRIVATE)

    /** Marks of the calendars this phone brings in: Google already reminds this person of those events. */
    fun ownTags(ctx: Context): Set<String> =
        if (!p(ctx).getBoolean("on", false)) emptySet() else p(ctx).getStringSet("imports", emptySet()).orEmpty().map { il.family.hub.sched.calTag(it) }.toSet()

    fun load(ctx: Context) {
        val pr = p(ctx)
        connected.value = pr.getBoolean("on", false)
        tasksOn.value = pr.getBoolean("tasks_on", true)
        imports.value = pr.getStringSet("imports", emptySet()).orEmpty()
        export.value = pr.getString("export", "").orEmpty()
        status.value = pr.getString("status", "").orEmpty()
        calendars.value = try {
            val a = JSONArray(pr.getString("cals", "[]"))
            (0 until a.length()).map { a.getJSONObject(it) }.map { Cal(it.getString("id"), it.getString("name"), it.optBoolean("w"), it.optBoolean("p")) }
        } catch (_: Exception) { emptyList() }
    }

    fun setImport(ctx: Context, id: String, on: Boolean) {
        val s = if (on) imports.value + id else imports.value - id
        imports.value = s
        p(ctx).edit().putStringSet("imports", s).putLong("last", 0).apply()
    }

    fun setTasks(ctx: Context, on: Boolean) {
        tasksOn.value = on
        p(ctx).edit().putBoolean("tasks_on", on).putLong("last", 0).apply()
    }

    fun setExport(ctx: Context, id: String) {
        export.value = id
        p(ctx).edit().putString("export", id).putLong("last", 0).apply()
    }

    private fun say(ctx: Context, s: String) {
        status.value = s
        p(ctx).edit().putString("status", s).apply()
    }

    private fun request(): AuthorizationRequest {
        val b = AuthorizationRequest.builder().setRequestedScopes(SCOPES)
        Account.email()?.let { b.setAccount(GAccount(it, "com.google")) }
        return b.build()
    }

    /** Asks Google for calendar access. Returns the screen to show when the person still has to agree, else null. */
    suspend fun connect(ctx: Context): PendingIntent? {
        val r = Identity.getAuthorizationClient(ctx).authorize(request()).await()
        if (r.hasResolution()) return r.pendingIntent
        afterConnect(ctx)
        return null
    }

    /** After Google's consent screen: [data] is its result. */
    suspend fun finish(ctx: Context, data: Intent?): Boolean = try {
        Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(data)
        afterConnect(ctx)
        true
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        say(ctx, "החיבור לא הושלם: ${e.message}")
        false
    }

    private suspend fun afterConnect(ctx: Context) {
        p(ctx).edit().putBoolean("on", true).putLong("last", 0).apply()
        connected.value = true
        refreshCalendars(ctx)
        // A first choice that works for most: write to the main calendar.
        if (export.value.isBlank()) calendars.value.firstOrNull { it.primary && it.writable }?.let { setExport(ctx, it.id) }
        sync(ctx, force = true)
    }

    fun disconnect(ctx: Context) {
        p(ctx).edit().clear().apply()
        load(ctx)
    }

    /** A fresh access token without showing anything, or null when the person has to agree again. */
    private suspend fun token(ctx: Context): String? = try {
        val r = Identity.getAuthorizationClient(ctx).authorize(request()).await()
        if (r.hasResolution()) null else r.accessToken
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private class Http(val code: Int, val body: String)

    private suspend fun call(token: String, method: String, url: String, body: JSONObject? = null): Http = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            // HttpURLConnection has no PATCH: Google APIs accept POST with an override header.
            if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") } else c.requestMethod = method
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            Http(code, text)
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun errorOf(h: Http): String =
        try { JSONObject(h.body).getJSONObject("error").optString("message") } catch (_: Exception) { "" }.ifBlank { "HTTP ${h.code}" }

    suspend fun refreshCalendars(ctx: Context) {
        val t = token(ctx) ?: return
        val h = call(t, "GET", API + "users/me/calendarList?minAccessRole=reader&maxResults=100")
        if (h.code != 200) { say(ctx, "לא הצלחתי לקרוא את רשימת היומנים: ${errorOf(h)}"); return }
        val items = JSONObject(h.body).optJSONArray("items") ?: JSONArray()
        val list = (0 until items.length()).map { items.getJSONObject(it) }.map {
            Cal(it.getString("id"), it.optString("summaryOverride").ifBlank { it.optString("summary") },
                it.optString("accessRole") in setOf("owner", "writer"), it.optBoolean("primary"))
        }
        calendars.value = list
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("w", it.writable).put("p", it.primary)) }
        p(ctx).edit().putString("cals", a.toString()).apply()
    }

    // RFC 3339 needs the seconds (OffsetDateTime.toString drops ":00", and Google answers 400 Bad Request).
    private val RFC = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    private fun rfc(day: Long, min: Int): String =
        LocalDate.ofEpochDay(day).atStartOfDay(ZONE).plusMinutes(min.toLong()).format(RFC)

    private fun localTime(day: Long, min: Int): String =
        LocalDateTime.of(LocalDate.ofEpochDay(day), java.time.LocalTime.of(min / 60, min % 60)).toString().let { if (it.length == 16) "$it:00" else it }

    /** Every event of a calendar in the window (recurring events expanded), page by page. */
    private suspend fun events(token: String, cal: String, from: Long, to: Long, extra: String = ""): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var page = ""
        do {
            val url = API + "calendars/${enc(cal)}/events?singleEvents=true&maxResults=250" +
                "&timeMin=${enc(rfc(from, 0))}&timeMax=${enc(rfc(to + 1, 0))}$extra" + if (page.isNotEmpty()) "&pageToken=${enc(page)}" else ""
            val h = call(token, "GET", url)
            if (h.code != 200) {
                val name = calendars.value.firstOrNull { it.id == cal }?.name ?: cal
                throw Exception("היומן \"$name\": ${errorOf(h)}")
            }
            val o = JSONObject(h.body)
            o.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) out += a.getJSONObject(i) }
            page = o.optString("nextPageToken")
        } while (page.isNotEmpty() && out.size < 2000)
        return out
    }

    private fun mark(e: JSONObject, k: String) = e.optJSONObject("extendedProperties")?.optJSONObject("private")?.optString(k).orEmpty()

    private fun readIn(cal: String, e: JSONObject): CalIn? {
        if (e.optString("status") == "cancelled" || mark(e, "fh").isNotEmpty()) return null
        // All-day events (birthdays, trips) have no hours: the app's day has hours, so they are left in the calendar.
        val s = e.optJSONObject("start")?.optString("dateTime")?.takeIf { it.isNotBlank() } ?: return null
        val en = e.optJSONObject("end")?.optString("dateTime")?.takeIf { it.isNotBlank() } ?: s
        val a = OffsetDateTime.parse(s).atZoneSameInstant(ZONE)
        val b = OffsetDateTime.parse(en).atZoneSameInstant(ZONE)
        val day = a.toLocalDate().toEpochDay()
        val start = a.hour * 60 + a.minute
        val end = if (b.toLocalDate().toEpochDay() > day) 23 * 60 + 59 else b.hour * 60 + b.minute
        val updated = try { OffsetDateTime.parse(e.optString("updated")).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
        return CalIn(cal, e.getString("id"), e.optString("summary").ifBlank { "אירוע" }.take(80), day, start, maxOf(end, start + 5), e.optString("location").take(120), updated)
    }

    /** Syncs both ways when 10 minutes passed since the last time (or [force]). Safe to call often. */
    suspend fun sync(ctx: Context, force: Boolean = false) {
        load(ctx)
        if (!connected.value || Access.display(ctx)) return
        val pr = p(ctx)
        if (!force && System.currentTimeMillis() - pr.getLong("last", 0) < 10 * 60_000L) return
        lock.withLock {
            pr.edit().putLong("last", System.currentTimeMillis()).apply()
            val t = token(ctx) ?: run { say(ctx, "⚠ צריך לאשר שוב את הגישה ליומן (לחצו ״חיבור מחדש״)"); return }
            val me = Alerts.me(ctx)
            if (me == null) { say(ctx, "⚠ קודם בחרו מי אתם (הגדרות ← התראות ← ״מי אני״)"); return }
            val role = Role.of(ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("role", null))
            val parent = !Access.secure(ctx) || role.canEdit()
            val from = LocalDate.now(ZONE).toEpochDay()
            val to = from + CAL_DAYS
            try {
              // Never holds the lock for long: a stuck network call or write must not block the next sync.
              val done = kotlinx.coroutines.withTimeoutOrNull(3 * 60_000L) {
                val got = if (parent) imports.value.sumOf { importCal(ctx, t, it, me.name, from, to) } else 0
                val put = if (export.value.isNotBlank()) exportTo(ctx, t, export.value, me.name, parent, from, to) else -1
                val tasks = if (tasksOn.value) syncTasks(ctx, t, me.name, parent, from) else -1
                val time = java.time.LocalTime.now(ZONE).let { "%02d:%02d".format(it.hour, it.minute) }
                say(ctx, "✓ סונכרן ב-$time" + (if (parent && imports.value.isNotEmpty()) " · $got אירועים מהיומן" else "") +
                    (if (put >= 0) " · $put אירועים ביומן שלך" else "") + if (tasks >= 0) " · $tasks משימות" else "")
                updateWidgets(ctx)
                true
              }
              if (done == null) say(ctx, "⚠ הסנכרון לקח יותר מדי זמן. ננסה שוב בעוד כמה דקות")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                val offline = e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is java.net.ConnectException
                if (offline) pr.edit().putLong("last", 0).apply()
                say(ctx, if (offline) "⚠ אין אינטרנט כרגע. הסנכרון יחזור לבד כשיהיה חיבור" else "הסנכרון נכשל: ${e.message}")
            }
        }
    }

    /** A calendar into the family schedule. Returns how many of its events are in the window. */
    private suspend fun importCal(ctx: Context, token: String, cal: String, me: String, from: Long, to: Long): Int {
        val ins = events(token, cal, from, to).mapNotNull { readIn(cal, it) }
        val canWrite = calendars.value.firstOrNull { it.id == cal }?.writable == true
        return applyIns(ctx, cal, ins, me, from,
            removeThere = if (!canWrite) null else { e ->
                call(token, "DELETE", API + "calendars/${enc(cal)}/events/${enc(e.eventId)}").code in listOf(200, 204, 404, 410)
            },
            writeBack = if (!canWrite) null else { e, a, s ->
                val body = JSONObject().put("summary", a.name).put("location", a.place)
                    .put("start", JSONObject().put("dateTime", localTime(s.date, s.startMin)).put("timeZone", ZONE.id))
                    .put("end", JSONObject().put("dateTime", localTime(s.date, s.endMin)).put("timeZone", ZONE.id))
                call(token, "PATCH", API + "calendars/${enc(cal)}/events/${enc(e.eventId)}", body)
            })
    }

    /**
     * Brings events of one source (a calendar, or a task list's tasks with a time) into the schedule.
     * [removeThere] deletes one at the source when it was deleted in the app (null = the source cannot be changed:
     * it comes back); [writeBack] writes an app change back (null = the source wins).
     */
    private suspend fun applyIns(
        ctx: Context, src: String, ins: List<CalIn>, me: String, from: Long,
        removeThere: (suspend (CalIn) -> Boolean)?, writeBack: (suspend (CalIn, Activity, Session) -> Unit)?
    ): Int {
        val db = AppDb.get(ctx)
        val cal = src
        val members = db.members().everything()
        val names = members.map { it.name }
        val parents = members.filter { it.role == "parent" }.map { it.name.trim() }.toSet()
        val seenKey = "seen_" + calTag(cal)
        val seen = p(ctx).getStringSet(seenKey, emptySet()).orEmpty()
        val alive = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        for (e in ins) {
            val key = calKey(cal, e.eventId)
            val local = db.activities().byKey(key)
            val sess = db.sessions().forActivity(key)
            if (local == null && key in seen && removeThere != null && deletedInApp(ctx, key)) {
                // Deleted in the app (the family's database says so, not only this phone): delete it at the source too.
                if (removeThere(e)) continue
            }
            alive += key
            if (local == null) {
                val who = whoFromTitle(e.title, names, me.ifBlank { EVERYONE })
                val leg = if (whoList(who).all { it in parents }) NONE else ""
                val a = Activity(key = key, name = e.title, who = who, kind = FLEX, weekday = weekdayOf(e.day), startMin = e.startMin, endMin = e.endMin,
                    place = e.place, defDrop = leg, defPickup = leg, updatedAt = now)
                db.activities().insert(a); Sync.pushActivity(ctx, a)
                val s = Session(key = sessionKey(key, e.day), activityKey = key, date = e.day, startMin = e.startMin, endMin = e.endMin,
                    dropoff = leg, pickup = leg, updatedAt = now)
                db.sessions().insert(s); Sync.pushSession(ctx, s)
                continue
            }
            val s = sess.firstOrNull()
            val same = local.name == e.title && local.place == e.place && s != null && s.date == e.day && s.startMin == e.startMin && s.endMin == e.endMin
            if (same) continue
            val localAt = maxOf(local.updatedAt, s?.updatedAt ?: 0L)
            if (localAt > e.updated + 60_000L && writeBack != null && s != null) {
                // Changed in the app after the source: write the app's name, place and time back.
                writeBack(e, local, s)
                continue
            }
            // Changed in the calendar: the name, place and time follow it; who and the rides stay as set in the app.
            val a = local.copy(name = e.title, place = e.place, weekday = weekdayOf(e.day), startMin = e.startMin, endMin = e.endMin, updatedAt = now)
            db.activities().update(a); Sync.pushActivity(ctx, a)
            if (s == null || s.date != e.day) {
                s?.let { db.sessions().delete(it); Sync.pushSession(ctx, it.copy(updatedAt = now), deleted = true) }
                val n = Session(key = sessionKey(key, e.day), activityKey = key, date = e.day, startMin = e.startMin, endMin = e.endMin,
                    dropoff = s?.dropoff ?: local.defDrop, pickup = s?.pickup ?: local.defPickup, note = s?.note.orEmpty(), updatedAt = now)
                db.sessions().byKey(n.key)?.let { db.sessions().update(n.copy(id = it.id)) } ?: db.sessions().insert(n)
                Sync.pushSession(ctx, n)
            } else {
                val n = s.copy(startMin = e.startMin, endMin = e.endMin, updatedAt = now)
                db.sessions().update(n); Sync.pushSession(ctx, n)
            }
        }
        // Gone from the calendar (deleted or moved out of the window into the past is left alone): delete in the app.
        val tag = calTag(cal)
        for (a in db.activities().everything()) {
            if (calTagOf(a.key) != tag || a.key in alive) continue
            val ss = db.sessions().forActivity(a.key)
            if (ss.any { it.date < from }) continue
            ss.forEach { Sync.pushSession(ctx, it.copy(updatedAt = now), deleted = true) }
            db.sessions().deleteForActivity(a.key)
            db.activities().delete(a); Sync.pushActivity(ctx, a.copy(updatedAt = now), deleted = true)
        }
        p(ctx).edit().putStringSet(seenKey, alive).apply()
        return alive.size
    }

    /**
     * Dated tasks without a time → day items ([DAY]) on their date. The title follows Google; deleted in the app →
     * completed in Google; completed or deleted in Google → deleted in the app (days already past are left alone).
     */
    private suspend fun applyDays(ctx: Context, src: String, ins: List<CalIn>, me: String, today: Long, removeThere: suspend (CalIn) -> Boolean): Int {
        val db = AppDb.get(ctx)
        val names = db.members().everything().map { it.name }
        val seenKey = "seen_" + calTag(src)
        val seen = p(ctx).getStringSet(seenKey, emptySet()).orEmpty()
        val alive = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        for (e in ins) {
            val key = calKey(src, e.eventId)
            val local = db.activities().byKey(key)
            if (local == null && key in seen && deletedInApp(ctx, key) && removeThere(e)) continue
            alive += key
            val d = e.day.toInt()
            if (local == null) {
                val a = Activity(key = key, name = e.title, who = whoFromTitle(e.title, names, me.ifBlank { EVERYONE }), kind = DAY,
                    startMin = d, endMin = d, defDrop = NONE, defPickup = NONE, updatedAt = now)
                db.activities().insert(a); Sync.pushActivity(ctx, a)
            } else if (local.name != e.title || local.startMin != d) {
                val a = local.copy(name = e.title, startMin = d, endMin = d, updatedAt = now)
                db.activities().update(a); Sync.pushActivity(ctx, a)
            }
        }
        val tag = calTag(src)
        for (a in db.activities().everything()) {
            if (calTagOf(a.key) != tag || a.key in alive || a.endMin < today) continue
            db.activities().delete(a); Sync.pushActivity(ctx, a.copy(updatedAt = now), deleted = true)
        }
        p(ctx).edit().putStringSet(seenKey, alive).apply()
        return alive.size
    }

    private fun dayOfDue(due: String): Long? = try { LocalDate.parse(due.take(10)).toEpochDay() } catch (_: Exception) { null }

    /**
     * Google Tasks both ways. A task with a time in its title and a date ("זום לרון ב-17") becomes a schedule event of
     * that day (parents; Google gives other apps no time, only the date). Any other task becomes a family task in the
     * chat (assigned by the names in its title, else to this person), due at the end of its date. Ticking it done on
     * either side ticks the other. The app's open tasks for this person are added to their Google Tasks.
     * Returns how many tasks are linked.
     */
    private suspend fun syncTasks(ctx: Context, token: String, me: String, parent: Boolean, from: Long): Int {
        val fam = Sync.familyRef(ctx) ?: return 0
        val db = AppDb.get(ctx)
        val names = db.members().everything().map { it.name }
        val pr = p(ctx)
        val first = !pr.getBoolean("tasks_once", false)
        val lh = call(token, "GET", TASKS + "users/@me/lists?maxResults=100")
        if (lh.code != 200) throw Exception("משימות: ${errorOf(lh)}")
        val lists = JSONObject(lh.body).optJSONArray("items")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        // The app's tasks that this phone put into Google Tasks: chat id → "list|task".
        val out = try { JSONObject(pr.getString("tasks_out", "{}")!!) } catch (_: Exception) { JSONObject() }
        val googleDone = mutableMapOf<String, Boolean>() // chat id → completed in Google
        val cleaned = pr.getStringSet("gt_cleaned", emptySet()).orEmpty().toMutableSet()
        // Not "completedMin": Google then leaves out every task that is not done. Old done ones are skipped here.
        val since = System.currentTimeMillis() - 7 * 86_400_000L
        var linked = 0
        for (l in lists) {
            val list = l.getString("id")
            val items = mutableListOf<JSONObject>()
            var page = ""
            do {
                val h = call(token, "GET", TASKS + "lists/${enc(list)}/tasks?maxResults=100&showCompleted=true&showHidden=true" +
                    if (page.isNotEmpty()) "&pageToken=${enc(page)}" else "")
                if (h.code != 200) throw Exception("משימות: ${errorOf(h)}")
                val o = JSONObject(h.body)
                o.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) items += a.getJSONObject(i) }
                page = o.optString("nextPageToken")
            } while (page.isNotEmpty() && items.size < 500)
            val timed = mutableListOf<CalIn>()
            val dated = mutableListOf<CalIn>()
            for (t in items) {
                if (t.optBoolean("deleted")) continue
                val done = t.optString("status") == "completed"
                val doneAt = try { OffsetDateTime.parse(t.optString("completed")).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
                if (done && doneAt in 1 until since) continue
                val notes = t.optString("notes")
                // One of the app's own tasks: only its done mark is read.
                if (notes.startsWith("fh:")) { googleDone[notes.removePrefix("fh:").trim().substringBefore('\n')] = done; continue }
                val title = t.optString("title").trim()
                if (title.isBlank()) continue
                val day = dayOfDue(t.optString("due"))
                val updated = try { OffsetDateTime.parse(t.optString("updated")).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
                val time = taskTime(title)
                if (parent && day != null) {
                    // A task with a date is something that happens on that day (a test, a party): an event, not a chore.
                    // With a time in its title it gets that hour; otherwise it is a day item without hours.
                    if (!done && day >= from) {
                        if (time != null) timed += CalIn("tasks:$list", t.getString("id"), time.second.take(80), day, time.first, minOf(time.first + 60, 23 * 60 + 59), "", updated)
                        else dated += CalIn("taskday:$list", t.getString("id"), title.take(80), day, 0, 0, "", updated)
                    }
                    // An earlier version put dated tasks in the chat: take that copy away once.
                    val old = taskDocId(list, t.getString("id"))
                    if (old !in cleaned) {
                        // Not awaited: without internet a write waits for the network forever (and held the sync).
                        try { fam.collection("chat").document(old).delete() } catch (_: Exception) { }
                        cleaned += old
                    }
                    continue
                }
                // A dated task whose day has passed is old news: not brought into the chat.
                if (!done && day != null && day < from) continue
                val ref = fam.collection("chat").document(taskDocId(list, t.getString("id")))
                val snap = try { ref.get().await() } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
                if (!snap.exists()) {
                    if (done) continue
                    val who = whoList(whoFromTitle(title, names, me.ifBlank { EVERYONE }))
                    val due = day?.let { LocalDate.ofEpochDay(it).atTime(23, 59).atZone(ZONE).toInstant().toEpochMilli() } ?: 0L
                    val text = title + t.optString("notes").trim().takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                    ref.set(hashMapOf(
                        "text" to text.take(1000), "from" to Sync.deviceName(ctx), "at" to System.currentTimeMillis(), "kind" to "task",
                        "to" to who, "acks" to emptyMap<String, String>(), "claimedBy" to "", "doneBy" to "", "dueAt" to due,
                        "fromUid" to (Account.user()?.uid ?: ""), "gtask" to "$list|${t.getString("id")}"
                    )).let { w -> kotlinx.coroutines.withTimeoutOrNull(15_000) { w.await() } } ?: continue
                    // A new task is announced like one written in the app (not the ones already there the first time).
                    if (!first) try { Push.deliver(ctx, ref.id) } catch (_: Exception) { }
                    linked++
                    continue
                }
                linked++
                val appDone = snap.getString("doneBy").orEmpty().isNotBlank()
                if (done && !appDone) FamilyChat.done(ctx, ref.id)
                else if (!done && appDone) call(token, "PATCH", TASKS + "lists/${enc(list)}/tasks/${enc(t.getString("id"))}", JSONObject().put("status", "completed"))
            }
            if (parent) applyIns(ctx, "tasks:$list", timed, me, from,
                // Deleted in the app: ticked done in Google Tasks (its time cannot be written there, so no write back).
                removeThere = { e ->
                    call(token, "PATCH", TASKS + "lists/${enc(list)}/tasks/${enc(e.eventId)}", JSONObject().put("status", "completed")).code in 200..299
                }, writeBack = null).also { linked += it }
            if (parent) applyDays(ctx, "taskday:$list", dated, me, from) { e ->
                call(token, "PATCH", TASKS + "lists/${enc(list)}/tasks/${enc(e.eventId)}", JSONObject().put("status", "completed")).code in 200..299
            }.also { linked += it }
        }
        // The app's open tasks for this person go to their Google Tasks; done on one side = done on the other.
        val appTasks = try {
            fam.collection("chat").whereEqualTo("kind", "task").limit(200).get().await().documents
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val weekAgo = System.currentTimeMillis() - 7 * 86_400_000L
        for (d in appTasks) {
            if (d.id.startsWith("gt_") || d.getString("gtask") != null) continue
            val doneBy = d.getString("doneBy").orEmpty()
            val claimed = d.getString("claimedBy").orEmpty()
            @Suppress("UNCHECKED_CAST") val to = (d.get("to") as? List<String>).orEmpty()
            val mine = claimed.trim().equals(me.trim(), true) || (claimed.isBlank() && to.any { it.trim().equals(me.trim(), true) })
            val link = out.optString(d.id)
            if (link.isNotEmpty()) {
                val (list, task) = link.split('|').let { it[0] to it.getOrElse(1) { "" } }
                val gd = googleDone[d.id]
                when {
                    gd == null -> out.remove(d.id) // deleted in Google Tasks
                    gd && doneBy.isBlank() -> FamilyChat.done(ctx, d.id)
                    !gd && doneBy.isNotBlank() -> call(token, "PATCH", TASKS + "lists/${enc(list)}/tasks/${enc(task)}", JSONObject().put("status", "completed"))
                }
                linked++
                continue
            }
            if (!mine || doneBy.isNotBlank() || (d.getLong("at") ?: 0L) < weekAgo) continue
            val body = JSONObject().put("title", d.getString("text").orEmpty().lineSequence().first().take(200)).put("notes", "fh:${d.id}")
            (d.getLong("dueAt") ?: 0L).takeIf { it > 0 }?.let {
                body.put("due", java.time.Instant.ofEpochMilli(it).atZone(ZONE).toLocalDate().toString() + "T00:00:00.000Z")
            }
            val h = call(token, "POST", TASKS + "lists/%40default/tasks", body)
            if (h.code in 200..299) { out.put(d.id, "@default|" + JSONObject(h.body).getString("id")); linked++ }
        }
        pr.edit().putString("tasks_out", out.toString()).putBoolean("tasks_once", true).putStringSet("gt_cleaned", cleaned).apply()
        return linked
    }

    /** True only when the family's database holds this activity as deleted (a phone that lost its data is not a delete). */
    private suspend fun deletedInApp(ctx: Context, key: String): Boolean = try {
        Sync.familyRef(ctx)?.collection("activities")?.document(key)?.get()?.await()?.getBoolean("deleted") == true
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }

    /** The family's events that concern [me] into their calendar. Returns how many are there. */
    private suspend fun exportTo(ctx: Context, token: String, cal: String, me: String, parent: Boolean, from: Long, to: Long): Int {
        val db = AppDb.get(ctx)
        val children = db.members().everything().filter { it.role == "child" }.map { it.name }
        val mine = imports.value.map { calTag(it) }.toSet() + calTag(cal)
        val byMe = il.family.hub.sched.calTag(Account.user()?.uid ?: me)
        val want = occurrences(db.activities().everything(), db.sessions().everything(), from, to)
            .filter { calRelevant(it, me, parent, children) && calTagOf(it.activity.key) !in mine }
            .map { calOut(it) }.associateBy { it.id }
        val have = events(token, cal, from, to, "&showDeleted=true&privateExtendedProperty=${enc("fh=1")}").associateBy { it.getString("id") }
        var errors = 0
        var firstError = ""
        for ((id, o) in want) {
            val ex = have[id]
            // "r"=0: written without Google's own reminders (the app already reminds; two alerts per event annoyed).
            if (ex != null && ex.optString("status") != "cancelled" && mark(ex, "h") == o.hash && mark(ex, "r") == "0") continue
            val by = ex?.let { mark(it, "by") }?.takeIf { it.isNotBlank() } ?: byMe
            val body = JSONObject().put("id", id).put("summary", o.title).put("location", o.place).put("description", o.text)
                .put("status", "confirmed")
                .put("start", JSONObject().put("dateTime", localTime(o.day, o.startMin)).put("timeZone", ZONE.id))
                .put("end", JSONObject().put("dateTime", localTime(o.day, o.endMin)).put("timeZone", ZONE.id))
                .put("reminders", JSONObject().put("useDefault", false).put("overrides", org.json.JSONArray()))
                .put("extendedProperties", JSONObject().put("private", JSONObject().put("fh", "1").put("h", o.hash).put("by", by).put("r", "0")))
            var h = if (ex == null) call(token, "POST", API + "calendars/${enc(cal)}/events", body) else null
            if (h == null || h.code == 409) h = call(token, "PUT", API + "calendars/${enc(cal)}/events/${enc(id)}", body)
            if (h.code !in 200..299) { errors++; if (firstError.isEmpty()) firstError = errorOf(h) }
        }
        // An event the app wrote that no longer concerns this person (deleted, cancelled or moved): only its writer removes it.
        for ((id, ex) in have) {
            if (id in want || ex.optString("status") == "cancelled" || mark(ex, "by") != byMe) continue
            call(token, "DELETE", API + "calendars/${enc(cal)}/events/${enc(id)}")
        }
        if (errors > 0) throw Exception("$errors אירועים לא נכתבו ליומן ($firstError)")
        return want.size
    }
}
