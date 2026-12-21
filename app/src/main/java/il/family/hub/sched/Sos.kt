package il.family.hub.sched

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One emergency message. It travels over the internet (as a chat message), between nearby family phones
 * (Bluetooth/Wi-Fi, relayed phone to phone) and by SMS. kind: "ok" (I am fine), "help" (I need help),
 * "ask" (where is everyone?), "msg" (a short text), "loc" (a position update), "start" (emergency mode on).
 */
data class SosMsg(
    val id: String,
    val who: String,
    val kind: String,
    val text: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    /** Accuracy of the position in meters. */
    val acc: Int = 0,
    val at: Long,
    /** Phone-to-phone hops left. */
    val ttl: Int = SOS_TTL,
    /** A "voice" message's recording (AAC, base64). Travels between phones; kept on disk, not in the message list. */
    val audio: String = ""
) {
    fun toJson(): String = JSONObject().put("id", id).put("who", who).put("kind", kind).put("text", text)
        .put("lat", lat ?: JSONObject.NULL).put("lon", lon ?: JSONObject.NULL).put("acc", acc).put("at", at).put("ttl", ttl)
        .apply { if (audio.isNotEmpty()) put("audio", audio) }.toString()

    /** For the chat document (the same fields; the chat message id is [id]). */
    fun toMap(): Map<String, Any> = buildMap {
        put("id", id); put("who", who); put("kind", kind); put("text", text); put("acc", acc); put("at", at)
        lat?.let { put("lat", it) }; lon?.let { put("lon", it) }
    }
}

const val SOS_TTL = 7
/** "seen" = a family phone got the message whose id is in [SosMsg.text] (a delivery receipt, never shown as a status). */
/** "meet" = a meeting point (its name in text, its position in lat/lon), set by a parent; it travels like any message. */
/** "voice" = walkie-talkie: a short recording that hops from phone to phone like any message. */
val SOS_KINDS = setOf("ok", "help", "ask", "msg", "loc", "start", "seen", "meet", "voice", "chat")

/** A chat message carried to a phone without internet: its text holds the chat doc id first (see [chatOut]). */
fun chatOut(docId: String, text: String): String = docId + "|" + text
/** A reaction travels as a "chat" message whose text after the doc id is this mark + the emoji ("" = removed). */
const val REACT_MARK = "\u0007"
fun reactionOut(docId: String, emoji: String): String = chatOut(docId, REACT_MARK + emoji)

fun chatIn(text: String): Pair<String, String>? {
    val i = text.indexOf('|')
    if (i < 10 || i > 40) return null
    return text.substring(0, i) to text.substring(i + 1)
}

/** The 14-hex id a chat doc travels under (the same on every phone, so repeats are dropped). */
fun chatMeshId(docId: String): String =
    java.security.MessageDigest.getInstance("SHA-1").digest(("chat:" + docId).toByteArray()).joinToString("") { "%02x".format(it) }.take(14)

fun sosFromJson(s: String): SosMsg? = try {
    val o = JSONObject(s)
    val kind = o.getString("kind")
    if (kind !in SOS_KINDS) null else SosMsg(
        o.getString("id"), o.getString("who"), kind, o.optString("text"),
        if (o.isNull("lat")) null else o.getDouble("lat"), if (o.isNull("lon")) null else o.getDouble("lon"),
        o.optInt("acc"), o.getLong("at"), o.optInt("ttl", 0).coerceIn(0, SOS_TTL), o.optString("audio")
    )
} catch (_: Exception) { null }

@Suppress("UNCHECKED_CAST")
fun sosFromMap(m: Map<String, Any?>): SosMsg? = try {
    val kind = m["kind"] as String
    if (kind !in SOS_KINDS) null else SosMsg(
        m["id"] as String, m["who"] as String, kind, m["text"] as? String ?: "",
        (m["lat"] as? Number)?.toDouble(), (m["lon"] as? Number)?.toDouble(), (m["acc"] as? Number)?.toInt() ?: 0,
        (m["at"] as Number).toLong(), 0
    )
} catch (_: Exception) { null }

/** Encryption with the family's key: only family phones can read or inject messages, also when relayed. */
object SosCrypto {
    private val rnd = SecureRandom()

    fun newKey(): ByteArray = ByteArray(32).also { rnd.nextBytes(it) }

    /** 12-byte nonce + AES-256-GCM ciphertext. */
    fun seal(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain)
    }

    fun open(key: ByteArray, data: ByteArray): ByteArray? = try {
        if (data.size < 29) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            c.doFinal(data.copyOfRange(12, data.size))
        }
    } catch (_: Exception) { null }

    /** A short public tag of the family (so phones connect only to family phones); reveals nothing about the key. */
    fun tag(key: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal("family-hub-sos-tag".toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    }
}

/**
 * What travels between phones: an open envelope (family tag, message id, hops left) around the sealed message.
 * Any phone with the app passes envelopes on, also of other families, without being able to read them; only the
 * family whose tag it is opens the content. So the encryption never limits how far a message gets.
 */
