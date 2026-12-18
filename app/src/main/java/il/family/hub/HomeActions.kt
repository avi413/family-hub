package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import il.family.hub.data.AppDb
import il.family.hub.data.Birthday
import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import il.family.hub.sched.ChoreOcc
import java.util.UUID

/** Chores and birthdays: local database first, then the family. Call from a background dispatcher. */
object HomeActions {
    suspend fun saveChore(ctx: Context, c: Chore): Chore {
        val dao = AppDb.get(ctx).chores()
        val existing = dao.byKey(c.key)
        val upd = c.copy(id = existing?.id ?: 0, updatedAt = System.currentTimeMillis())
        if (existing == null) dao.insert(upd) else dao.update(upd)
        Sync.pushChore(ctx, upd)
        FamilyWidget().updateAll(ctx)
        return upd
    }

    suspend fun deleteChore(ctx: Context, c: Chore) {
        val db = AppDb.get(ctx)
        val now = System.currentTimeMillis()
        db.choreItems().forChore(c.key).forEach { Sync.pushChoreItem(ctx, it.copy(updatedAt = now), deleted = true) }
        db.choreItems().deleteForChore(c.key)
        Sync.pushChore(ctx, c.copy(updatedAt = now), deleted = true)
        db.chores().delete(c)
        FamilyWidget().updateAll(ctx)
    }

    suspend fun saveItem(ctx: Context, i: ChoreItem) {
        val dao = AppDb.get(ctx).choreItems()
        val existing = dao.byKey(i.key)
        val upd = i.copy(id = existing?.id ?: 0, updatedAt = System.currentTimeMillis())
        if (existing == null) dao.insert(upd) else dao.update(upd)
        Sync.pushChoreItem(ctx, upd)
        FamilyWidget().updateAll(ctx)
    }

    suspend fun deleteItem(ctx: Context, i: ChoreItem) {
        Sync.pushChoreItem(ctx, i.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).choreItems().delete(i)
        FamilyWidget().updateAll(ctx)
    }

    /** Ticks a chore on or off for that day (fixed chores get an item the first time). */
    suspend fun toggleDone(ctx: Context, o: ChoreOcc) {
        val who = Alerts.me(ctx)?.name ?: Sync.deviceName(ctx)
        val base = o.item ?: ChoreItem(key = o.key, choreKey = o.chore.key, date = o.date, assignee = o.assignee)
        saveItem(ctx, base.copy(done = !o.done, doneBy = if (o.done) "" else who))
    }

    /** New fixed chore (days > 0), or a one-off occurrence of a variable chore (reusing a chore with the same name). */
    suspend fun addChore(ctx: Context, name: String, days: Int, timeMin: Int, assignee: String, date: Long) {
        val db = AppDb.get(ctx)
        if (days != 0) {
            saveChore(ctx, Chore(key = UUID.randomUUID().toString(), name = name.trim(), assignee = assignee, days = days, timeMin = timeMin))
            return
        }
        val match = db.chores().everything().firstOrNull { it.days == 0 && it.name.trim().equals(name.trim(), true) }
        val chore = saveChore(
            ctx,
            match?.copy(timeMin = timeMin, assignee = assignee)
                ?: Chore(key = UUID.randomUUID().toString(), name = name.trim(), assignee = assignee, days = 0, timeMin = timeMin)
        )
        saveItem(ctx, ChoreItem(key = UUID.randomUUID().toString(), choreKey = chore.key, date = date, assignee = assignee))
    }

    suspend fun saveBirthday(ctx: Context, b: Birthday) {
        val dao = AppDb.get(ctx).birthdays()
        val existing = dao.byKey(b.key)
        val upd = b.copy(id = existing?.id ?: 0, updatedAt = System.currentTimeMillis())
        if (existing == null) dao.insert(upd) else dao.update(upd)
        Sync.pushBirthday(ctx, upd)
        FamilyWidget().updateAll(ctx)
    }

    suspend fun deleteBirthday(ctx: Context, b: Birthday) {
        Sync.pushBirthday(ctx, b.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).birthdays().delete(b)
        FamilyWidget().updateAll(ctx)
    }
}
