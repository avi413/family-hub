package il.family.hub.sched

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InviteTest {
    private val code = "ABCDEFGH23-JKLMNP45"

    @Test fun codeAlone() {
        assertEquals(code, inviteCode(code))
        assertEquals(code, inviteCode("  ${code.lowercase()} \n"))
    }

    @Test fun wholeMessage() = assertEquals(
        code,
        inviteCode("הוזמנת להצטרף\n1. מתקינים: https://github.com/someone/family-hub-releases/releases/download/latest/family-hub-lite.apk\n2. נכנסים\n$code")
    )

    @Test fun nothingThere() {
        assertNull(inviteCode(""))
        assertNull(inviteCode("https://github.com/someone/family-hub-releases/releases/download/latest/family-hub-lite.apk"))
        assertNull(inviteCode("שלום 050-1234567"))
    }
}
