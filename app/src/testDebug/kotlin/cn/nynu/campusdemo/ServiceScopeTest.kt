package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.ownsServiceEpoch

import org.junit.Assert.*
import org.junit.Test

class ServiceScopeTest {
    @Test fun callbacksRequireTrackedEpochEvenWhenNoLogoutIsRunning() {
        assertTrue(ownsServiceEpoch("scope-a", "scope-a", false))
        assertFalse(ownsServiceEpoch("", "", false))
        assertFalse(ownsServiceEpoch("scope-a", null, false))
        assertFalse(ownsServiceEpoch("scope-a", "scope-b", false))
    }

    @Test fun logoutBlocksStillPersistedEpochAndReopeningCannotReuseIt() {
        assertFalse(ownsServiceEpoch("scope-a", "scope-a", true))
        assertFalse(ownsServiceEpoch("scope-a", "scope-b", false))
        assertTrue(ownsServiceEpoch("scope-b", "scope-b", false))
    }
}