class SosEnvelope(val tag: String, val id: String, val ttl: Int, val body: ByteArray) {
    fun bytes(): ByteArray = JSONObject().put("v", 1).put("tag", tag).put("id", id).put("ttl", ttl)
        .put("body", java.util.Base64.getEncoder().encodeToString(body)).toString().toByteArray(Charsets.UTF_8)

    /** The same envelope one hop further. */
    fun next() = SosEnvelope(tag, id, ttl - 1, body)

    companion object {
        fun seal(key: ByteArray, m: SosMsg) = SosEnvelope(SosCrypto.tag(key), m.id, m.ttl, SosCrypto.seal(key, m.toJson().toByteArray(Charsets.UTF_8)))

        fun read(bytes: ByteArray): SosEnvelope? = try {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            SosEnvelope(o.getString("tag"), o.getString("id"), o.getInt("ttl").coerceIn(0, SOS_TTL), java.util.Base64.getDecoder().decode(o.getString("body")))
        } catch (_: Exception) { null }
    }

    /** The message inside, for the family that holds [key] (null for anyone else or if it was changed on the way). */
    fun open(key: ByteArray): SosMsg? {
        if (tag != SosCrypto.tag(key)) return null
        val plain = SosCrypto.open(key, body) ?: return null
        return sosFromJson(String(plain, Charsets.UTF_8))?.takeIf { it.id == id }?.copy(ttl = ttl)
    }
}

/** Remembers which messages were already seen, so each one is shown and relayed once. */
class SosRouter(private val max: Int = 1000) {
    private val seen = LinkedHashSet<String>()

    /** True the first time a message id is seen. */
    @Synchronized
    fun first(id: String): Boolean {
        if (!seen.add(id)) return false
        if (seen.size > max) seen.remove(seen.first())
        return true
    }
}

/** What is known about one person: the newest state (fine / needs help) and the newest position. */
data class SosStatus(
    val who: String,
    /** "ok", "help" or "" (no answer yet). */
    val state: String,
    val stateAt: Long,
    val lat: Double?,
    val lon: Double?,
    val acc: Int,
    val locAt: Long,
    val text: String,
    val textAt: Long
)

/** The newest state, position and text of each person, from all messages heard on any channel. */
fun sosStatuses(msgs: Collection<SosMsg>): Map<String, SosStatus> =
    msgs.filter { it.kind != "ask" && it.kind != "start" && it.kind != "seen" && it.kind != "meet" }.groupBy { it.who.trim() }.mapValues { (who, list) ->
        val st = list.filter { it.kind == "ok" || it.kind == "help" }.maxByOrNull { it.at }
        val loc = list.filter { it.lat != null && it.lon != null }.maxByOrNull { it.at }
        val txt = list.filter { it.text.isNotBlank() }.maxByOrNull { it.at }
        SosStatus(who, st?.kind ?: "", st?.at ?: 0, loc?.lat, loc?.lon, loc?.acc ?: 0, loc?.at ?: 0, txt?.text.orEmpty(), txt?.at ?: 0)
    }

/** The newest meeting point of the last [hours] hours, if any. */
fun latestMeet(msgs: Collection<SosMsg>, now: Long, hours: Int = 24): SosMsg? =
    msgs.filter { it.kind == "meet" && it.lat != null && it.lon != null && now - it.at < hours * 3_600_000L }.maxByOrNull { it.at }

private const val R = 6_371_000.0
private fun rad(d: Double) = Math.toRadians(d)

fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = rad(lat2 - lat1); val dLon = rad(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) + cos(rad(lat1)) * cos(rad(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * R * atan2(sqrt(a), sqrt(1 - a))
}

/** Compass bearing from the first point to the second, 0 = north, clockwise. */
fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val y = sin(rad(lon2 - lon1)) * cos(rad(lat2))
    val x = cos(rad(lat1)) * sin(rad(lat2)) - sin(rad(lat1)) * cos(rad(lat2)) * cos(rad(lon2 - lon1))
    return (Math.toDegrees(atan2(y, x)) + 360) % 360
}

fun directionHe(bearing: Double): String =
    listOf("צפון", "צפון-מזרח", "מזרח", "דרום-מזרח", "דרום", "דרום-מערב", "מערב", "צפון-מערב")[(((bearing + 22.5) % 360) / 45).toInt()]

fun distanceHe(m: Double): String = when {
    m < 20 -> "ממש כאן"
    m < 1000 -> "${((m / 10).roundToInt() * 10)} מ׳"
    else -> "%.1f ק״מ".format(java.util.Locale.US, m / 1000)
}

fun agoHe(at: Long, now: Long): String {
    val min = ((now - at) / 60_000).toInt()
    return when {
        at <= 0 -> ""
        min < 1 -> "עכשיו"
        min < 60 -> "לפני $min דק׳"
        min < 24 * 60 -> "לפני ${min / 60} שע׳"
        else -> "לפני ${min / (24 * 60)} ימים"
    }
}

