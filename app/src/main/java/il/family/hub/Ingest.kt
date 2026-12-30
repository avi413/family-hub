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
import il.family.hub.parse.CouponParse
import il.family.hub.parse.DeliveryParse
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

    fun show(ctx: Context, id: Int, title: String, text: String, actions: List<NotificationCompat.Action> = emptyList(), openTab: Int = -1) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val pi = PendingIntent.getActivity(
            ctx, if (openTab >= 0) 100 + openTab else 0, Intent(ctx, MainActivity::class.java).putExtra("tab", openTab),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
        actions.forEach { b.addAction(it) }
        NotificationManagerCompat.from(ctx).notify(id, b.build())
    }
}

object Ingest {
    enum class Result { COUPON, DELIVERY, DUPLICATE, UPDATED, IGNORED, SOS }

    /**
     * Parses one message and stores it. [force] may be "coupon" or "delivery" to skip auto-detection
     * (used by the manual "paste a message" dialog). [allowAi] lets a message pasted or shared by hand that the
     * built-in parser does not recognise be read by AI (automatic sources never send unrelated messages to AI).
     */
    suspend fun handle(
        ctx: Context,
        sender: String,
        body: String,
        at: Long = System.currentTimeMillis(),
        notify: Boolean = true,
        force: String? = null,
        allowAi: Boolean = false
    ): Result {
        // Two or more messages pasted or shared together are read one by one.
        if (force != "delivery") {
            val parts = SmsParser.splitMessages(body)
            if (parts.size > 1) {
                val all = parts.map { handle(ctx, sender, it, at, notify, force, allowAi) }
                return listOf(Result.COUPON, Result.UPDATED, Result.DELIVERY, Result.DUPLICATE, Result.IGNORED).first { it in all }
            }
        }
        // An emergency SMS is believed only from a family phone (or a text shared by hand): anyone can fake the format.
        il.family.hub.sched.sosFromSms(body, at)?.let {
            Sos.load(ctx)
            if (il.family.hub.sched.sosSenderOk(sender, Sos.phones.value.values)) { Sos.fromSms(ctx, it); return Result.SOS }
            return Result.IGNORED
        }
        // An advertisement is never a voucher, also not through the AI (it is full of prices).
        if (force == null && SmsParser.isAd(body)) return Result.IGNORED
        val type = force ?: SmsParser.classify(body)
        if (type == null) {
            if (!allowAi || !MessageAi.enabled(ctx)) return Result.IGNORED
            val ai = MessageAi.read(body) ?: return Result.IGNORED
            return when (ai.kind) {
                "voucher" -> if (ai.codes.isEmpty() && ai.amount == null) Result.IGNORED else saveCoupons(
                    ctx, CouponParse(ai.store.ifBlank { "לא זוהה" }, ai.codes.firstOrNull(), ai.amount, ai.expiry, ai.codes, ai.notes),
                    body, at, notify, how = "נקלט בעזרת AI"
                ).first
                "delivery" -> saveDelivery(
                    ctx, DeliveryParse(ai.carrier.ifBlank { "לא זוהה" }, ai.pickupPoint.ifBlank { null }, ai.pickupCode.ifBlank { null }, ai.expiry),
                    body, at, notify
                )
                else -> Result.IGNORED
            }
        }
        if (type == "coupon") {
            val p = SmsParser.parseCoupon(sender, body, at)
            val (r, touched) = saveCoupons(ctx, p, body, at, notify, how = "נקלט מהודעה")
            // Something is missing (store, code or expiry): let AI fill it in once the phone is online.
            if (SmsParser.weakCoupon(p, body)) AiFixWorker.enqueue(ctx, touched)
            return r
        }
        return saveDelivery(ctx, SmsParser.parseDelivery(sender, body, at), body, at, notify)
    }

