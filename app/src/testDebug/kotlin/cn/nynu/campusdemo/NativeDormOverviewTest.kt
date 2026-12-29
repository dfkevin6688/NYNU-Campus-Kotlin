package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormCompatibility
import cn.nynu.campusdemo.feature.power.NativeDormRefresh
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.presentNativeDormOverview

class NativeDormOverviewTest {
    private val reading = PowerPoint(100L, 12.5)
    private val ledger = PowerLedger(reading, listOf(reading))
    private val display = NativeDormRefresh.Display(room = "Fixture room", ledger = ledger)
    private val ready = NativeDormCompatibility(busy = false, issue = "")

    @Test fun scopedLocalReadingRendersWithoutGivingAnyActionOrLegacyHint() {
        val result = checkNotNull(presentNativeDormOverview(true, true, display, null, "ignored"))
        assertSame(ledger, result.display.ledger)
        assertFalse(result.actionsReady)
        assertFalse(result.compatibilityBusy)
        assertEquals("", result.compatibilityIssue)
    }

    @Test fun localViewStillWaitsIfThereIsNoReadingAndTheCompatibilityPageIsNotReady() {
        assertNull(presentNativeDormOverview(true, true, display.copy(ledger = PowerLedger(null, emptyList())), null, ""))
        assertNull(presentNativeDormOverview(true, false, display, null, ""))
        assertNull(presentNativeDormOverview(false, true, display, ready, ""))
    }

    @Test fun readyFreshRoomKeepsSelectionButCannotShowADifferentBinding() {
        val result = checkNotNull(presentNativeDormOverview(true, false, display, ready, ""))
        assertNull(result.display.ledger)
        assertNull(result.display.room)
        assertTrue(result.actionsReady)
    }

    @Test fun coordinationUsesOnlyBusyAndIssueFromTheWireWithoutOwningTheLedger() {
        val wire = JSONObject().put("busy", true).put("issue", "  previous issue  ")
            .put("room", "different").put("power", 999).put("history", listOf(999))
        val compatibility = NativeDormCompatibility.from(wire)
        val result = checkNotNull(presentNativeDormOverview(true, true, display, compatibility, ""))
        assertSame(ledger, result.display.ledger)
        assertTrue(result.actionsReady)
        assertTrue(result.compatibilityBusy)
        assertEquals("previous issue", result.compatibilityIssue)
        assertEquals("legacy hint",
            presentNativeDormOverview(true, true, display, compatibility, "legacy hint")?.compatibilityIssue)
    }

    @Test fun renderedLedgerLeaseChecksRawBindingAndExactPageRevisionAfterNewerCache() {
        val page = Any()
        fun raw(room: String) = JSONObject().put("areaId", "1").put("areaName", "A")
            .put("buildId", "2").put("buildName", "B").put("roomId", room)
            .put("roomName", "Fixture").toString()
        val old = raw("3")
        val current = raw("4")
        val refresh = NativeDormRefresh<Any>({}, { 100L })
        refresh.acceptCache(page, 7L, old, "load", MeterCache.Snapshot(ledger.json(), ledger, 1L))
        assertTrue(refresh.displaysCurrentBinding(page, 7L) { it == old })
        assertFalse(refresh.displaysCurrentBinding(page, 7L) { it == current })
        assertFalse(refresh.displaysCurrentBinding(Any(), 7L) { it == old })
        assertFalse(refresh.displaysCurrentBinding(page, 8L) { it == old })
        refresh.acceptCache(page, 7L, current, "load", MeterCache.Snapshot(ledger.json(), ledger, 3L))
        refresh.acceptCache(page, 7L, old, "load", MeterCache.Snapshot(ledger.json(), ledger, 2L))
        assertTrue(refresh.displaysCurrentBinding(page, 7L) { it == current })
        assertFalse(refresh.displaysCurrentBinding(page, 7L) { it == old })
        refresh.clear()
        assertFalse(refresh.displaysCurrentBinding(page, 7L) { it == current })
    }
}
