package il.family.hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import il.family.hub.sched.ScanResult
import il.family.hub.sched.parseScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** A photo shared to the app from elsewhere (WhatsApp, gallery) waiting to be read. */
object ScanInbox {
    var uri by mutableStateOf<android.net.Uri?>(null)
}

sealed interface ScanState {
    data object Idle : ScanState
    data object Loading : ScanState
    data class Done(val result: ScanResult, val barcode: Pair<String, String>? = null) : ScanState
    data class Failed(val message: String) : ScanState
}

/** Reads a photo of a school timetable or a party invitation with Gemini (through Firebase AI Logic). */
object Vision {
    private const val MODEL = "gemini-3.8-flash"

    private val lessonSchema = Schema.obj(
        mapOf(
            "day" to Schema.integer(), "subject" to Schema.string(), "start" to Schema.string(),
            "end" to Schema.string(), "room" to Schema.string(), "equipment" to Schema.string(), "period" to Schema.integer()
        ),
        optionalProperties = listOf("start", "end", "room", "equipment", "period")
    )

    private val schema = Schema.obj(
        mapOf(
            "kind" to Schema.enumeration(listOf("timetable", "party", "other")),
            "childName" to Schema.string(),
            "lessons" to Schema.array(lessonSchema),
            "celebrant" to Schema.string(),
            "partyDay" to Schema.integer(), "partyMonth" to Schema.integer(), "partyYear" to Schema.integer(),
            "partyTime" to Schema.string(), "place" to Schema.string(), "eventType" to Schema.string()
        ),
        optionalProperties = listOf("childName", "lessons", "celebrant", "partyDay", "partyMonth", "partyYear", "partyTime", "place", "eventType")
    )

    private val voucherSchema = Schema.obj(
        mapOf(
            "kind" to Schema.enumeration(listOf("voucher", "other")),
            "store" to Schema.string(), "title" to Schema.string(), "code" to Schema.string(),
            "validUntil" to Schema.string(), "amount" to Schema.double(), "notes" to Schema.string()
        ),
        optionalProperties = listOf("store", "title", "code", "validUntil", "amount", "notes")
    )

    private const val VOUCHER_PROMPT = """You read a photo of a paper voucher, coupon or ticket voucher (for example for a movie) from Israel. The text is Hebrew or English.
Return kind "voucher" if it is one, otherwise "other".
store = the brand or place where it is redeemed if it is printed, otherwise a short Hebrew description of what it is (for example שובר לסרט).
title = the headline as printed (for example Promo 99 - 1).
code = the voucher number, usually after the word שובר or קוד, digits exactly as printed (not the order number).
validUntil = the last valid date as dd/mm/yyyy (the date after עד, or "valid until"); leave out if there is none.
amount = the value in shekels only if a sum is printed.
notes = one short Hebrew sentence with the main conditions (up to 120 characters).
Never invent anything. Leave out fields that are not visible."""

