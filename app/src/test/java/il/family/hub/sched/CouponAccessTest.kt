package il.family.hub.sched

import il.family.hub.data.ALL_VIEWERS
import il.family.hub.data.Coupon
import il.family.hub.data.visibleTo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CouponAccessTest {
    private fun c(owner: String = "", viewers: String = "") =
        Coupon(store = "s", code = "1", initialAmount = null, remaining = null, expiry = null, rawText = "", hash = "h", createdAt = 0, ownerUid = owner, viewers = viewers)

    @Test fun parentsSeeEverything() = assertTrue(c(owner = "KID").visibleTo(true, "MOM"))

    @Test fun aChildSeesWhatTheyAdded() = assertTrue(c(owner = "KID").visibleTo(false, "KID"))

    @Test fun aChildDoesNotSeeOthersVouchers() {
        assertFalse(c().visibleTo(false, "KID"))
        assertFalse(c(owner = "OTHER", viewers = "SIS").visibleTo(false, "KID"))
        assertFalse(c().visibleTo(false, ""))
    }

    @Test fun sharedByAParent() {
        assertTrue(c(viewers = "SIS,KID").visibleTo(false, "KID"))
        assertTrue(c(viewers = ALL_VIEWERS).visibleTo(false, "KID"))
    }
}
