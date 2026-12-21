package il.family.hub.sched

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShoutTest {
    private val key = SosCrypto.newKey()
    private val m = SosMsg("0123456789abcd", "נועה", "help", "ליד השער הצפוני", 32.0123456, 34.7789123, 12, 1_766_000_000_000L, 5)

    @Test fun roundTrip() {
        val b = ShoutCodec.seal(key, m)!!.bytes()
        assertTrue(b.size <= ShoutCodec.MAX_BYTES)
        val back = ShoutCodec.read(b)!!.open(key)!!
        assertEquals(m.id, back.id); assertEquals(m.who, back.who); assertEquals(m.kind, back.kind); assertEquals(m.text, back.text)
        assertEquals(m.at, back.at); assertEquals(m.ttl, back.ttl); assertEquals(m.acc, back.acc)
        assertEquals(m.lat!!, back.lat!!, 1e-6); assertEquals(m.lon!!, back.lon!!, 1e-6)
    }

    @Test fun onlyTheFamilyOpensIt() {
        val p = ShoutCodec.read(ShoutCodec.seal(key, m)!!.bytes())!!
        assertNull(p.open(SosCrypto.newKey()))
        // A relay passes the very same sealed bytes on, one hop less, and the family still opens it.
        val next = ShoutCodec.read(p.next().bytes())!!
        assertEquals(4, next.open(key)!!.ttl)
    }

    @Test fun aChangedByteIsRefused() {
        val b = ShoutCodec.seal(key, m)!!.bytes()
        b[b.size - 3] = (b[b.size - 3].toInt() xor 1).toByte()
        assertNull(ShoutCodec.read(b)!!.open(key))
    }

    @Test fun aChatMessageTravelsWithItsChatId() {
        val doc = "AbCdEfGhIjKlMnOpQrSt"
        val c = SosMsg(chatMeshId(doc), "אבא", "chat", chatOut(doc, "אני בדרך"), at = 1_700_000_000_000L, ttl = 5)
        assertEquals(chatMeshId(doc), chatMeshId(doc))
        assertEquals(14, c.id.length)
        val back = ShoutCodec.read(ShoutCodec.seal(key, c)!!.bytes())!!.open(key)!!
        assertEquals("chat", back.kind)
        assertEquals(doc to "אני בדרך", chatIn(back.text))
        assertNull(chatIn("בלי מזהה"))
    }

    @Test fun longTextIsCutToFit() {
        val long = m.copy(text = "א".repeat(300))
        val b = ShoutCodec.seal(key, long, 120)!!.bytes()
        assertTrue(b.size <= 120)
        assertTrue(ShoutCodec.read(b)!!.open(key)!!.text.startsWith("אאא"))
    }

    @Test fun presenceIsSmallAndOpens() {
        val here = m.copy(kind = "here", text = "", ttl = 1, lat = null, lon = null, acc = 0)
        val b = ShoutCodec.seal(key, here, 60)!!.bytes()
        assertTrue(b.size <= 60)
        assertEquals("here", ShoutCodec.read(b)!!.open(key)!!.kind)
    }

    @Test fun noPositionAndOtherShapes() {
        val ask = m.copy(kind = "ask", text = "", lat = null, lon = null)
        val back = ShoutCodec.read(ShoutCodec.seal(key, ask)!!.bytes())!!.open(key)!!
        assertNull(back.lat); assertEquals("ask", back.kind)
        assertNull(ShoutCodec.seal(key, m.copy(kind = "voice")))
        assertNull(ShoutCodec.seal(key, m.copy(id = "sms-12")))
        assertNull(ShoutCodec.read("FH0".toByteArray()))
        assertNotNull(ShoutCodec.read(ShoutCodec.seal(key, m)!!.bytes()))
    }
}
