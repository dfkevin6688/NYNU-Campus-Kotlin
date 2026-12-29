package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.profile.ProfileInfo
import cn.nynu.campusdemo.feature.profile.maskedProfileId

class ProfileInfoTest {
    private val signedIn = ProfileInfo("示例", "00123456789", "已登录", connected = true)

    @Test fun studentIdIsMaskedEvenForShortOrUnusualLogins() {
        assertEquals("00•••••••89", maskedProfileId(signedIn.owner))
        assertEquals("••••", maskedProfileId("abcd"))
        assertEquals("99••••••••99", maskedProfileId("9".repeat(40)))
    }

    @Test fun accountDestinationSurvivesRecreationWithoutReplayingSyncCommands() {
        for (restored in listOf(false, true)) {
            assertEquals("account", learningStartupCommand(LEARNING_ACCOUNT_DESTINATION, restored))
            assertEquals(null, learningStartupCommand(null, restored))
        }
        for (command in listOf("sync", "scope", "full")) {
            assertEquals(command, learningStartupCommand(command, false))
            assertEquals(null, learningStartupCommand(command, true))
        }
    }

    @Test fun cachedLearningConnectionDoesNotMeanAuthenticationIsCurrent() {
        assertTrue(signedIn.learningReady)
        val expired = signedIn.copy(authRequired = true)
        assertEquals("需验证", expired.learningStatus)
        assertFalse(expired.learningReady)
        assertFalse(signedIn.copy(connected = false).learningReady)
        assertFalse(signedIn.copy(opening = true).learningReady)
    }
}
