package il.family.hub.sched

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A "shout": one family message in a single Bluetooth broadcast, heard by every phone in range with no connection,
 * no pairing and no internet (measured on the family's phones: about 50 m outdoors, 30 m indoors per hop).
 * Any phone that hears it shouts it on, so it hops from phone to phone.
 *
 * Bytes: "FS", version, hops left, family tag (4), message id (7), then the message sealed with AES-GCM under the
 * family key (nonce = id + tag + version, so a relay passes the very same bytes on). Other phones can relay a shout
 * but not read or forge it. The body is compact: kind, time, position, name and a short text.
 */
object ShoutCodec {
    const val VERSION: Byte = 1
    private const val HEAD = 15
    private const val MAC = 16
    /** Kept small enough for one extended Bluetooth advertisement on most phones. */
    const val MAX_BYTES = 200
    /** "here" = a phone listening nearby (no content, never relayed or shown): lets every phone know who is in range. */
    /** "chat" = a message written in the chat online, carried to a nearby phone without internet (always last: older apps drop it). */
    private val KINDS = listOf("ok", "help", "ask", "msg", "loc", "start", "seen", "meet", "voice", "here", "chat")
    private val HEX14 = Regex("^[0-9a-f]{14}$")

    class Packet(val ttl: Int, val tag: ByteArray, val id: String, val sealed: ByteArray) {
        fun bytes(): ByteArray = ByteBuffer.allocate(HEAD + sealed.size).put('F'.code.toByte()).put('S'.code.toByte()).put(VERSION)
            .put(ttl.coerceIn(0, 127).toByte()).put(tag).put(hex(id)).put(sealed).array()

        /** The same bytes one hop further. */
        fun next() = Packet(ttl - 1, tag, id, sealed)

        val tagHex get() = tag.joinToString("") { "%02x".format(it) }

        fun open(key: ByteArray): SosMsg? = try {
            if (tagHex != SosCrypto.tag(key)) null else {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(hex(id), tag)))
                body(id, c.doFinal(sealed), ttl)
            }
        } catch (_: Exception) { null }
    }

    /** Whether a message can travel as a shout (voice is too big; ids from other channels have another shape). */
    fun fits(m: SosMsg) = m.kind != "voice" && HEX14.matches(m.id) && m.kind in KINDS

    fun seal(key: ByteArray, m: SosMsg, maxBytes: Int = MAX_BYTES): Packet? {
        if (!fits(m)) return null
        val tag = hex(SosCrypto.tag(key))
        val room = maxBytes - HEAD - MAC
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(hex(m.id), tag)))
        return Packet(m.ttl, tag, m.id, c.doFinal(plain(m, room)))
    }

    fun read(b: ByteArray?): Packet? {
        if (b == null || b.size < HEAD + MAC || b[0] != 'F'.code.toByte() || b[1] != 'S'.code.toByte() || b[2] != VERSION) return null
        val tag = b.copyOfRange(4, 8)
        val id = b.copyOfRange(8, 15).joinToString("") { "%02x".format(it) }
        return Packet(b[3].toInt().coerceIn(0, SOS_TTL), tag, id, b.copyOfRange(HEAD, b.size))
    }

    private fun nonce(id: ByteArray, tag: ByteArray) = id + tag + byteArrayOf(VERSION)

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** kind(1) time in seconds(4) flags(1) [lat(4) lon(4) acc(2)] nameLen(1) name text */
    private fun plain(m: SosMsg, room: Int): ByteArray {
        val who = cut(m.who, 40)
        val pos = m.lat != null && m.lon != null
        val fixed = 6 + (if (pos) 10 else 0) + 1 + who.size
        val text = cut(m.text, (room - fixed).coerceAtLeast(0))
        val bb = ByteBuffer.allocate(fixed + text.size)
        bb.put(KINDS.indexOf(m.kind).toByte()).putInt((m.at / 1000).toInt()).put(if (pos) 1 else 0)
        if (pos) bb.putInt((m.lat!! * 1e7).toInt()).putInt((m.lon!! * 1e7).toInt()).putShort(m.acc.coerceIn(0, 32767).toShort())
        bb.put(who.size.toByte()).put(who).put(text)
        return bb.array()
    }

    private fun body(id: String, p: ByteArray, ttl: Int): SosMsg? {
        val bb = ByteBuffer.wrap(p)
        val kind = KINDS.getOrNull(bb.get().toInt()) ?: return null
        val at = (bb.int.toLong() and 0xFFFFFFFFL) * 1000
        val pos = bb.get().toInt() == 1
        var lat: Double? = null; var lon: Double? = null; var acc = 0
        if (pos) { lat = bb.int / 1e7; lon = bb.int / 1e7; acc = bb.short.toInt() }
        val wl = bb.get().toInt() and 0xFF
        val who = String(ByteArray(wl).also { bb.get(it) }, Charsets.UTF_8)
        val text = String(ByteArray(bb.remaining()).also { bb.get(it) }, Charsets.UTF_8)
        return SosMsg(id, who, kind, text, lat, lon, acc, at, ttl)
    }

    /** UTF-8 bytes of [s], cut at a whole character so it fits [max] bytes. */
    private fun cut(s: String, max: Int): ByteArray {
        var t = s
        while (t.toByteArray(Charsets.UTF_8).size > max) t = t.dropLast(1)
        return t.toByteArray(Charsets.UTF_8)
    }
}
