package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import il.family.hub.data.AppDb
import il.family.hub.data.Coupon
import il.family.hub.data.CouponUse
import il.family.hub.data.logged
import il.family.hub.data.Delivery

/** User actions: update the local database, push to the family, refresh the widget. Call from a background dispatcher. */
object Actions {
    suspend fun collect(ctx: Context, d: Delivery) {
        val now = System.currentTimeMillis()
        val upd = d.copy(collected = true, collectedAt = now, collectedBy = Sync.deviceName(ctx), updatedAt = now)
        AppDb.get(ctx).deliveries().update(upd)
        Sync.pushDelivery(ctx, upd)
        updateWidgets(ctx)
    }

    suspend fun deleteDelivery(ctx: Context, d: Delivery) {
        Sync.pushDelivery(ctx, d.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).deliveries().delete(d)
        updateWidgets(ctx)
    }

    /** [amount] null means "use it all". */
    suspend fun useCoupon(ctx: Context, c: Coupon, amount: Double?) {
        val db = AppDb.get(ctx)
        val now = System.currentTimeMillis()
        val rem = c.remaining
        val spent = amount ?: rem ?: 0.0
        val newRem = if (rem != null) maxOf(0.0, rem - spent) else null
        val full = amount == null || (newRem != null && newRem <= 0.0)
        if (spent > 0) {
            db.coupons().insertUse(CouponUse(couponId = c.id, amount = spent, usedAt = now, who = Sync.deviceName(ctx)))
        }
        val what = when {
            spent > 0 && full -> "נוצל ${fmtMoney(spent)} (השובר נוצל במלואו)"
            spent > 0 -> "נוצל ${fmtMoney(spent)}" + (newRem?.let { ", נשאר ${fmtMoney(it)}" } ?: "")
            else -> "סומן כנוצל"
        }
        val updated = c.copy(remaining = newRem, used = full, updatedAt = now).logged(Sync.deviceName(ctx), what, now)
        db.coupons().update(updated)
        Sync.pushCoupon(ctx, updated)
        updateWidgets(ctx)
    }

    /** Takes back the last use of a coupon (or the "used" mark when no amount was tracked). */
    suspend fun undoUse(ctx: Context, c: Coupon) {
        val db = AppDb.get(ctx)
        val now = System.currentTimeMillis()
        val uses = db.coupons().usesFor(c.id)
        val last = uses.lastOrNull()
        db.coupons().deleteUses(c.id)
        uses.dropLast(1).forEach { db.coupons().insertUse(it.copy(id = 0)) }
        val initial = c.initialAmount
        val newRem = when {
            initial == null -> null
            last != null -> minOf(initial, (c.remaining ?: 0.0) + last.amount)
            else -> initial
        }
        val updated = c.copy(used = false, remaining = newRem, updatedAt = now)
            .logged(Sync.deviceName(ctx), "בוטל שימוש" + (last?.let { " של ${fmtMoney(it.amount)}" } ?: ""), now)
        db.coupons().update(updated)
        Sync.pushCoupon(ctx, updated)
        updateWidgets(ctx)
    }

    /** A parent chooses who else sees a voucher (account ids, or [il.family.hub.data.ALL_VIEWERS]). */
    suspend fun setViewers(ctx: Context, c: Coupon, ids: List<String>, label: String) {
        val updated = c.copy(viewers = ids.joinToString(","), updatedAt = System.currentTimeMillis())
            .logged(Sync.deviceName(ctx), "מי רואה: $label")
        AppDb.get(ctx).coupons().update(updated)
        Sync.pushCoupon(ctx, updated)
    }

    suspend fun setBarcode(ctx: Context, c: Coupon, text: String, format: String) {
        val updated = c.copy(barcode = text, barcodeFormat = format, updatedAt = System.currentTimeMillis())
            .logged(Sync.deviceName(ctx), "נוסף ברקוד")
        AppDb.get(ctx).coupons().update(updated)
        Sync.pushCoupon(ctx, updated)
    }