fun sosStateHe(kind: String) = when (kind) { "ok" -> "אני בסדר"; "help" -> "צריך/ה עזרה"; "ask" -> "איפה כולם?"; else -> "" }

private val SEC_RE = Regex("\\((\\d+):(\\d\\d)\\)")

/** Seconds of a voice message from its text "… (m:ss)" (0 if unknown). */
fun voiceSecOf(text: String): Int = SEC_RE.find(text)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() } ?: 0

/** The SMS sent when there is no internet but the phone network works. Another family phone can read it back. */
fun sosSms(m: SosMsg): String {
    val state = sosStateHe(m.kind)
    val loc = if (m.lat != null && m.lon != null)
        " מיקום: https://maps.google.com/?q=${"%.5f".format(java.util.Locale.US, m.lat)},${"%.5f".format(java.util.Locale.US, m.lon)}" + if (m.acc > 0) " (±${m.acc} מ׳)" else ""
    else ""
    return "🆘 ${m.who}: " + listOf(state, m.text).filter { it.isNotBlank() }.joinToString(". ") + "." + loc + " #fh"
}

private val SMS_RE = Regex("""🆘 ([^:]{1,40}):\s*(.*?)(?: מיקום: https://maps\.google\.com/\?q=(-?\d+\.\d+),(-?\d+\.\d+)(?: \(±(\d+) מ׳\))?)? #fh""", RegexOption.DOT_MATCHES_ALL)

/** Senders that mean a person at this phone shared or pasted the text by hand (not something that arrived by itself). */
private val HAND_SENDERS = setOf("שיתוף", "ידני")

private fun digits(n: String) = n.filter { it.isDigit() }.takeLast(9)

/**
 * Whether an emergency SMS may be believed: it came from a family member's own phone number (kept in the family's
 * emergency settings), or a person at this phone shared it by hand. Anyone can send an SMS in the app's format, so an
 * unknown number must never raise an alarm for the whole family.
 */
fun sosSenderOk(sender: String, familyPhones: Collection<String>): Boolean {
    if (sender.trim() in HAND_SENDERS) return true
    val d = digits(sender)
    return d.length >= 7 && familyPhones.any { digits(it) == d }
}

/** Reads an emergency SMS of the app (shared into it or received) back into a message. */
fun sosFromSms(body: String, at: Long): SosMsg? {
    val m = SMS_RE.find(body) ?: return null
    val who = m.groupValues[1].trim()
    val rest = m.groupValues[2].trim().trimEnd('.')
    val kind = when {
        rest.startsWith(sosStateHe("help")) -> "help"
        rest.startsWith(sosStateHe("ok")) -> "ok"
        else -> if (m.groupValues[3].isNotEmpty()) "loc" else "msg"
    }
    val text = rest.removePrefix(sosStateHe(kind)).trimStart('.', ' ').trim()
    return SosMsg(
        "sms-" + (who + body).hashCode().toUInt().toString(16) + "-" + (at / 60_000), who, kind, text,
        m.groupValues[3].toDoubleOrNull(), m.groupValues[4].toDoubleOrNull(), m.groupValues[5].toIntOrNull() ?: 0, at, 0
    )
}

/** How far one of my messages got: the cloud, and which family members' phones confirmed it. */
data class Delivery(val internet: Boolean, val reached: List<String>, val missing: List<String>) {
    val nobody get() = !internet && reached.isEmpty()
}

/** [acks] are the names that confirmed a message ("אינטרנט" = the cloud has it); [people] are the other family members. */
fun deliveryOf(acks: Set<String>, people: List<String>): Delivery {
    val got = people.filter { p -> acks.any { it.trim().equals(p.trim(), true) } }
    return Delivery(acks.any { it.trim() == "אינטרנט" }, got, people - got.toSet())
}

/** How reachable one family member looks: connected to this phone now, heard from lately, or unknown. */
data class Reach(val name: String, val connected: Boolean, val heardAt: Long)

fun reachOf(people: List<String>, connectedNames: Collection<String>, msgs: Collection<SosMsg>, now: Long, hours: Int = 24): List<Reach> =
    people.map { p ->
        val last = msgs.filter { it.who.trim().equals(p.trim(), true) && now - it.at < hours * 3_600_000L }.maxOfOrNull { it.at } ?: 0L
        Reach(p, connectedNames.any { it.trim().equals(p.trim(), true) }, last)
    }

private val QUIET_KINDS = setOf("loc", "seen")

/** Emergency mode can end by itself: 30 minutes without a real message and no "help"/"start" in the last 3 hours. */
fun isCalm(msgs: Collection<SosMsg>, now: Long): Boolean {
    val real = msgs.filter { it.kind !in QUIET_KINDS }
    if (real.any { (it.kind == "help" || it.kind == "start") && now - it.at < 3 * 3_600_000L }) return false
    return real.none { now - it.at < 30 * 60_000L }
}
