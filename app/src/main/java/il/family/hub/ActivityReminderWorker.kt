package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import il.family.hub.data.AppDb
import il.family.hub.sched.ALONE
import il.family.hub.sched.buildDay
import il.family.hub.sched.dayPlan
import il.family.hub.sched.schoolGear
import il.family.hub.sched.tips
import il.family.hub.sched.choreOccurrences
import il.family.hub.sched.nextBirthday
import il.family.hub.sched.turning
import il.family.hub.sched.NONE
import il.family.hub.sched.SCHOOL
import il.family.hub.sched.hm
import il.family.hub.sched.occurrences
import il.family.hub.sched.weekdayOf
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Runs about every 15 minutes: reminders shortly before activities (the offsets chosen in settings, each one a
 * notification) and the evening note about tomorrow's school equipment. Only what concerns the person using this phone.
 */
class ActivityReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        // The family TV shows every reminder the admin has set, for the whole family, over whatever is on the screen.
        val tv = Access.display(c)
        try { WeatherRepo.refresh(c) } catch (_: Exception) { }
        try { Places.pullIfOld(c) } catch (_: Exception) { }
        if (!tv) try { GCal.sync(c) } catch (e: Exception) { Health.error(c, "calendar", e) }
        try { Health.publish(c) } catch (_: Exception) { }
        if (tv) {
            if (!TvOverlay.allowed(c)) return Result.success()
            try { Alerts.pullShared(c) } catch (_: Exception) { }
            try { TvOverlay.rideCheck(c) } catch (_: Exception) { }
        }
        fun say(id: Int, title: String, text: String) {
            if (tv) TvOverlay.show(c, "🔔", title, text, TvOverlay.TEAL, 4_000) else Notifier.show(c, id, title, text)
        }
        val db = AppDb.get(c)
        val me = if (tv) null else Alerts.me(c)
        val prefs = c.getSharedPreferences("hub", Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone).toEpochDay()
        val acts = db.activities().everything()
        val sess = db.sessions().everything()

        val offsets = Alerts.offsets(c)
        if (Alerts.activityOn(c) && offsets.isNotEmpty()) {
            // Events from this phone's own Google calendars: Google reminds of them already, so no second alert.
            val fromMyCalendar = if (tv) emptySet() else GCal.ownTags(c)
            for (o in occurrences(acts, sess, today, today + 1)) {
                if (o.cancelled || !involves(o, me?.name, me?.role)) continue
                if (il.family.hub.sched.calTagOf(o.activity.key) in fromMyCalendar) continue
                val startMs = LocalDate.ofEpochDay(o.date).atStartOfDay(zone).toInstant().toEpochMilli() + o.startMin * 60_000L
                if (now > startMs + 5 * 60_000L) continue
                val due = offsets.filter { now >= startMs - it * 60_000L && !prefs.getBoolean("rm_${o.key}_$it", false) }
                if (due.isEmpty()) continue
                val ed = prefs.edit()
                due.forEach { ed.putBoolean("rm_${o.key}_$it", true) }
                ed.apply()

                val mins = ((startMs - now) / 60_000L).toInt()
                val whenText = when {
                    mins <= 1 -> "מתחיל עכשיו"
                    mins < 60 -> "בעוד $mins דקות"
                    mins % 60 == 0 -> if (mins == 60) "בעוד שעה" else "בעוד ${mins / 60} שעות"
                    else -> "בעוד ${mins / 60} ש' ו-${mins % 60} ד'"
                }
                val parts = buildList {
                    when (o.dropoff) {
                        "", NONE -> {}
                        ALONE -> add("מגיע/ה לבד")
                        else -> add("מביא: ${o.dropoff}")
                    }
                    when (o.pickup) {
                        "" -> add("⚠ אין מי שאוסף")
                        NONE -> {}
                        ALONE -> add("חוזר/ת לבד")
                        else -> add("אוסף: ${o.pickup} ב-${hm(o.endMin)}")
                    }
                    if (o.activity.place.isNotBlank()) add(o.activity.place)
                }
                say(40_000 + (o.key.hashCode() and 0xFFFF),
                    "${o.activity.name} · ${o.activity.who} $whenText",
                    parts.joinToString(" · ").ifBlank { "${hm(o.startMin)}-${hm(o.endMin)}" }
                )
            }
        }

        val todayLessons = acts.filter { it.kind == SCHOOL && it.weekday == weekdayOf(today) && il.family.hub.sched.offOn(today, it.who, "school", acts) == null }
        if (todayLessons.isNotEmpty() && (Alerts.schoolFirstOn(c) || Alerts.schoolLastOn(c) || (!tv && Alerts.schoolEachOn(c)))) {
            val dayStart = LocalDate.ofEpochDay(today).atStartOfDay(zone).toInstant().toEpochMilli()
            val isParent = me == null || me.role == "parent"
            for ((who, ls) in todayLessons.groupBy { it.who.trim() }) {
                if (who.isBlank()) continue
                if (!isParent && !who.equals(me?.name?.trim(), true)) continue
                val sorted = ls.sortedBy { it.startMin }
                val first = sorted.first()
                val last = sorted.last()
                val dayEnd = sorted.maxOf { it.endMin }
                val gear = sorted.filter { it.note.isNotBlank() }.joinToString(", ") { it.note }
                if (Alerts.schoolFirstOn(c)) {
                    val startMs = dayStart + first.startMin * 60_000L
                    if (now <= startMs + 5 * 60_000L) for (off in Alerts.schoolFirstOffsets(c)) {
                        val k = "sf_${who}_${today}_$off"
                        if (now < startMs - off * 60_000L || prefs.getBoolean(k, false)) continue
                        prefs.edit().putBoolean(k, true).apply()
                        val mins = ((startMs - now) / 60_000L).toInt()
                        val parts = buildList {
                            add("שיעור ראשון: ${first.name} ב-${hm(first.startMin)}" + if (first.place.isNotBlank()) " (${first.place})" else "")
                            add("מסיים ב-${hm(dayEnd)}")
                            if (gear.isNotBlank()) add("🎒 $gear")
                        }
                        say(80_000 + (("f$who").hashCode() and 0xFFFF), "🏫 $who: בית הספר ${inText(mins)}", parts.joinToString(" · "))
                    }
                }
                // Every lesson in between, only on a phone that asked for it (the first and last have their own alerts).
                if (!tv && Alerts.schoolEachOn(c)) {
                    val before = Alerts.schoolEachMin(c)
                    for (l in sorted.drop(1).dropLast(1)) {
                        val startMs = dayStart + l.startMin * 60_000L
                        val k = "se_${who}_${today}_${l.startMin}"
                        if (now < startMs - before * 60_000L || now > startMs + 3 * 60_000L || prefs.getBoolean(k, false)) continue
                        prefs.edit().putBoolean(k, true).apply()
                        val mins = ((startMs - now) / 60_000L).toInt()
                        say(70_000 + (("e$who").hashCode() and 0xFFFF), "📚 $who: ${l.name} ${inText(mins)}",
                            "${hm(l.startMin)}-${hm(l.endMin)}" + (if (l.place.isNotBlank()) " · ${l.place}" else "") + if (l.note.isNotBlank()) " · 🎒 ${l.note}" else "")
                    }
                }
                if (Alerts.schoolLastOn(c) && sorted.size > 1 && (isParent || Alerts.schoolLastKids(c))) {
                    val startMs = dayStart + last.startMin * 60_000L
                    if (now <= startMs + 5 * 60_000L) for (off in Alerts.schoolLastOffsets(c)) {
                        val k = "sl_${who}_${today}_$off"
                        if (now < startMs - off * 60_000L || prefs.getBoolean(k, false)) continue
                        prefs.edit().putBoolean(k, true).apply()
                        val mins = ((startMs - now) / 60_000L).toInt()
                        say(90_000 + (("l$who").hashCode() and 0xFFFF), "🏁 $who: השיעור האחרון ${inText(mins)}",
                            "${last.name} ${hm(last.startMin)}-${hm(last.endMin)} · היום מסתיים ב-${hm(dayEnd)}"
                        )
                    }
                }
            }
        }

        if (Alerts.equipOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val k = "eq_$today"
            if (nowMin >= Alerts.equipMin(c) && !prefs.getBoolean(k, false)) {
                prefs.edit().putBoolean(k, true).apply()
                val tomorrow = weekdayOf(today + 1)
                val lines = acts
                    .filter { it.kind == SCHOOL && it.weekday == tomorrow && it.note.isNotBlank() && il.family.hub.sched.offOn(today + 1, it.who, "school", acts) == null }
                    .filter { me == null || me.role == "parent" || it.who.trim().equals(me.name.trim(), true) }
                    .groupBy { it.who }
                    .map { (who, l) -> "$who: " + l.sortedBy { it.startMin }.joinToString(", ") { "${it.name} - ${it.note}" } }
                if (lines.isNotEmpty()) say(50_000, "ציוד לבית הספר מחר", lines.joinToString("\n"))
            }
        }
        if (Alerts.choresOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val chores = db.chores().everything()
            val items = db.choreItems().everything()
            for (o in choreOccurrences(chores, items, today, today)) {
                if (o.done || nowMin < o.chore.timeMin) continue
                val mine = me == null || o.assignee.trim().equals(me.name.trim(), true) ||
                    (o.assignee.isBlank() && me.role == "parent")
                val k = "cr_${o.key}"
                if (!mine || prefs.getBoolean(k, false)) continue
                prefs.edit().putBoolean(k, true).apply()
                say(60_000 + (o.key.hashCode() and 0xFFFF), "משימה: ${o.chore.name}",
                    if (o.assignee.isBlank()) "⚠ אף אחד לא שויך" else "של ${o.assignee}"
                )
            }
        }

        // One-time tasks: when one is due (to whoever has it), once in the evening if it is late, and to everyone when
        // nobody took an open one for two hours. Each at most once, so tasks never nag.
        if (!tv && Alerts.choresOn(c)) try {
            val myName = Sync.deviceName(c)
            val hour = LocalTime.now(zone).hour
            for (t in FamilyChat.refreshTasks(c).filter { it.kind == "task" && !it.done }) {
                val id = 61_000 + (t.id.hashCode() and 0xFFFF)
                fun once(k: String, block: () -> Unit) { if (!prefs.getBoolean(k, false)) { prefs.edit().putBoolean(k, true).apply(); block() } }
                if (t.mine(myName) && t.dueAt in 1..now && now - t.dueAt < 3 * 3_600_000L)
                    once("td_${t.id}") { Notifier.show(c, id, "📌 הגיע הזמן: ${t.text}", "מ${t.from}. לסמן בוצע במסך המשימות", openTab = 12) }
                if (t.mine(myName) && t.dueAt in 1..now && hour in 19..21)
                    once("tl_${t.id}_$today") { Notifier.show(c, id, "📌 עוד לא בוצע: ${t.text}", "היה צריך עד ${timeOf(t.dueAt)}", openTab = 12) }
                if (t.open && now - t.at in 2 * 3_600_000L..24 * 3_600_000L && !t.from.trim().equals(myName.trim(), true))
                    once("to_${t.id}") { Notifier.show(c, id, "✋ מישהו לוקח? ${t.text}", "מחכה כבר שעתיים. מ${t.from}", openTab = 12) }
            }
        } catch (_: Exception) { }

        if (Alerts.birthdaysOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            if (nowMin >= 9 * 60) {
                val offs = Alerts.bdOffsets(c)
                for (b in db.birthdays().everything()) {
                    val next = nextBirthday(b.month, b.day, today)
                    val left = (next - today).toInt()
                    if (left !in offs) continue
                    val k = "bd_${b.key}_${next}_$left"
                    if (prefs.getBoolean(k, false)) continue
                    prefs.edit().putBoolean(k, true).apply()
                    val whenText = when (left) { 0 -> "היום"; 1 -> "מחר"; else -> "בעוד $left ימים" }
                    val age = turning(b.year, next)?.let { " · גיל $it" } ?: ""
                    say(70_000 + (b.key.hashCode() and 0xFFFF), "🎂 יום הולדת ל${b.name}", whenText + age)
                }
            }
        }
        // The AI morning summary (admin's phone, once a day, when turned on).
        if (!tv) try { Brief.generate(c) } catch (_: Exception) { }
        // Emergency standby (when the family turned it on).
        if (!tv) try { Sos.prepare(c); Sos.ensureStandby(c, bg = true); Sos.autoCheck(c, bg = true) } catch (_: Exception) { }
        // Reminders near delivery pickup points (only on phones that turned them on).
        if (!tv) try { Nearby.sync(c) } catch (_: Exception) { }
        // The week AI agents read through the family's connector (parents' phones, only when it changed).
        if (!tv) try { AgentWeek.publish(c) } catch (_: Exception) { }
        // Time to leave: to the driver, from home, with the traffic expected at that hour.
        if (!tv && me != null && me.role == "parent" && Alerts.leaveOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val board = buildDay(today, acts, sess, db.members().everything().map { it.name to it.role }, Places.book.value.school)
            // Everything I drive to: the children's rides and my own activities, also straight from the place before.
            val plan = dayPlan(board, me.name, true, gear = schoolGear(today, acts), known = { Places.book.value.find(it) != null })
            try { Routes.refresh(c, today, board.rides, nowMin, plan) } catch (_: Exception) { }
            for (r in plan.filter { it.goes }) {
                val l = Routes.leaves.value[Routes.id(today, r)] ?: continue
                if (nowMin !in (l.leaveMin - 20)..(l.leaveMin + 5)) continue
                val k = "lv_${today}_${r.key}"
                if (prefs.getBoolean(k, false)) continue
                prefs.edit().putBoolean(k, true).apply()
                val wet = WeatherRepo.wx.value?.hourAt(today, r.start)?.takeIf { it.rain >= 50 }?.let { " · ☔ צפוי גשם" }.orEmpty()
                Notifier.show(
                    c, 90_000 + (r.key.hashCode() and 0xFFFF), "🚗 לצאת ב-${hm(l.leaveMin)}",
                    "${r.title} (${hm(r.start)}) · ${l.travelMin} דק׳ נסיעה " + (if (r.from.isBlank()) "מהבית" else "מ${r.from}") +
                        (if (l.delayMin >= 5) ", כולל ${l.delayMin} עומס" else "") + wet + (if (r.bring.isNotBlank()) " · לקחת: ${r.bring}" else "")
                )
            }
        }
        // Weather: one morning message, only when it changes what the family does.
        if (Alerts.wxOn(c)) {
            val nowMin = LocalTime.now(zone).let { it.hour * 60 + it.minute }
            val k = "wx_sent_$today"
            val w = WeatherRepo.wx.value
            if (w != null && nowMin in (6 * 60 + 30)..(9 * 60) && !prefs.getBoolean(k, false)) {
                val members = db.members().everything().map { it.name to it.role }
                val t = tips(buildDay(today, acts, sess, members, Places.book.value.school), w, nowMin).filter { it.key !in WeatherRepo.hidden.value }
                if (t.isNotEmpty()) {
                    prefs.edit().putBoolean(k, true).apply()
                    if (tv) TvOverlay.show(c, t[0].icon, "מזג האוויר היום", t.take(2).joinToString("\n") { it.text }, TvOverlay.TEAL, 4_000)
                    else Notifier.show(c, 80_000, "${t[0].icon} מזג האוויר היום", t.take(2).joinToString("\n") { "${it.text} (${it.why})" })
                }
            }
        }
        // The widget's "who is where now" changes with the clock.
        try { updateWidgets(c) } catch (_: Exception) { }
        return Result.success()
    }
}

private fun inText(mins: Int): String = when {
    mins <= 1 -> "מתחיל עכשיו"
    mins < 60 -> "בעוד $mins דקות"
    mins % 60 == 0 -> if (mins == 60) "בעוד שעה" else "בעוד ${mins / 60} שעות"
    else -> "בעוד ${mins / 60} ש' ו-${mins % 60} ד'"
}