    /** A voucher read from a photo. False when the same voucher number is already saved. */
    suspend fun addVoucher(
        ctx: Context, store: String, code: String?, amount: Double?, expiry: Long?, raw: String, barcode: String?, format: String?, note: String = ""
    ): Boolean {
        val now = System.currentTimeMillis()
        val c = Coupon(
            store = store, code = code, initialAmount = amount, remaining = amount, expiry = expiry, rawText = raw,
            hash = il.family.hub.parse.SmsParser.hash("voucher|" + (code?.takeIf { it.isNotBlank() } ?: raw)),
            createdAt = now, updatedAt = now, owner = Sync.deviceName(ctx), barcode = barcode, barcodeFormat = format, note = note,
            ownerUid = (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "")
        ).logged(Sync.deviceName(ctx), "נוסף מתמונה" + (amount?.let { " (${fmtMoney(it)})" } ?: ""), now)
        val id = AppDb.get(ctx).coupons().insert(c)
        if (id == -1L) return false
        Sync.pushCoupon(ctx, c.copy(id = id))
        updateWidgets(ctx)
        return true
    }

    suspend fun deleteCoupon(ctx: Context, c: Coupon) {
        val db = AppDb.get(ctx)
        Sync.pushCoupon(ctx, c.copy(updatedAt = System.currentTimeMillis()).logged(Sync.deviceName(ctx), "נמחק"), deleted = true)
        db.coupons().deleteUses(c.id)
        db.coupons().delete(c)
        updateWidgets(ctx)
    }

    /**
     * The same voucher number saved twice (for example pasted from a longer and a shorter message) becomes one voucher
     * that keeps the most complete details. Vouchers that were already used are left alone.
     */
    suspend fun mergeDuplicates(ctx: Context): Int {
        val db = AppDb.get(ctx)
        var removed = 0
        val all = db.coupons().everything().filter { !it.code.isNullOrBlank() }
        val codes = all.mapNotNull { it.code }.toSet()
        // A code saved short (146113495) belongs to the full one (146113495-7224) when both exist.
        fun key(c: Coupon): String {
            val code = c.code!!
            if (code.contains('-')) return code
            return codes.filter { it.startsWith("$code-") }.singleOrNull() ?: code
        }
        val groups = all.groupBy { key(it) }.filter { it.value.size > 1 }
        for ((_, list) in groups) {
            if (list.any { it.used || it.remaining != it.initialAmount || db.coupons().usesFor(it.id).isNotEmpty() }) continue
            fun score(c: Coupon) = (if (c.expiry != null) 4 else 0) + (if (c.initialAmount != null) 2 else 0) +
                (if (c.store != "לא זוהה" && c.store != "ידני") 2 else 0) + (if (c.barcode != null) 1 else 0) +
                (if (c.code!!.contains('-')) 8 else 0)
            val keep = list.sortedWith(compareByDescending<Coupon> { score(it) }.thenBy { it.createdAt }).first()
            val merged = keep.copy(
                expiry = keep.expiry ?: list.firstNotNullOfOrNull { it.expiry },
                initialAmount = keep.initialAmount ?: list.firstNotNullOfOrNull { it.initialAmount },
                remaining = keep.remaining ?: list.firstNotNullOfOrNull { it.initialAmount },
                barcode = keep.barcode ?: list.firstNotNullOfOrNull { it.barcode },
                barcodeFormat = keep.barcodeFormat ?: list.firstNotNullOfOrNull { it.barcodeFormat },
                note = keep.note.ifBlank { list.firstOrNull { it.note.isNotBlank() }?.note.orEmpty() },
                updatedAt = System.currentTimeMillis()
            )
            if (merged != keep) {
                db.coupons().update(merged)
                Sync.pushCoupon(ctx, merged)
            }
            for (c in list) if (c.id != keep.id) {
                Sync.pushCoupon(ctx, c.copy(updatedAt = System.currentTimeMillis()), deleted = true)
                db.coupons().deleteUses(c.id)
                db.coupons().delete(c)
                removed++
            }
        }
        if (removed > 0) updateWidgets(ctx)
        return removed
    }

    private val unknownStores = setOf("לא זוהה", "ידני", "שיתוף")

    private fun newFromMessage(ctx: Context, base: Coupon, code: String, how: String): Coupon {
        val now = System.currentTimeMillis()
        return base.copy(
            id = 0, code = code, hash = il.family.hub.parse.SmsParser.hash(base.rawText + "#" + code),
            remaining = base.initialAmount, used = false, barcode = null, barcodeFormat = null, log = "",
            createdAt = now, updatedAt = now, lastNotified = 0, owner = Sync.deviceName(ctx), ownerUid = (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: ""), viewers = ""
        ).logged(Sync.deviceName(ctx), how)
    }