    /** Saves one voucher per code. Returns the result and the ids (hashes) of the vouchers that were saved or updated. */
    private suspend fun saveCoupons(
        ctx: Context, p: CouponParse, body: String, at: Long, notify: Boolean, how: String
    ): Pair<Result, List<String>> {
        val db = AppDb.get(ctx)
        val hash = SmsParser.hash(body)
        val text = body.trim()
        val codes = p.codes.ifEmpty { listOf(null) }
        val touched = mutableListOf<String>()
        var saved = 0
        var updated = 0
        for (code in codes) {
            val coupon = Coupon(
                store = p.store, code = code, initialAmount = p.amount, remaining = p.amount,
                expiry = p.expiry, rawText = text,
                // One message with several codes becomes several vouchers, each with its own identity.
                hash = if (codes.size > 1) SmsParser.hash(body + "#" + code) else hash,
                createdAt = at, updatedAt = System.currentTimeMillis(), owner = Sync.deviceName(ctx), note = p.note,
                ownerUid = (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "")
            ).logged(Sync.deviceName(ctx), how + (p.amount?.let { " (${fmtMoney(it)})" } ?: ""))
            // The same voucher number is the same voucher, however the message around it was worded.
            val existing = code?.takeIf { it.isNotBlank() }?.let { c -> db.coupons().everything().firstOrNull { it.code == c } }
            val id = if (existing != null) -1L else db.coupons().insert(coupon)
            if (id == -1L) {
                // Already stored (for example added by hand with poor details): fill in what the full message knows.
                val old = existing ?: db.coupons().byHash(coupon.hash) ?: continue
                touched += old.hash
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
                        "קוד".takeIf { fixed.code != old.code }, "חנות".takeIf { fixed.store != old.store },
                        "סכום".takeIf { fixed.initialAmount != old.initialAmount },
                        "תוקף".takeIf { fixed.expiry != old.expiry }, "הערה".takeIf { fixed.note != old.note }
                    ).joinToString(", ")
                    val logged = fixed.logged(Sync.deviceName(ctx), "עודכן מהודעה" + if (changes.isNotEmpty()) ": $changes" else "", now).copy(updatedAt = now)
                    db.coupons().update(logged)
                    Sync.pushCoupon(ctx, logged)
                    updated++
                }
                continue
            }
            saved++
            touched += coupon.hash
            Sync.pushCoupon(ctx, coupon.copy(id = id))
            if (notify && saved == 1) {
                val amount = p.amount?.let { " בסך ${fmtMoney(it)}" } ?: ""
                val exp = p.expiry?.let { " (בתוקף עד ${fmtDate(it)})" } ?: ""
                val many = if (codes.size > 1) " · ${codes.size} שוברים" else ""
                Notifier.show(ctx, 10_000 + id.toInt(), "קופון חדש: ${p.store}", "נקלט קופון$amount$exp$many")
            }
        }
        updateWidgets(ctx)
        val r = when {
            saved > 0 -> Result.COUPON
            updated > 0 -> Result.UPDATED
            else -> Result.DUPLICATE
        }
        return r to touched
    }

    private suspend fun saveDelivery(ctx: Context, p: DeliveryParse, body: String, at: Long, notify: Boolean): Result {
        val db = AppDb.get(ctx)
        val old = at < System.currentTimeMillis() - 7 * DAY_MS
        val delivery = Delivery(
            carrier = p.carrier, pickupPoint = p.pickupPoint, pickupCode = p.code, deadline = p.deadline,
            rawText = body.trim(), hash = SmsParser.hash(body), createdAt = at,
            collected = old, collectedAt = if (old) at else 0,
            updatedAt = System.currentTimeMillis(), owner = Sync.deviceName(ctx)
        )
        val id = db.deliveries().insert(delivery)
        if (id == -1L) {
            // Already stored: the same message shared again fills in what an older version could not read.
            val saved = db.deliveries().byHash(delivery.hash)?.takeIf { !it.collected } ?: return Result.DUPLICATE
            val fixed = saved.copy(
                carrier = if (saved.carrier == "לא זוהה") p.carrier else saved.carrier,
                pickupPoint = saved.pickupPoint ?: p.pickupPoint,
                pickupCode = saved.pickupCode ?: p.code,
                // "Within 2 days" counts from the day the message first came, not from today.
                deadline = saved.deadline ?: SmsParser.parseDelivery("", body, saved.createdAt).deadline ?: p.deadline
            )
            if (fixed == saved) return Result.DUPLICATE
            val logged = fixed.copy(updatedAt = System.currentTimeMillis())
            db.deliveries().update(logged)
            Sync.pushDelivery(ctx, logged)
            updateWidgets(ctx)
            return Result.UPDATED
        }
        Sync.pushDelivery(ctx, delivery.copy(id = id))
        if (notify) {
            val where = p.pickupPoint?.let { " ב$it" } ?: ""
            val code = p.code?.let { ", קוד $it" } ?: ""
            val spot = SmsParser.pickupDetails(body).spot.let { if (it.isBlank()) "" else ", $it" }
            Notifier.show(ctx, 20_000 + id.toInt(), "משלוח לאיסוף: ${p.carrier}", "חבילה מחכה$where$code$spot")
        }
        updateWidgets(ctx)
        return Result.DELIVERY
    }
}

/**
 * When the last message reached the app by itself, from where, and what became of it (never its text). Shown in the
 * settings, so a missing message can be told apart: it never arrived, or it arrived and was not recognised.
 */
object IntakeLog {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    fun save(ctx: Context, source: String, r: Ingest.Result) =
        prefs(ctx).edit().putLong("intake_at", System.currentTimeMillis()).putString("intake_text", "$source · ${label(r)}").apply()

    fun line(ctx: Context): String {
        val at = prefs(ctx).getLong("intake_at", 0L)
        if (at == 0L) return "עוד לא הגיעה הודעה אוטומטית לטלפון הזה"
        val time = SimpleDateFormat("dd/MM HH:mm", Locale("he", "IL")).format(Date(at))
        return "הודעה אוטומטית אחרונה: $time · ${prefs(ctx).getString("intake_text", "")}"
    }

    private fun label(r: Ingest.Result) = when (r) {
        Ingest.Result.COUPON -> "נשמרה כשובר"
        Ingest.Result.DELIVERY -> "נשמרה כמשלוח"
        Ingest.Result.UPDATED -> "עדכנה פריט קיים"
        Ingest.Result.DUPLICATE -> "כבר הייתה שמורה"
        Ingest.Result.SOS -> "הודעת חירום"
        Ingest.Result.IGNORED -> "לא שובר ולא משלוח"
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
