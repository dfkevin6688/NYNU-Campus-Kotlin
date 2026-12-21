package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.PowerLedger
import cn.nynu.campusdemo.PowerPoint
import cn.nynu.campusdemo.nativeDormScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 宿主接线小工具测试：首页摘要键/值与旧 `publishNativePower` 一致，无读数/非法作用域不写。 */
class PowerNativeWiringTest {
    private val reading = PowerLedger(PowerPoint(1_000L, 45.0), listOf(PowerPoint(1_000L, 45.0)))

    @Test
    fun homeSummaryUsesExistingScopedKeyAndFormattedReading() {
        val entry = requireNotNull(powerHomeSummary("owner-1", "epoch-1", roomSelected = true, ledger = reading))
        assertEquals(nativeDormScope("owner-1", "epoch-1") + ".summary", entry.first)
        assertEquals("45.00", entry.second)
    }

    @Test
    fun homeSummaryRequiresSelectedRoomAndValidScopeAndClearsWithoutReading() {
        assertNull(powerHomeSummary("owner-1", "epoch-1", roomSelected = false, ledger = reading))
        val cleared = requireNotNull(powerHomeSummary("owner-1", "epoch-1", roomSelected = true, ledger = null))
        assertEquals(nativeDormScope("owner-1", "epoch-1") + ".summary", cleared.first)
        assertEquals("", cleared.second)
        val emptyLedger = requireNotNull(powerHomeSummary("owner-1", "epoch-1", true, PowerLedger(null, emptyList())))
        assertEquals("", emptyLedger.second)
        assertNull(powerHomeSummary("", "epoch-1", roomSelected = true, ledger = reading))
        assertNull(powerHomeSummary("owner-1", "", roomSelected = true, ledger = reading))
    }
}