    /** Fills in what is missing (never overwrites what was already read) and adds codes of the message that were missed. */
    suspend fun improveWithAi(ctx: Context, group: List<Coupon>, ai: il.family.hub.parse.AiRead) {
        val db = AppDb.get(ctx)
        val known = db.coupons().everything().mapNotNull { it.code }.toMutableSet()
        var first: Coupon? = null
        for (c in group) {
            val code = when {
                c.code.isNullOrBlank() -> ai.codes.firstOrNull { it !in known }
                else -> ai.codes.firstOrNull { it.startsWith(c.code + "-") && it !in known }
            }
            code?.let { known += it }
            val unused = c.remaining == c.initialAmount
            val amount = if (c.initialAmount == null && unused) ai.amount else null
            val fixed = c.copy(
                code = code ?: c.code,
                store = if (c.store in unknownStores && ai.store.isNotBlank()) ai.store else c.store,
                initialAmount = amount ?: c.initialAmount,
                remaining = amount ?: c.remaining,
                expiry = c.expiry ?: ai.expiry,
                note = c.note.ifBlank { ai.notes }
            )
            if (fixed != c) {
                val changes = listOfNotNull(
                    "קוד".takeIf { fixed.code != c.code }, "חנות".takeIf { fixed.store != c.store },
                    "סכום".takeIf { fixed.initialAmount != c.initialAmount }, "תוקף".takeIf { fixed.expiry != c.expiry },
                    "הערה".takeIf { fixed.note != c.note }
                ).joinToString(", ")
                val now = System.currentTimeMillis()
                val saved = fixed.logged(Sync.deviceName(ctx), "שופר בעזרת AI: $changes", now).copy(updatedAt = now)
                db.coupons().update(saved)
                Sync.pushCoupon(ctx, saved)
                if (first == null) first = saved
            } else if (first == null) first = c
        }
        val base = first ?: return
        for (code in ai.codes.filter { it !in known }) {
            val n = newFromMessage(ctx, base, code, "נוסף בעזרת AI")
            val id = db.coupons().insert(n)
            if (id != -1L) Sync.pushCoupon(ctx, n.copy(id = id))
        }
        updateWidgets(ctx)
    }

    /** Saves a voucher edited by hand, and optionally more vouchers (codes) found in its message. */
    suspend fun editCoupon(
        ctx: Context, c: Coupon, store: String, code: String?, amount: Double?, expiry: Long?, note: String, extraCodes: List<String>
    ) {
        val db = AppDb.get(ctx)
        val now = System.currentTimeMillis()
        val remaining = when {
            amount == c.initialAmount -> c.remaining
            amount == null -> null
            c.initialAmount == null || c.remaining == c.initialAmount -> amount
            else -> maxOf(0.0, (c.remaining ?: 0.0) + amount - c.initialAmount)
        }
        val fixed = c.copy(store = store, code = code, initialAmount = amount, remaining = remaining, expiry = expiry, note = note)
        if (fixed != c) {
            val changes = listOfNotNull(
                "חנות".takeIf { fixed.store != c.store }, "קוד".takeIf { fixed.code != c.code },
                "סכום".takeIf { fixed.initialAmount != c.initialAmount }, "תוקף".takeIf { fixed.expiry != c.expiry },
                "הערה".takeIf { fixed.note != c.note }
            ).joinToString(", ")
            val saved = fixed.logged(Sync.deviceName(ctx), "נערך: $changes", now).copy(updatedAt = now)
            db.coupons().update(saved)
            Sync.pushCoupon(ctx, saved)
        }
        val known = db.coupons().everything().mapNotNull { it.code }.toSet()
        for (x in extraCodes.filter { it !in known }) {
            val n = newFromMessage(ctx, fixed.copy(remaining = amount), x, "נוסף מההודעה")
            val id = db.coupons().insert(n)
            if (id != -1L) Sync.pushCoupon(ctx, n.copy(id = id))
        }
        updateWidgets(ctx)
    }
}

/** Work that must finish even when the screen or dialog that started it closes. */
val bgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

fun dayToMs(day: Long): Long =
    java.time.LocalDate.ofEpochDay(day).atTime(23, 59).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

fun msToDay(ms: Long): Long =
    java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
