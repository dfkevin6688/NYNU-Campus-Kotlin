package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormChoice
import cn.nynu.campusdemo.feature.power.DormDirectory
import cn.nynu.campusdemo.feature.power.LegacyDormSelection
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormBinding
import cn.nynu.campusdemo.feature.power.NativeDormPreference
import cn.nynu.campusdemo.feature.power.nativeDormScope
import cn.nynu.campusdemo.feature.power.binding

class NativeDormPreferenceTest {
    private fun chosen(at: Long = 1000, room: String = "3"): NativeDormBinding =
        requireNotNull(NativeDormBinding.from(raw(at, room)))

    private fun raw(at: Long, room: String) =
        """{"areaId":"1","areaName":"测试校区","buildId":"2","buildName":"测试楼","roomId":"$room","roomName":"测试宿舍","compCode":"8","savedAt":$at}"""

    private val state = mutableMapOf<String, String>()
    private fun store(owner: String = "owner-1", epoch: String = "fixture-epoch", succeeds: Boolean = true) =
        NativeDormPreference(owner, epoch, state::get) { key, value ->
            if (succeeds) state[key] = value
            succeeds
        }

    @Test fun storedChoiceSurvivesRestartWithoutImportingOrQueryingAnyHistory() {
        state["nynu-power-room"] = raw(900, "9")
        assertNull(store().load())
        assertTrue(store().choose(chosen()))
        assertEquals(chosen().raw, store().load()!!.raw)
        assertEquals(raw(900, "9"), state["nynu-power-room"])
        assertTrue(state.keys.none { it.contains("owner-1") })
    }

    @Test fun otherOwnerAndOtherEpochDoNotInheritBindingOrSummaryKey() {
        assertTrue(store().choose(chosen()))
        assertNull(store(owner = "owner-2").load())
        assertNull(store(epoch = "other-epoch").load())
        assertNull(store(owner = "").load())
        assertFalse(store(owner = "").choose(chosen()))
        assertNotEquals(nativeDormScope("owner-1","fixture-epoch"), nativeDormScope("owner-2","fixture-epoch"))
    }

    @Test fun rejectedWritePreservesOldChoiceAndEmptyCorruptScopedValueFailsClosed() {
        assertTrue(store().choose(chosen()))
        assertFalse(store(succeeds = false).choose(chosen(1200, "4")))
        assertEquals(chosen().raw, store().load()!!.raw)
        state[requireNotNull(nativeDormScope("owner-1", "fixture-epoch"))] = "{broken"
        assertNull(store().load())
    }

    @Test fun bindingMustMatchMeterAndProviderCodeButDoesNotClaimOccupancy() {
        val selection = chosen()
        val request = """{"areaId":"1","buildId":"2","roomId":"3","compCode":"8"}"""
        assertTrue(selection.matches(request))
        assertFalse(selection.matches(request.replace("\"8\"", "\"9\"")))
        assertFalse(selection.matches(request.replace("\"3\"", "\"4\"")))
        assertNull(NativeDormBinding.from(raw(0, "3")))
        assertNull(NativeDormBinding.from(raw(1000, "foreign")))
        val old = JSONObject(raw(1000, "3")).apply { remove("savedAt") }
        assertNull(NativeDormBinding.from(old.toString()))
    }

    @Test fun fallbackTicketRequiresSameLiveScreenRevisionFreshPickAndCanBeUsedOnlyOnce() {
        val gate = LegacyDormSelection<Any>()
        val source = Any()
        gate.arm(source, 10, 1000, null)
        assertFalse(gate.accept(Any(), 10, chosen(), null))
        assertFalse(gate.accept(source, 11, chosen(), null))
        assertFalse(gate.accept(source, 10, chosen(900), null))
        assertTrue(gate.accept(source, 10, chosen(), null))
        assertFalse(gate.accept(source, 10, chosen(), null))
    }

    @Test fun aDelayedFallbackCannotOverwriteANewerNativeSelection() {
        val gate = LegacyDormSelection<Any>()
        val source = Any()
        val earlier = chosen(999, "4")
        val latest = chosen(1200, "5")
        gate.arm(source, 1, 1000, earlier.raw)
        assertFalse(gate.accept(source, 1, chosen(1201), latest.raw))
        assertFalse(gate.accept(source, 1, chosen(1202), earlier.raw))
        gate.arm(source, 2, 1300, latest.raw)
        gate.clear()
        assertFalse(gate.pending(source, 2, chosen(1400)))
    }

    @Test fun nativeDirectoryNeverResolvesAnotherBuildingOrAnInventedRoom() {
        val source = """{"areas":[{"id":"1","name":"测试校区"}],
            "buildings":[{"areaId":"1","buildId":"2","title":"测试楼","compCode":"8"}],
            "rooms":{"1:2":[{"roomId":"3","title":"A103"}]}}""".replace("\n", " ")
        val directory = requireNotNull(DormDirectory.parse(source))
        val bound = requireNotNull(directory.binding(DormChoice("1", "2", "3"), 1000))
        assertTrue(bound.matches("""{"areaId":"1","buildId":"2","roomId":"3","compCode":"8"}"""))
        assertNull(directory.binding(DormChoice("1", "4", "3"), 1000))
        assertNull(directory.binding(DormChoice("1", "2", "4"), 1000))
    }

    @Test fun merelyViewingSelectedHistoryNeverWritesOrImportsARecord() {
        val cache = MeterCache("fixture-epoch", state::get) { _, _ -> error("read-only must not save") }
        val saved = requireNotNull(cache.currentSnapshot(chosen().raw))
        assertNull(saved.ledger.last)
        assertTrue(saved.ledger.points.isEmpty())
        assertTrue(state.isEmpty())
    }
}
