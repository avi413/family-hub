package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import il.family.hub.data.Activity
import il.family.hub.data.AppDb
import il.family.hub.data.Member
import il.family.hub.data.Session
import il.family.hub.sched.FIXED
import il.family.hub.sched.FLEX
import il.family.hub.sched.SCHOOL
import java.util.UUID

/** Activity and session changes: local database first, then the family. Call from a background dispatcher. */
object ScheduleActions {
    suspend fun saveActivity(ctx: Context, a: Activity): Activity {
        val dao = AppDb.get(ctx).activities()
        val existing = dao.byKey(a.key)
        val upd = a.copy(id = existing?.id ?: 0, updatedAt = System.currentTimeMillis(), owner = Sync.deviceName(ctx))
        if (existing == null) dao.insert(upd) else dao.update(upd)
        Sync.pushActivity(ctx, upd)
        updateWidgets(ctx)
        return upd
    }

    suspend fun addMember(ctx: Context, name: String, role: String): Member {
        val m = Member(key = UUID.randomUUID().toString(), name = name.trim(), role = role, updatedAt = System.currentTimeMillis())
        AppDb.get(ctx).members().insert(m)
        Sync.pushMember(ctx, m)
        return m
    }

    /** The member with this name, added when there is none yet. */
    suspend fun ensureMember(ctx: Context, name: String, role: String): Member =
        AppDb.get(ctx).members().everything().firstOrNull { it.name.trim().equals(name.trim(), true) } ?: addMember(ctx, name, role)

    suspend fun deleteMember(ctx: Context, m: Member) {
        Sync.pushMember(ctx, m.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).members().delete(m)
    }

    /** One lesson per selected weekday. */
    suspend fun addLessons(ctx: Context, who: String, subject: String, days: Set<Int>, start: Int, end: Int, room: String, note: String) {
        days.sorted().forEach { d ->
            saveActivity(
                ctx,
                Activity(
                    key = UUID.randomUUID().toString(), name = subject.trim(), who = who.trim(), kind = SCHOOL,
                    weekday = d, startMin = start, endMin = end, place = room.trim(), note = note.trim()
                )
            )
        }
    }

    suspend fun saveSession(ctx: Context, s: Session) {
        val dao = AppDb.get(ctx).sessions()
        val existing = dao.byKey(s.key)
        val upd = s.copy(id = existing?.id ?: 0, updatedAt = System.currentTimeMillis())
        if (existing == null) dao.insert(upd) else dao.update(upd)
        Sync.pushSession(ctx, upd)
        updateWidgets(ctx)
    }

    suspend fun deleteSession(ctx: Context, s: Session) {
        Sync.pushSession(ctx, s.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).sessions().delete(s)
        updateWidgets(ctx)
    }

    suspend fun deleteActivity(ctx: Context, a: Activity) {
        val db = AppDb.get(ctx)
        db.sessions().forActivity(a.key).forEach { Sync.pushSession(ctx, it.copy(updatedAt = System.currentTimeMillis()), deleted = true) }
        db.sessions().deleteForActivity(a.key)
        Sync.pushActivity(ctx, a.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        db.activities().delete(a)
        updateWidgets(ctx)
    }

    /**
     * New fixed activity, or a new session of a flexible one. A flexible activity with the same name and person
     * is reused so that every occurrence lands under one activity.
     */
    suspend fun addNew(
        ctx: Context, name: String, who: String, kind: Int, weekday: Int, start: Int, end: Int,
        place: String, drop: String, pickup: String, date: Long, walk: Boolean = false, note: String = ""
    ) {
        val db = AppDb.get(ctx)
        val match = if (kind == FLEX) {
            db.activities().everything().firstOrNull {
                it.kind == FLEX && it.name.trim().equals(name.trim(), true) && it.who.trim().equals(who.trim(), true)
            }
        } else null
        val base = match ?: Activity(
            key = UUID.randomUUID().toString(), name = name.trim(), who = who.trim(), kind = kind, weekday = weekday,
            startMin = start, endMin = end, place = place.trim(), defDrop = drop, defPickup = pickup, walk = walk,
            note = if (kind == FLEX) "" else note.trim() // a one-time event keeps it on its own day (the session)
        )
        // Flexible activities remember the latest times and transport as defaults for the next session.
        val act = saveActivity(
            ctx,
            if (match != null) base.copy(startMin = start, endMin = end, defDrop = drop, defPickup = pickup, walk = walk) else base
        )
        if (kind == FLEX) {
            saveSession(
                ctx,
                Session(
                    key = UUID.randomUUID().toString(), activityKey = act.key, date = date,
                    startMin = start, endMin = end, dropoff = drop, pickup = pickup, note = note.trim()
                )
            )
        }
    }
}
