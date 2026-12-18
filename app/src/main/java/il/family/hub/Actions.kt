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
        FamilyWidget().updateAll(ctx)
    }

    suspend fun deleteDelivery(ctx: Context, d: Delivery) {
        Sync.pushDelivery(ctx, d.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        AppDb.get(ctx).deliveries().delete(d)
        FamilyWidget().updateAll(ctx)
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
        FamilyWidget().updateAll(ctx)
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
        FamilyWidget().updateAll(ctx)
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
            createdAt = now, updatedAt = now, owner = Sync.deviceName(ctx), barcode = barcode, barcodeFormat = format, note = note
        ).logged(Sync.deviceName(ctx), "נוסף מתמונה" + (amount?.let { " (${fmtMoney(it)})" } ?: ""), now)
        val id = AppDb.get(ctx).coupons().insert(c)
        if (id == -1L) return false
        Sync.pushCoupon(ctx, c.copy(id = id))
        FamilyWidget().updateAll(ctx)
        return true
    }

    suspend fun deleteCoupon(ctx: Context, c: Coupon) {
        val db = AppDb.get(ctx)
        Sync.pushCoupon(ctx, c.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        db.coupons().deleteUses(c.id)
        db.coupons().delete(c)
        FamilyWidget().updateAll(ctx)
    }
}
