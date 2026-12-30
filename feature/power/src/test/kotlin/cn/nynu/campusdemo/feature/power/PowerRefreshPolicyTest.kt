package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.core.model.campusZone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the extracted power entry-refresh / issue policy. */
class PowerRefreshPolicyTest {
    @Test fun entryRefreshDueAllowsFailureRetryAndSkipsSuccessfulReadForTheLocalDay() {
        val now = java.time.LocalDateTime.parse("2026-01-10T12:00")
            .atZone(cn.nynu.campusdemo.core.model.campusZone).toInstant().toEpochMilli()
        val yesterday = now - 24 * 60 * 60 * 1000L
        val hour = 60 * 60 * 1000L
        assertTrue(PowerRefreshPolicy.entryRefreshDue(null, yesterday, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(0L, 0L, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(now - hour, yesterday, now))
        assertFalse(PowerRefreshPolicy.entryRefreshDue(now - hour, now, now))
        assertTrue(PowerRefreshPolicy.entryRefreshDue(now - PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS, 0L, now))
        assertFalse(PowerRefreshPolicy.entryRefreshDue(0L, now - PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS, now))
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
