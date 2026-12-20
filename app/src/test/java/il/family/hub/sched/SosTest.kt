package il.family.hub.sched

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SosTest {
    private val m = SosMsg("a1", "נועה", "ok", "בבית של סבתא", 32.01234, 34.77891, 12, 1_000_000L)

    @Test fun jsonRoundTrip() {
        assertEquals(m, sosFromJson(m.toJson()))
        assertNull(sosFromJson("""{"id":"x","who":"y","kind":"evil","at":1}"""))
        assertEquals(m.copy(ttl = 0), sosFromMap(m.toMap()))
    }

    @Test fun onlyTheFamilyKeyOpensAMessage() {
        val key = SosCrypto.newKey()
        val sealed = SosCrypto.seal(key, m.toJson().toByteArray())
        assertArrayEquals(m.toJson().toByteArray(), SosCrypto.open(key, sealed))
        assertNull(SosCrypto.open(SosCrypto.newKey(), sealed))
        sealed[20] = (sealed[20] + 1).toByte()
        assertNull(SosCrypto.open(key, sealed)) // changed on the way
        assertEquals(SosCrypto.tag(key), SosCrypto.tag(key.copyOf()))
        assertEquals(8, SosCrypto.tag(key).length)
    }

    @Test fun anyPhoneRelaysOnlyTheFamilyReads() {
        val key = SosCrypto.newKey()
        val e = SosEnvelope.read(SosEnvelope.seal(key, m).bytes())!!
        assertEquals(m.id, e.id)
        assertEquals(SosCrypto.tag(key), e.tag)
        assertEquals(m.copy(ttl = SOS_TTL - 1), SosEnvelope.read(e.next().bytes())!!.open(key))
        assertNull(e.open(SosCrypto.newKey())) // another family passes it on but cannot read it
        assertNull(SosEnvelope.read("junk".toByteArray()))
    }

    @Test fun eachMessageOnce() {
        val r = SosRouter(max = 2)
        assertTrue(r.first("a")); assertFalse(r.first("a"))
        assertTrue(r.first("b")); assertTrue(r.first("c")); assertTrue(r.first("a")) // forgotten after max
    }

    @Test fun newestStateAndPositionPerPerson() {
        val s = sosStatuses(
            listOf(
                m, m.copy(id = "a2", kind = "help", lat = null, lon = null, at = 2_000_000L, text = ""),
                SosMsg("b1", "אבא", "ask", at = 3_000_000L), SosMsg("b2", "אבא", "seen", "a2", at = 3_100_000L)
            )
        )
        val n = s.getValue("נועה")
        assertEquals("help", n.state)
        assertEquals(32.01234, n.lat!!, 1e-9)
        assertEquals("בבית של סבתא", n.text)
        assertFalse("אבא" in s)
    }

    @Test fun theNewestMeetingPointCounts() {
        val a = SosMsg("m1", "אבא", "meet", "ליד הבמה", 32.1, 34.8, 0, 1_000L)
        val b = a.copy(id = "m2", text = "בכניסה", at = 2_000L)
        assertEquals("בכניסה", latestMeet(listOf(a, b, m), 3_000L)!!.text)
        assertNull(latestMeet(listOf(a), 1_000L + 25 * 3_600_000L))
        assertFalse("אבא" in sosStatuses(listOf(a)))
    }

    @Test fun distanceAndDirection() {
        // About 1.1 km north, then east.
        val d = distanceM(32.0, 34.8, 32.01, 34.8)
        assertEquals(1112.0, d, 5.0)
        assertEquals("צפון", directionHe(bearingDeg(32.0, 34.8, 32.01, 34.8)))
        assertEquals("מזרח", directionHe(bearingDeg(32.0, 34.8, 32.0, 34.81)))
        assertEquals("צפון-מערב", directionHe(bearingDeg(32.0, 34.8, 32.01, 34.79)))
        assertEquals("350 מ׳", distanceHe(347.0))
        assertEquals("1.1 ק״מ", distanceHe(d))
    }

    @Test fun smsGoesAndComesBack() {
        val sms = sosSms(m)
        assertTrue(sms.startsWith("🆘 נועה: אני בסדר. בבית של סבתא."))
        val back = sosFromSms("הודעה: $sms", 5_000L)
        assertNotNull(back)
        assertEquals("ok", back!!.kind)
        assertEquals("נועה", back.who)
        assertEquals("בבית של סבתא", back.text)
        assertEquals(34.77891, back.lon!!, 1e-6)
        assertEquals(12, back.acc)
        assertEquals("help", sosFromSms(sosSms(m.copy(kind = "help", text = "")), 1L)!!.kind)
        assertNull(sosFromSms("סתם הודעה", 1L))
    }

    @Test fun voiceTravelsWithItsRecording() {
        val v = m.copy(kind = "voice", text = "🎙 הודעה קולית (0:08)", audio = "AAEC")
        val back = sosFromJson(v.toJson())!!
        assertEquals("voice", back.kind)
        assertEquals("AAEC", back.audio)
        assertEquals("", sosFromJson(m.toJson())!!.audio)
        assertTrue("audio" !in v.toMap())
        assertEquals(8, voiceSecOf(v.text))
        assertEquals(75, voiceSecOf("x (1:15)"))
        assertEquals(0, voiceSecOf("בלי אורך"))
        val key = SosCrypto.newKey()
        assertEquals("AAEC", SosEnvelope.read(SosEnvelope.seal(key, v).bytes())!!.open(key)!!.audio)
    }
}

