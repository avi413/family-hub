package il.family.hub

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import il.family.hub.data.AppDb
import il.family.hub.parse.AiRead
import il.family.hub.parse.parseAiRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reads a message the built-in parser could not fully understand, with Gemini (Firebase AI Logic).
 * Used only as a backup: for a message pasted or shared by hand that was not recognised, for a voucher whose
 * store, code or expiry is missing, and from the "fill from the message" button when editing a voucher.
 */
object MessageAi {
    private const val PREF = "ai_text"

    fun enabled(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean(PREF, true)
    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()

    /** Why the last read failed, in Hebrew (shown in the edit dialog). */
    var lastError: String = ""
        private set

    private val schema = Schema.obj(
        mapOf(
            "kind" to Schema.enumeration(listOf("voucher", "delivery", "other")),
            "store" to Schema.string(), "codes" to Schema.array(Schema.string()), "amount" to Schema.double(),
            "validUntil" to Schema.string(), "notes" to Schema.string(),
            "carrier" to Schema.string(), "pickupPoint" to Schema.string(), "pickupCode" to Schema.string(),
            "deadline" to Schema.string()
        ),
        optionalProperties = listOf("store", "codes", "amount", "validUntil", "notes", "carrier", "pickupPoint", "pickupCode", "deadline")
    )

    private const val PROMPT = """You read one message (SMS, WhatsApp or e-mail) that an Israeli family received. It is in Hebrew or English.
kind: "voucher" for a voucher, gift card, coupon or benefit code; "delivery" for a parcel that waits for pickup or is on its way; otherwise "other".
For a voucher: store = the brand or chain where it is redeemed, as written (not the bank or club that sold it, such as לאומי בונוס, פיס פלוס, הייטקזון). codes = every voucher code exactly as written, in order (several codes are several vouchers). amount = the value in shekels of one voucher, only if written. validUntil = the last valid date as dd/mm/yyyy, only if a date is written. notes = one short Hebrew note with an important condition or a card's expiry and CVV (up to 100 characters).
For a delivery: carrier = the delivery company, pickupPoint = where to collect it, pickupCode = a code needed at pickup, deadline = the last day to collect as dd/mm/yyyy.
Never invent anything. Leave out what is not written."""

    private val models = listOf("gemini-3.5-flash-lite" to true, "gemini-3.8-flash" to true, "gemini-3.8-flash" to false)

    suspend fun read(text: String): AiRead? {
        lastError = ""
        for ((name, withSchema) in models) {
            try {
                val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                    modelName = name,
                    generationConfig = generationConfig {
                        responseMimeType = "application/json"
                        if (withSchema) responseSchema = schema
                    }
                )
                val prompt = PROMPT + (if (withSchema) "" else "\nAnswer with one JSON object only, with the keys kind, store, codes, amount, validUntil, notes, carrier, pickupPoint, pickupCode, deadline.") +
                    "\n\nThe message:\n" + text.take(4000)
                val resp = withTimeoutOrNull(30_000) { model.generateContent(content { text(prompt) }) }
                if (resp == null) { lastError = "הקריאה לקחה יותר מדי זמן"; continue }
                val out = resp.text
                if (out.isNullOrBlank()) continue
                return parseAiRead(out, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val chain = generateSequence(e as Throwable?) { it.cause }.toList()
                if (chain.any { it is java.net.UnknownHostException || it is java.net.ConnectException }) {
                    lastError = "אין חיבור לשירות של גוגל מהרשת הזו. נסו בנתונים סלולריים"
                    return null
                }
                val m = chain.joinToString(" | ") { it.message.orEmpty() }
                lastError = if (m.contains("App Check", true) || m.contains("403")) "גוגל עוד לא אישרה את הטלפון הזה (הגדרות ← ניהול המשפחה ← אימות מול גוגל)" else "הקריאה נכשלה"
            }
        }
        return null
    }
}

/** Improves vouchers that were saved with missing details, once the phone is online. */
class AiFixWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!MessageAi.enabled(ctx)) return Result.success()
        val hashes = inputData.getStringArray("hashes") ?: return Result.success()
        val db = AppDb.get(ctx)
        val list = hashes.mapNotNull { db.coupons().byHash(it) }.filter { !it.used }
        for ((raw, group) in list.groupBy { it.rawText }) {
            if (raw.isBlank()) continue
            val ai = MessageAi.read(raw) ?: return if (runAttemptCount < 2) Result.retry() else Result.success()
            if (ai.kind == "voucher") Actions.improveWithAi(ctx, group, ai)
        }
        return Result.success()
    }

    companion object {
        fun enqueue(ctx: Context, hashes: List<String>) {
            if (hashes.isEmpty() || !MessageAi.enabled(ctx)) return
            WorkManager.getInstance(ctx).enqueue(
                OneTimeWorkRequestBuilder<AiFixWorker>()
                    .setInputData(workDataOf("hashes" to hashes.toTypedArray()))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            )
        }
    }
}
