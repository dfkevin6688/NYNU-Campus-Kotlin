package cn.nynu.campusdemo.feature.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the extracted power entry-refresh / issue policy. */
class PowerRefreshPolicyTest {
    @Test fun entryRefreshDueRequiresThirtyMinutesSinceLatestAttemptOrReading() {
        val now = 10_000_000_000L
        val hour = 60 * 60 * 1000L
        assertTrue(PowerRefreshPolicy.entryRefreshDue(null, now, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(0L, 0L, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(now - hour, now - 2 * hour, now))
        assertFalse(PowerRefreshPolicy.entryRefreshDue(now - hour, now, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(now - PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS, 0L, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(0L, now - PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS, now))
        assertFalse(PowerRefreshPolicy.entryRefreshDue(now, 0L, now))
    }

    @Test fun refreshIssueStaysQuietOnlyForEntryRefreshWithPreviousReading() {
        assertNull(PowerRefreshPolicy.refreshIssue(entryRefresh = true, hasReading = true, code = "upstream"))
        assertEquals(PowerNativeCopy.readFailure("upstream", false),
            PowerRefreshPolicy.refreshIssue(entryRefresh = true, hasReading = false, code = "upstream"))
        assertEquals(PowerNativeCopy.readFailure("login_required", true),
            PowerRefreshPolicy.refreshIssue(entryRefresh = false, hasReading = true, code = "login_required"))
        assertEquals(PowerNativeCopy.readFailure("settling", false),
            PowerRefreshPolicy.refreshIssue(entryRefresh = false, hasReading = false, code = "settling"))
    }
}