class SosDeliveryTest {
    @org.junit.Test fun deliveryListsWhoGotIt() {
        val d = deliveryOf(setOf("אינטרנט", "דנה"), listOf("דנה", "רון"))
        org.junit.Assert.assertTrue(d.internet)
        org.junit.Assert.assertEquals(listOf("דנה"), d.reached)
        org.junit.Assert.assertEquals(listOf("רון"), d.missing)
    }
    @org.junit.Test fun nobodyReachedWhenNothingConfirmed() {
        org.junit.Assert.assertTrue(deliveryOf(emptySet(), listOf("דנה")).nobody)
    }
    @org.junit.Test fun reachUsesConnectionOrRecentMessage() {
        val m = SosMsg(id = "a", who = "רון", kind = "ok", at = 1_000L)
        val r = reachOf(listOf("דנה", "רון", "מיה"), listOf("דנה"), listOf(m), 2_000L)
        org.junit.Assert.assertTrue(r[0].connected)
        org.junit.Assert.assertEquals(1_000L, r[1].heardAt)
        org.junit.Assert.assertEquals(0L, r[2].heardAt)
    }
}

class SosCalmTest {
    private fun m(kind: String, at: Long) = SosMsg(id = kind + at, who = "דנה", kind = kind, at = at)
    private val now = 10 * 3_600_000L
    @org.junit.Test fun quietFamilyIsCalm() = org.junit.Assert.assertTrue(isCalm(listOf(m("ok", now - 40 * 60_000L), m("loc", now - 60_000L)), now))
    @org.junit.Test fun recentMessageIsNotCalm() = org.junit.Assert.assertFalse(isCalm(listOf(m("ok", now - 10 * 60_000L)), now))
    @org.junit.Test fun helpKeepsItOpenForHours() = org.junit.Assert.assertFalse(isCalm(listOf(m("help", now - 2 * 3_600_000L)), now))
    @org.junit.Test fun oldHelpIsForgotten() = org.junit.Assert.assertTrue(isCalm(listOf(m("help", now - 4 * 3_600_000L)), now))
}

class SosSenderTest {
    private val family = listOf("050-123 4567", "+972 52-765-4321")
    @org.junit.Test fun familyNumberIsTrustedInAnyFormat() {
        org.junit.Assert.assertTrue(sosSenderOk("+972501234567", family))
        org.junit.Assert.assertTrue(sosSenderOk("0527654321", family))
    }
    @org.junit.Test fun strangerIsNot() = org.junit.Assert.assertFalse(sosSenderOk("0541112222", family))
    @org.junit.Test fun emptyOrShortSenderIsNot() {
        org.junit.Assert.assertFalse(sosSenderOk("", family))
        org.junit.Assert.assertFalse(sosSenderOk("123", listOf("123")))
    }
    @org.junit.Test fun nameOfAnAppIsNot() = org.junit.Assert.assertFalse(sosSenderOk("WhatsApp", family))
    @org.junit.Test fun handSharedTextIsTrusted() {
        org.junit.Assert.assertTrue(sosSenderOk("שיתוף", emptyList()))
        org.junit.Assert.assertTrue(sosSenderOk("ידני", emptyList()))
    }
}