    private fun modelFor(name: String, withSchema: Boolean, sch: Schema = schema) =
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = name,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                if (withSchema) responseSchema = sch
            }
        )

    /** Tried in order until one answers. The last flag asks for JSON only in the prompt (no response schema). */
    private val attempts = listOf(
        MODEL to true, "gemini-3.5-flash-lite" to true, MODEL to false
    )

    private const val PROMPT = """You read a photo taken by an Israeli parent. The text is Hebrew, written right to left.
Decide "kind": "timetable" for a weekly school timetable, "party" for an invitation to any event (birthday party, bar mitzvah, bat mitzvah, wedding, family celebration), otherwise "other".
Timetable: Hebrew timetables run from Sunday (יום א / ראשון) to Friday (יום ו / שישי), usually with the first day on the RIGHT.
Return every non-empty lesson cell as one entry in "lessons": day (Sunday=0, Monday=1, Tuesday=2, Wednesday=3, Thursday=4, Friday=5), subject exactly as written (the bold first line of the cell), room = the smaller second line of the cell if any (teacher name or room), equipment to bring only if written.
If the page shows clock times, give start and end in 24-hour HH:mm. If the rows are only numbered periods (1, 2, 3...), give "period" with that row number and leave start and end out. Skip empty cells and breaks. Put the class name (for example ח'3) in childName if visible.
Event invitation: eventType is the kind of event as written (for example בר מצווה, בת מצווה, יום הולדת), celebrant is the person who celebrates, partyDay and partyMonth are numbers, partyYear only if written, partyTime in HH:mm, place is the venue or address.
Never invent anything. Leave out optional fields that are not visible."""

    fun loadBitmap(ctx: Context, uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                val f = if (longest > 1800) 1800f / longest else 1f
                d.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) {
        null
    }

    private fun detail(e: Throwable): String {
        val c = e.cause
        return e.javaClass.simpleName + ": " + (e.message ?: "") + if (c != null) " | " + c.javaClass.simpleName + ": " + (c.message ?: "") else ""
    }

    suspend fun analyze(ctx: Context, uri: Uri, voucher: Boolean = false): ScanState {
        val bmp = loadBitmap(ctx, uri) ?: return ScanState.Failed("לא הצלחתי לפתוח את התמונה")
        val errors = mutableListOf<String>()
        var offline = false
        for (round in 0 until 3) {
        if (offline) break
        if (round > 0) {
            val busy = errors.takeLast(attempts.size).all { it.contains("overload", true) || it.contains("timeout", true) || it.contains("unavailable", true) || it.contains("Timed out", true) }
            if (!busy) break
            kotlinx.coroutines.delay(if (round == 1) 5_000L else 10_000L)
        }
        for ((name, withSchema) in attempts) {
            try {
                val base = if (voucher) VOUCHER_PROMPT else PROMPT
                val prompt = if (withSchema) base else base + (
                    if (voucher) "\nAnswer with one JSON object only, using the keys kind, store, title, code, validUntil, amount, notes."
                    else "\nAnswer with one JSON object only, using the keys kind, childName, lessons (day, subject, period, start, end, room, equipment), eventType, celebrant, partyDay, partyMonth, partyYear, partyTime, place."
                )
                val resp = withTimeoutOrNull(45_000) { modelFor(name, withSchema, if (voucher) voucherSchema else schema).generateContent(content { image(bmp); text(prompt) }) }
                if (resp == null) { errors += "$name: timeout"; continue }
                val text = resp.text
                if (text.isNullOrBlank()) { errors += "$name: empty"; continue }
                return ScanState.Done(parseScan(text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors += "$name${if (withSchema) "" else " (no schema)"}: " + detail(e)
                if (generateSequence(e as Throwable?) { it.cause }.any { it is java.net.UnknownHostException || it is java.net.ConnectException }) {
                    offline = true
                    break
                }
            }
        }
        }
        if (offline) {
            return ScanState.Failed(
                "הטלפון לא מצליח להגיע לשירות של גוגל מהרשת הזו.\n\nנסו לעבור לנתונים סלולריים (או לרשת Wi-Fi אחרת) ולנסות שוב. חלק מהרשתות, כמו רשת ביתית עם חסימות או רשת עבודה, חוסמות את השירות."
            )
        }
        val all = errors.takeLast(attempts.size).joinToString("\n").take(700)
        val setup = all.contains("App Check", true) || all.contains("PERMISSION", true) || all.contains("403") ||
            all.contains("not enabled", true) || all.contains("API has not been used", true)
        return ScanState.Failed(
            (if (setup) "גוגל עוד לא אישרה את הטלפון הזה. בהגדרות, בכרטיס \"אימות מול גוגל\", יש מזהה להעתיק ולהוסיף פעם אחת ב-Firebase (App Check).\n\n" else "הקריאה נכשלה בכל הניסיונות:\n") + all
        )
    }
}
