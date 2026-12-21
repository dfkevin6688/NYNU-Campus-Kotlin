package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test

class SchoolSavedRenewalPolicyTest {
    @Test fun onlyOneRenewalAndNeverAfterUsingPassword() {
        for (mask in 0..15) {
            val saved = (mask and 1) != 0
            val retried = (mask and 2) != 0
            val loaded = (mask and 4) != 0
            val submitted = (mask and 8) != 0
            assertEquals(mask == 1, SchoolLoginPolicy.mayRenewSavedSession(saved, retried, loaded, submitted))
        }
    }
}
