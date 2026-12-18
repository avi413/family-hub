package il.family.hub

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.glance.appwidget.updateAll
import il.family.hub.data.AppDb
import il.family.hub.data.Coupon
import il.family.hub.data.logged
import il.family.hub.data.Delivery
import il.family.hub.parse.SmsParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val DAY_MS = 86_400_000L

fun fmtDate(ms: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale("he", "IL")).format(Date(ms))

fun fmtMoney(v: Double): String =
    if (v % 1.0 == 0.0) "₪${v.toLong()}" else "₪" + String.format(Locale.US, "%.2f", v)

object Notifier {
    private const val CHANNEL = "hub"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "התראות משפחה", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    fun show(ctx: Context, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val pi = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }
}

object Ingest {
    enum class Result { COUPON, DELIVERY, DUPLICATE, UPDATED, IGNORED }

    /**
     * Parses one message and stores it. [force] may be "coupon" or "delivery" to skip auto-detection
     * (used by the manual "paste a message" dialog).
     */
    suspend fun handle(
        ctx: Context,
        sender: String,
        body: String,
        at: Long = System.currentTimeMillis(),
        notify: Boolean = true,
        force: String? = null
    ): Result {
        val db = AppDb.get(ctx)
        val type = force ?: SmsParser.classify(body) ?: return Result.IGNORED
        val hash = SmsParser.hash(body)
        val text = body.trim()

        val result: Result
        if (type == "coupon") {
            val p = SmsParser.parseCoupon(sender, body, at)
            val codes = p.codes.ifEmpty { listOf(null) }
            var saved = 0
            var updated = 0
            for (code in codes) {
                val coupon = Coupon(
                    store = p.store, code = code, initialAmount = p.amount, remaining = p.amount,
                    expiry = p.expiry, rawText = text,
                    // One message with several codes becomes several vouchers, each with its own identity.
                    hash = if (codes.size > 1) SmsParser.hash(body + "#" + code) else hash,
                    createdAt = at, updatedAt = System.currentTimeMillis(), owner = Sync.deviceName(ctx), note = p.note
                ).logged(Sync.deviceName(ctx), "נקלט מהודעה" + (p.amount?.let { " (${fmtMoney(it)})" } ?: ""))
                // The same voucher number is the same voucher, however the message around it was worded.
                val existing = code?.takeIf { it.isNotBlank() }?.let { c -> db.coupons().everything().firstOrNull { it.code == c } }
                val id = if (existing != null) -1L else db.coupons().insert(coupon)
                if (id == -1L) {
                    // Already stored (for example added by hand with poor details): fill in what the full message knows.
                    val old = existing ?: db.coupons().byHash(coupon.hash)
                    if (old != null) {
                        val unused = old.remaining == old.initialAmount
                        // A code read short by an older version (146113495 instead of 146113495-7224) is corrected.
                        val better = code?.takeIf { c ->
                            c != old.code && (old.code.isNullOrBlank() || c.startsWith(old.code + "-") || codes.size == 1) &&
                                db.coupons().everything().none { it.id != old.id && it.code == c }
                        }
                        val fixed = old.copy(
                            code = better ?: old.code,
                            store = if (p.store != "לא זוהה") p.store else old.store,
                            initialAmount = if (unused && p.amount != null) p.amount else old.initialAmount,
                            remaining = if (unused && p.amount != null) p.amount else old.remaining,
                            expiry = p.expiry ?: old.expiry,
                            note = p.note.ifBlank { old.note },
                            rawText = text
                        )
                        if (fixed != old) {
                            val now = System.currentTimeMillis()
                            val changes = listOfNotNull(
                                "קוד".takeIf { fixed.code != old.code }, "חנות".takeIf { fixed.store != old.store }, "סכום".takeIf { fixed.initialAmount != old.initialAmount },
                                "תוקף".takeIf { fixed.expiry != old.expiry }, "הערה".takeIf { fixed.note != old.note }
                            ).joinToString(", ")
                            val logged = fixed.logged(Sync.deviceName(ctx), "עודכן מהודעה" + if (changes.isNotEmpty()) ": $changes" else "", now).copy(updatedAt = now)
                            db.coupons().update(logged)
                            Sync.pushCoupon(ctx, logged)
                            updated++
                        }
                    }
                    continue
                }
                saved++
                Sync.pushCoupon(ctx, coupon.copy(id = id))
                if (notify && saved == 1) {
                    val amount = p.amount?.let { " בסך ${fmtMoney(it)}" } ?: ""
                    val exp = p.expiry?.let { " (בתוקף עד ${fmtDate(it)})" } ?: ""
                    val many = if (codes.size > 1) " · ${codes.size} שוברים" else ""
                    Notifier.show(ctx, 10_000 + id.toInt(), "קופון חדש: ${p.store}", "נקלט קופון$amount$exp$many")
                }
            }
            if (saved == 0) {
                if (updated > 0) { FamilyWidget().updateAll(ctx); return Result.UPDATED }
                return Result.DUPLICATE
            }
            result = Result.COUPON
        } else {
            val p = SmsParser.parseDelivery(sender, body, at)
            val old = at < System.currentTimeMillis() - 7 * DAY_MS
            val delivery = Delivery(
                carrier = p.carrier, pickupPoint = p.pickupPoint, pickupCode = p.code, deadline = p.deadline,
                rawText = text, hash = hash, createdAt = at,
                collected = old, collectedAt = if (old) at else 0,
                updatedAt = System.currentTimeMillis(), owner = Sync.deviceName(ctx)
            )
            val id = db.deliveries().insert(delivery)
            if (id == -1L) return Result.DUPLICATE
            Sync.pushDelivery(ctx, delivery.copy(id = id))
            if (notify) {
                val where = p.pickupPoint?.let { " ב$it" } ?: ""
                val code = p.code?.let { ", קוד $it" } ?: ""
                Notifier.show(ctx, 20_000 + id.toInt(), "משלוח לאיסוף: ${p.carrier}", "חבילה מחכה$where$code")
            }
            result = Result.DELIVERY
        }
        FamilyWidget().updateAll(ctx)
        return result
    }
}

object InboxScan {
    /** Imports old SMS from the inbox. Returns number of new items, or -1 when SMS permission is missing. */
    suspend fun run(ctx: Context, days: Int = 90): Int {
        val since = System.currentTimeMillis() - days * DAY_MS
        var n = 0
        try {
            ctx.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} > ?",
                arrayOf(since.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val r = Ingest.handle(
                        ctx, c.getString(0) ?: "", c.getString(1) ?: "", c.getLong(2), notify = false
                    )
                    if (r == Ingest.Result.COUPON || r == Ingest.Result.DELIVERY) n++
                }
            }
        } catch (e: SecurityException) {
            return -1
        }
        return n
    }
}
