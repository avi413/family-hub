package il.family.hub

import android.content.Context
import android.os.Build
import androidx.glance.appwidget.updateAll
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import il.family.hub.data.Activity
import il.family.hub.data.AppDb
import il.family.hub.data.Birthday
import il.family.hub.data.Chore
import il.family.hub.data.ChoreItem
import il.family.hub.data.Coupon
import il.family.hub.data.CouponUse
import il.family.hub.data.Delivery
import il.family.hub.data.Member
import il.family.hub.data.Session
import il.family.hub.data.ALL_VIEWERS
import il.family.hub.data.viewerList
import il.family.hub.data.visibleTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun Map<String, Any?>.str(k: String) = this[k] as? String
private fun Map<String, Any?>.lng(k: String) = (this[k] as? Number)?.toLong()
private fun Map<String, Any?>.dbl(k: String) = (this[k] as? Number)?.toDouble()
private fun Map<String, Any?>.flag(k: String) = (this[k] as? Boolean) ?: false

/**
 * Family sharing through Firestore. Data lives under families/{code}/coupons|deliveries, one document per
 * message (document id = hash of the message text, so the same message never appears twice).
 * Room stays the local cache; changes flow Room -> Firestore on every action and Firestore -> Room via listeners.
 * Deletes are soft (deleted=true) so that other devices learn about them. Conflicts: last writer wins (updatedAt).
 */
object Sync {
    private const val PREFS = "hub"
    private var regs: List<ListenerRegistration> = emptyList()
    private var listenScope: CoroutineScope? = null
    private var appContext: Context? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun familyCode(ctx: Context): String? = prefs(ctx).getString("family", null)

    fun setFamily(ctx: Context, code: String?) {
        val e = prefs(ctx).edit()
        if (code == null) e.remove("family") else e.putString("family", code.trim().uppercase())
        e.apply()
    }

    fun deviceName(ctx: Context): String {
        prefs(ctx).getString("me_name", null)?.takeIf { it.isNotBlank() }?.let { return it }
        val saved = prefs(ctx).getString("device", null)
        if (!saved.isNullOrBlank()) return saved
        val generated = Build.MODEL + "-" + SecureRandom().nextInt(9000).plus(1000)
        prefs(ctx).edit().putString("device", generated).apply()
        return generated
    }

    fun setDeviceName(ctx: Context, name: String) {
        prefs(ctx).edit().putString("device", name.trim()).apply()
    }

    fun status(ctx: Context): String = prefs(ctx).getString("status", null) ?: "עדיין לא סונכרן"

    private fun setStatus(ctx: Context, s: String) {
        prefs(ctx).edit().putString("status", s).apply()
    }

    private fun stamp(): String = SimpleDateFormat("HH:mm dd/MM", Locale.US).format(Date())

