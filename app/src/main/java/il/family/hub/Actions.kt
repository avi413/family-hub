package il.family.hub

import android.content.Context
import androidx.glance.appwidget.updateAll
import il.family.hub.data.AppDb
import il.family.hub.data.Coupon
import il.family.hub.data.CouponUse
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
        val updated = c.copy(remaining = newRem, used = full, updatedAt = now)
        db.coupons().update(updated)
        Sync.pushCoupon(ctx, updated)
        FamilyWidget().updateAll(ctx)
    }

    suspend fun deleteCoupon(ctx: Context, c: Coupon) {
        val db = AppDb.get(ctx)
        Sync.pushCoupon(ctx, c.copy(updatedAt = System.currentTimeMillis()), deleted = true)
        db.coupons().deleteUses(c.id)
        db.coupons().delete(c)
        FamilyWidget().updateAll(ctx)
    }
}
