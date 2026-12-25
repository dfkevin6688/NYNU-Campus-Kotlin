package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerLoginReusePolicyTest {
    @Test
    fun existingWebViewSessionWinsWithoutReadingSavedAccount() {
        assertEquals(
            PowerLoginReusePolicy.Source.WebViewSession,
            PowerLoginReusePolicy.source(
                hasWebViewSession = true,
                requestedAccount = "student-1",
                savedOwner = "student-1",
                savedSecret = "available",
            ),
        )
    }

    @Test
    fun matchingSavedAccountIsUsedOnlyWhenASecretIsAvailable() {
        assertEquals(
            PowerLoginReusePolicy.Source.SavedAccount,
            PowerLoginReusePolicy.source(false, "student-1", "student-1", "available"),
        )
        assertEquals(
            PowerLoginReusePolicy.Source.InteractiveLoginRequired,
            PowerLoginReusePolicy.source(false, "student-1", "student-1", ""),
        )
    }

    @Test
    fun mismatchedOrMissingSavedAccountRequiresForegroundInteraction() {
        assertEquals(
            PowerLoginReusePolicy.Source.InteractiveLoginRequired,
            PowerLoginReusePolicy.source(false, "student-1", "student-2", "available"),
        )
        assertEquals(
            PowerLoginReusePolicy.Source.InteractiveLoginRequired,
            PowerLoginReusePolicy.source(false, "student-1", null, null),
        )
    }
}