    fun newCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..10).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("")
    }

    /** Parents (and everyone in a family without accounts) see every voucher; see [il.family.hub.data.visibleTo]. */
    fun seesAllCoupons(ctx: Context): Boolean = !Access.secure(ctx) || Role.of(prefs(ctx).getString("role", null)).canEdit()

    /** The vouchers this person may see, from the phone's copy. */
    fun visibleCoupons(ctx: Context, list: List<Coupon>): List<Coupon> {
        val all = seesAllCoupons(ctx)
        val me = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        return list.filter { it.visibleTo(all, me) }
    }

    /** Vouchers and deliveries are not for viewers in a secure family. */
    private fun money(ctx: Context): Boolean =
        !Access.secure(ctx) || Role.of(prefs(ctx).getString("role", null)).canSeeMoney()

    private fun family(ctx: Context): DocumentReference? {
        appContext = ctx.applicationContext
        val code = familyCode(ctx) ?: return null
        return FirebaseFirestore.getInstance().collection("families").document(code)
    }

    private suspend fun ensureAuth(): Boolean {
        val auth = FirebaseAuth.getInstance()
        // Secure families never use an anonymous identity: only a signed-in person may reach the data.
        val c = appContext ?: return false
        if (Access.secure(c) && !Access.display(c)) return Account.signedIn()
        if (auth.currentUser != null) return true
        return withTimeoutOrNull(10_000) { auth.signInAnonymously().await() } != null
    }

    /** The family's document once signed in, for features that talk to the cloud directly (the chat). */
    suspend fun familyRef(ctx: Context): DocumentReference? {
        val fam = family(ctx) ?: return null
        return try {
            if (ensureAuth()) fam else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ push (local -> cloud)

    suspend fun pushCoupon(ctx: Context, c: Coupon, deleted: Boolean = false) {
        val fam = family(ctx) ?: return
        try {
            if (!ensureAuth()) {
                setStatus(ctx, "שגיאה: אין התחברות (בדוק חיבור ושהתחברות אנונימית פעילה ב-Firebase)")
                return
            }
            val uses = AppDb.get(ctx).coupons().usesFor(c.id)
            val data = hashMapOf<String, Any?>(
                "store" to c.store, "code" to c.code, "initialAmount" to c.initialAmount,
                "remaining" to c.remaining, "expiry" to c.expiry, "rawText" to c.rawText,
                "createdAt" to c.createdAt, "used" to c.used, "owner" to c.owner,
                "updatedAt" to c.updatedAt, "deleted" to deleted,
                "barcode" to c.barcode, "barcodeFormat" to c.barcodeFormat, "note" to c.note, "log" to c.log,
                "uses" to uses.map { mapOf("amount" to it.amount, "usedAt" to it.usedAt, "who" to it.who) }
            )
            // Only when set: a whole-document write must not add empty fields a child may not change.
            if (c.viewerList().isNotEmpty()) data["viewers"] = c.viewerList()
            if (c.ownerUid.isNotBlank()) data["ownerUid"] = c.ownerUid
            fam.collection("coupons").document(c.hash).set(data)
                .addOnFailureListener { setStatus(ctx, "שגיאת שליחה: ${it.message}") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(ctx, "שגיאה: ${e.message}")
        }
    }

    suspend fun pushDelivery(ctx: Context, d: Delivery, deleted: Boolean = false) {
        val fam = family(ctx) ?: return
        try {
            if (!ensureAuth()) {
                setStatus(ctx, "שגיאה: אין התחברות (בדוק חיבור ושהתחברות אנונימית פעילה ב-Firebase)")
                return
            }
            val data = hashMapOf<String, Any?>(
                "carrier" to d.carrier, "pickupPoint" to d.pickupPoint, "pickupCode" to d.pickupCode,
                "deadline" to d.deadline, "rawText" to d.rawText, "createdAt" to d.createdAt,
                "collected" to d.collected, "collectedAt" to d.collectedAt, "collectedBy" to d.collectedBy,
                "owner" to d.owner, "updatedAt" to d.updatedAt, "deleted" to deleted
            )
            fam.collection("deliveries").document(d.hash).set(data)
                .addOnFailureListener { setStatus(ctx, "שגיאת שליחה: ${it.message}") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(ctx, "שגיאה: ${e.message}")
        }
    }

    private suspend fun pushDoc(ctx: Context, col: String, id: String, data: Map<String, Any?>) {
        val fam = family(ctx) ?: return
        try {
            if (!ensureAuth()) {
                setStatus(ctx, "שגיאה: אין התחברות (בדוק חיבור ושהתחברות אנונימית פעילה ב-Firebase)")
                return
            }
            fam.collection(col).document(id).set(data)
                .addOnFailureListener { setStatus(ctx, "שגיאת שליחה: ${it.message}") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(ctx, "שגיאה: ${e.message}")
        }
    }

    suspend fun pushActivity(ctx: Context, a: Activity, deleted: Boolean = false) = pushDoc(
        ctx, "activities", a.key,
        hashMapOf(
            "name" to a.name, "who" to a.who, "kind" to a.kind, "weekday" to a.weekday,
            "startMin" to a.startMin, "endMin" to a.endMin, "place" to a.place,
            "defDrop" to a.defDrop, "defPickup" to a.defPickup, "walk" to a.walk, "note" to a.note, "owner" to a.owner,
            "updatedAt" to a.updatedAt, "deleted" to deleted
        )
    )

    suspend fun pushMember(ctx: Context, m: Member, deleted: Boolean = false) = pushDoc(
        ctx, "members", m.key,
        hashMapOf("name" to m.name, "role" to m.role, "updatedAt" to m.updatedAt, "deleted" to deleted)
    )

    suspend fun pushChore(ctx: Context, c: Chore, deleted: Boolean = false) = pushDoc(
        ctx, "chores", c.key,
        hashMapOf(
            "name" to c.name, "assignee" to c.assignee, "days" to c.days, "timeMin" to c.timeMin,
            "updatedAt" to c.updatedAt, "deleted" to deleted
        )
    )

    suspend fun pushChoreItem(ctx: Context, i: ChoreItem, deleted: Boolean = false) = pushDoc(
        ctx, "choreItems", i.key,
        hashMapOf(
            "choreKey" to i.choreKey, "date" to i.date, "assignee" to i.assignee, "done" to i.done,
            "doneBy" to i.doneBy, "updatedAt" to i.updatedAt, "deleted" to deleted
        )
    )

    suspend fun pushBirthday(ctx: Context, b: Birthday, deleted: Boolean = false) = pushDoc(
        ctx, "birthdays", b.key,
        hashMapOf(
            "name" to b.name, "month" to b.month, "day" to b.day, "year" to b.year,
            "updatedAt" to b.updatedAt, "deleted" to deleted
        )
    )

    suspend fun pushSession(ctx: Context, s: Session, deleted: Boolean = false) = pushDoc(
        ctx, "sessions", s.key,
        hashMapOf(
            "activityKey" to s.activityKey, "date" to s.date, "startMin" to s.startMin, "endMin" to s.endMin,
            "dropoff" to s.dropoff, "pickup" to s.pickup, "note" to s.note, "cancelled" to s.cancelled,
            "updatedAt" to s.updatedAt, "deleted" to deleted
        )
    )

    /** Uploads everything that is stored locally (used right after joining a family). */
    suspend fun pushAllLocal(ctx: Context) {
        val db = AppDb.get(ctx)
        db.coupons().everything().forEach { pushCoupon(ctx, it) }
        db.deliveries().everything().forEach { pushDelivery(ctx, it) }
        db.activities().everything().forEach { pushActivity(ctx, it) }
        db.sessions().everything().forEach { pushSession(ctx, it) }
        db.members().everything().forEach { pushMember(ctx, it) }
        db.chores().everything().forEach { pushChore(ctx, it) }
        db.choreItems().everything().forEach { pushChoreItem(ctx, it) }
        db.birthdays().everything().forEach { pushBirthday(ctx, it) }
    }

    // ------------------------------------------------------------------ deleted vouchers

    data class DeletedCoupon(val hash: String, val store: String, val code: String, val remaining: Double?, val used: Boolean, val deletedAt: Long)

    /** The last vouchers deleted in the family, newest first (a delete only marks the document). Null = could not read. */
    suspend fun deletedCoupons(ctx: Context): List<DeletedCoupon>? = withContext(Dispatchers.IO) {
        val fam = family(ctx) ?: return@withContext emptyList()
        try {
            if (!ensureAuth()) return@withContext null
            val snap = withTimeoutOrNull(20_000) {
                fam.collection("coupons").whereEqualTo("deleted", true).get(com.google.firebase.firestore.Source.SERVER).await()
            } ?: return@withContext null
            snap.documents.map { d ->
                val m = d.data.orEmpty()
                DeletedCoupon(d.id, m.str("store") ?: "לא זוהה", m.str("code").orEmpty().trim(), m.dbl("remaining"), m.flag("used"), m.lng("updatedAt") ?: 0L)
            }.sortedByDescending { it.deletedAt }.take(30)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    /** Brings a deleted voucher back for the whole family, with its balance and history. */
    suspend fun restoreCoupon(ctx: Context, hash: String): Boolean = withContext(Dispatchers.IO) {
        val fam = family(ctx) ?: return@withContext false
        try {
            if (!ensureAuth()) return@withContext false
            withTimeoutOrNull(20_000) {
                val ref = fam.collection("coupons").document(hash)
                val m = ref.get(com.google.firebase.firestore.Source.SERVER).await().data ?: return@withTimeoutOrNull false
                val now = System.currentTimeMillis()
                val line = "$now\t${deviceName(ctx).replace('\t', ' ')}\tשוחזר"
                val change = mapOf<String, Any>("deleted" to false, "updatedAt" to now, "log" to listOf(m.str("log").orEmpty(), line).filter { it.isNotBlank() }.joinToString("\n"))
                ref.update(change).await()
                applyCoupon(ctx, hash, m + change, notifyNew = false)
                updateWidgets(ctx)
                true
            } ?: false
        } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
    }

    // ------------------------------------------------------------------ pull (cloud -> local)

    private suspend fun applyCoupon(ctx: Context, hash: String, m: Map<String, Any?>, notifyNew: Boolean) {
        val dao = AppDb.get(ctx).coupons()
        val local = dao.byHash(hash)
        if (m.flag("deleted")) {
            if (local != null) {
                dao.deleteUses(local.id)
                dao.delete(local)
            }
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val c = Coupon(
            id = local?.id ?: 0,
            store = m.str("store") ?: "לא זוהה",
            code = m.str("code"),
            initialAmount = m.dbl("initialAmount"),
            remaining = m.dbl("remaining"),
            expiry = m.lng("expiry"),
            rawText = m.str("rawText") ?: "",
            hash = hash,
            createdAt = m.lng("createdAt") ?: System.currentTimeMillis(),
            used = m.flag("used"),
            lastNotified = local?.lastNotified ?: 0L,
            updatedAt = remoteUpdated,
            owner = m.str("owner") ?: "",
            barcode = m.str("barcode"),
            barcodeFormat = m.str("barcodeFormat"),
            note = m.str("note") ?: "",
            log = m.str("log") ?: "",
            viewers = (m["viewers"] as? List<*>)?.mapNotNull { it as? String }?.joinToString(",") ?: "",
            ownerUid = m.str("ownerUid") ?: ""
        )
        // No longer shared with this person: the phone's copy goes too.
        if (!c.visibleTo(seesAllCoupons(ctx), FirebaseAuth.getInstance().currentUser?.uid.orEmpty())) {
            if (local != null) { dao.deleteUses(local.id); dao.delete(local) }
            return
        }
        val id: Long
        if (local == null) {
            id = dao.insert(c)
            if (id == -1L) return
        } else {
            dao.update(c)
            id = local.id
        }
        dao.deleteUses(id)
        (m["uses"] as? List<*>)?.forEach { u ->
            @Suppress("UNCHECKED_CAST")
            val um = u as? Map<String, Any?> ?: return@forEach
            dao.insertUse(
                CouponUse(
                    couponId = id, amount = um.dbl("amount") ?: 0.0,
                    usedAt = um.lng("usedAt") ?: 0L, who = um.str("who") ?: ""
                )
            )
        }
        if (local == null && notifyNew && c.owner != deviceName(ctx)) {
            val amount = c.initialAmount?.let { " בסך ${fmtMoney(it)}" } ?: ""
            Notifier.show(ctx, 10_000 + id.toInt(), "קופון חדש מ${c.owner}: ${c.store}", "נקלט קופון$amount")
        }
    }

    private suspend fun applyDelivery(ctx: Context, hash: String, m: Map<String, Any?>, notifyNew: Boolean) {
        val dao = AppDb.get(ctx).deliveries()
        val local = dao.byHash(hash)
        if (m.flag("deleted")) {
            if (local != null) dao.delete(local)
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val d = Delivery(
            id = local?.id ?: 0,
            carrier = m.str("carrier") ?: "לא זוהה",
            pickupPoint = m.str("pickupPoint"),
            pickupCode = m.str("pickupCode"),
            deadline = m.lng("deadline"),
            rawText = m.str("rawText") ?: "",
            hash = hash,
            createdAt = m.lng("createdAt") ?: System.currentTimeMillis(),
            collected = m.flag("collected"),
            collectedAt = m.lng("collectedAt") ?: 0L,
            lastNotified = local?.lastNotified ?: 0L,
            updatedAt = remoteUpdated,
            owner = m.str("owner") ?: "",
            collectedBy = m.str("collectedBy") ?: ""
        )
        val id: Long
        if (local == null) {
            id = dao.insert(d)
            if (id == -1L) return
        } else {
            dao.update(d)
            id = local.id
        }
        if (local == null && notifyNew && !d.collected && d.owner != deviceName(ctx)) {
            val where = d.pickupPoint?.let { " ב$it" } ?: ""
            Notifier.show(ctx, 20_000 + id.toInt(), "משלוח חדש מ${d.owner}: ${d.carrier}", "חבילה מחכה$where")
        }
    }

    private suspend fun applyActivity(ctx: Context, key: String, m: Map<String, Any?>) {
        val db = AppDb.get(ctx)
        val local = db.activities().byKey(key)
        if (m.flag("deleted")) {
            if (local != null) {
                db.sessions().deleteForActivity(key)
                db.activities().delete(local)
            }
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val a = Activity(
            id = local?.id ?: 0, key = key,
            name = m.str("name") ?: "חוג", who = m.str("who") ?: "",
            kind = (m.lng("kind") ?: 0L).toInt(), weekday = (m.lng("weekday") ?: 0L).toInt(),
            startMin = (m.lng("startMin") ?: 0L).toInt(), endMin = (m.lng("endMin") ?: 0L).toInt(),
            place = m.str("place") ?: "", defDrop = m.str("defDrop") ?: "", defPickup = m.str("defPickup") ?: "", walk = m["walk"] as? Boolean ?: false,
            note = m.str("note") ?: "",
            updatedAt = remoteUpdated, owner = m.str("owner") ?: ""
        )
        if (local == null) db.activities().insert(a) else db.activities().update(a)
    }

    private suspend fun applyMember(ctx: Context, key: String, m: Map<String, Any?>) {
        val dao = AppDb.get(ctx).members()
        val local = dao.byKey(key)
        if (m.flag("deleted")) {
            if (local != null) dao.delete(local)
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val mem = Member(
            id = local?.id ?: 0, key = key, name = m.str("name") ?: return,
            role = m.str("role") ?: "parent", updatedAt = remoteUpdated
        )
        if (local == null) dao.insert(mem) else dao.update(mem)
    }

    private suspend fun applyChore(ctx: Context, key: String, m: Map<String, Any?>) {
        val db = AppDb.get(ctx)
        val local = db.chores().byKey(key)
        if (m.flag("deleted")) {
            if (local != null) {
                db.choreItems().deleteForChore(key)
                db.chores().delete(local)
            }
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val c = Chore(
            id = local?.id ?: 0, key = key, name = m.str("name") ?: return, assignee = m.str("assignee") ?: "",
            days = (m.lng("days") ?: 0L).toInt(), timeMin = (m.lng("timeMin") ?: 1080L).toInt(), updatedAt = remoteUpdated
        )
        if (local == null) db.chores().insert(c) else db.chores().update(c)
    }

    private suspend fun applyChoreItem(ctx: Context, key: String, m: Map<String, Any?>) {
        val dao = AppDb.get(ctx).choreItems()
        val local = dao.byKey(key)
        if (m.flag("deleted")) {
            if (local != null) dao.delete(local)
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val i = ChoreItem(
            id = local?.id ?: 0, key = key, choreKey = m.str("choreKey") ?: return, date = m.lng("date") ?: return,
            assignee = m.str("assignee") ?: "", done = m.flag("done"), doneBy = m.str("doneBy") ?: "", updatedAt = remoteUpdated
        )
        if (local == null) dao.insert(i) else dao.update(i)
    }

    private suspend fun applyBirthday(ctx: Context, key: String, m: Map<String, Any?>) {
        val dao = AppDb.get(ctx).birthdays()
        val local = dao.byKey(key)
        if (m.flag("deleted")) {
            if (local != null) dao.delete(local)
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val b = Birthday(
            id = local?.id ?: 0, key = key, name = m.str("name") ?: return,
            month = (m.lng("month") ?: return).toInt(), day = (m.lng("day") ?: return).toInt(),
            year = (m.lng("year") ?: 0L).toInt(), updatedAt = remoteUpdated
        )
        if (local == null) dao.insert(b) else dao.update(b)
    }

    private suspend fun applySession(ctx: Context, key: String, m: Map<String, Any?>) {
        val dao = AppDb.get(ctx).sessions()
        val local = dao.byKey(key)
        if (m.flag("deleted")) {
            if (local != null) dao.delete(local)
            return
        }
        val remoteUpdated = m.lng("updatedAt") ?: 0L
        if (local != null && local.updatedAt >= remoteUpdated) return
        val s = Session(
            id = local?.id ?: 0, key = key, activityKey = m.str("activityKey") ?: return,
            date = m.lng("date") ?: return,
            startMin = (m.lng("startMin") ?: 0L).toInt(), endMin = (m.lng("endMin") ?: 0L).toInt(),
            dropoff = m.str("dropoff") ?: "", pickup = m.str("pickup") ?: "",
            note = m.str("note") ?: "", cancelled = m.flag("cancelled"), updatedAt = remoteUpdated
        )
        if (local == null) dao.insert(s) else dao.update(s)
    }

    /** One-off pull (used by the background worker and right after joining). */
    suspend fun pullOnce(ctx: Context, notifyNew: Boolean) {
        val fam = family(ctx) ?: return
        try {
            if (!ensureAuth()) {
                setStatus(ctx, "שגיאה: אין התחברות (בדוק חיבור ושהתחברות אנונימית פעילה ב-Firebase)")
                return
            }
            if (money(ctx)) {
                for (q in couponQueries(ctx, fam)) for (d in q.get().await().documents) {
                    applyCoupon(ctx, d.id, d.data ?: continue, notifyNew)
                }
                for (d in fam.collection("deliveries").get().await().documents) {
                    applyDelivery(ctx, d.id, d.data ?: continue, notifyNew)
                }
            }
            for (d in fam.collection("activities").get().await().documents) {
                applyActivity(ctx, d.id, d.data ?: continue)
            }
            for (d in fam.collection("sessions").get().await().documents) {
                applySession(ctx, d.id, d.data ?: continue)
            }
            for (d in fam.collection("members").get().await().documents) {
                applyMember(ctx, d.id, d.data ?: continue)
            }
            for (d in fam.collection("chores").get().await().documents) {
                applyChore(ctx, d.id, d.data ?: continue)
            }
            for (d in fam.collection("choreItems").get().await().documents) {
                applyChoreItem(ctx, d.id, d.data ?: continue)
            }
            for (d in fam.collection("birthdays").get().await().documents) {
                applyBirthday(ctx, d.id, d.data ?: continue)
            }
            updateWidgets(ctx)
            setStatus(ctx, "מסונכרן ${stamp()}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(ctx, "שגיאה: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ live listeners (app in foreground)

    suspend fun start(ctx: Context) {
        stop()
        val fam = family(ctx) ?: return
        val appCtx = ctx.applicationContext
        try {
            if (!ensureAuth()) {
                setStatus(appCtx, "שגיאה: אין התחברות (בדוק חיבור ושהתחברות אנונימית פעילה ב-Firebase)")
                return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(appCtx, "שגיאת התחברות: ${e.message}")
            return
        }
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        listenScope = scope
        fun listen(col: String, apply: suspend (String, Map<String, Any?>) -> Unit): ListenerRegistration =
            fam.collection(col).addSnapshotListener { snap, err ->
                if (err != null) {
                    setStatus(appCtx, "שגיאת האזנה: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap == null) return@addSnapshotListener
                scope.launch {
                    snap.documentChanges.forEach { ch ->
                        if (ch.type != DocumentChange.Type.REMOVED) apply(ch.document.id, ch.document.data)
                    }
                    updateWidgets(appCtx)
                    setStatus(appCtx, "מסונכרן ${stamp()}")
                }
            }
        regs = listOf(
            listen("activities") { id, m -> applyActivity(appCtx, id, m) },
            listen("sessions") { id, m -> applySession(appCtx, id, m) },
            listen("members") { id, m -> applyMember(appCtx, id, m) },
            listen("chores") { id, m -> applyChore(appCtx, id, m) },
            listen("choreItems") { id, m -> applyChoreItem(appCtx, id, m) },
            listen("birthdays") { id, m -> applyBirthday(appCtx, id, m) },
            *(if (!money(appCtx)) emptyArray() else arrayOf(
            *couponQueries(appCtx, fam).map { q -> q.addSnapshotListener { snap, err ->
                if (err != null) {
                    setStatus(appCtx, "שגיאת האזנה: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap == null) return@addSnapshotListener
                scope.launch {
                    snap.documentChanges.forEach { ch ->
                        if (ch.type != DocumentChange.Type.REMOVED) {
                            applyCoupon(appCtx, ch.document.id, ch.document.data, false)
                        } else if (!seesAllCoupons(appCtx)) {
                            // Left one of this person's lists: still shared another way, or gone from this phone.
                            val d = try { ch.document.reference.get().await().data } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                            if (d != null) applyCoupon(appCtx, ch.document.id, d, false)
                            else AppDb.get(appCtx).coupons().byHash(ch.document.id)?.let { AppDb.get(appCtx).coupons().deleteUses(it.id); AppDb.get(appCtx).coupons().delete(it) }
                        }
                    }
                    updateWidgets(appCtx)
                    setStatus(appCtx, "מסונכרן ${stamp()}")
                }
            } }.toTypedArray(),
            fam.collection("deliveries").addSnapshotListener { snap, err ->
                if (err != null) {
                    setStatus(appCtx, "שגיאת האזנה: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap == null) return@addSnapshotListener
                scope.launch {
                    snap.documentChanges.forEach { ch ->
                        if (ch.type != DocumentChange.Type.REMOVED) {
                            applyDelivery(appCtx, ch.document.id, ch.document.data, false)
                        }
                    }
                    updateWidgets(appCtx)
                    setStatus(appCtx, "מסונכרן ${stamp()}")
                }
            }
            ))
        )
    }

    /**
     * A parent reads all vouchers. Anyone else reads only theirs and the ones shared with them (the security rules
     * allow nothing else, so a query for the whole list would be refused).
     */
    private fun couponQueries(ctx: Context, fam: DocumentReference): List<com.google.firebase.firestore.Query> {
        val col = fam.collection("coupons")
        if (seesAllCoupons(ctx)) return listOf(col)
        val me = FirebaseAuth.getInstance().currentUser?.uid ?: return emptyList()
        return listOf(col.whereEqualTo("ownerUid", me), col.whereArrayContains("viewers", me), col.whereArrayContains("viewers", ALL_VIEWERS))
    }

    fun stop() {
        regs.forEach { it.remove() }
        regs = emptyList()
        listenScope?.cancel()
        listenScope = null
    }
}
