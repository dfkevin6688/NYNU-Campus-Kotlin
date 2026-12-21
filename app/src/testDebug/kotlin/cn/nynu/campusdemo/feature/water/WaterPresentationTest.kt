package cn.nynu.campusdemo.feature.water

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class WaterPresentationTest {
    @Test fun explicitRemarkOverridesMachineSuffix() {
        val device = WaterFav("123452", "西区11号6楼西1").copy(label = "常用2")
        assertEquals("热水", waterTemperature(device.deviceName, device.label))
        assertEquals("冷水", waterTemperature(device.deviceName, "宿舍冷"))
        assertEquals("热水", waterTemperature("东2", "热水机"))
        assertEquals("冷水", waterTemperature("", "冷水"))
        assertEquals("热水", waterTemperature("西1", "冷热都有"))
        assertEquals("冷水", waterTemperature("西区11号6楼西2 "))
        assertNull(waterTemperature("西区11号楼"))
        assertNull(waterTemperature(""))
    }

    @Test fun onlyAnAuthorizedRunningMachineShowsAStream() {
        val selected = WaterNativeState(did = "demo", online = 1, running = 1)
        assertEquals(false, selected.dispensing)
        val ready = selected.copy(authorized = true, running = 99)
        assertEquals(false, ready.dispensing)
        assertEquals(true, ready.copy(running = 1).dispensing)
        assertEquals(false, ready.copy(running = 1, online = 0).dispensing)
    }

    @Test fun resultOnlyAppearsAfterObservedEndAndPrioritizesMeasuredAmount() {
        val state = WaterNativeState(did = "demo", estimatedLiters = .268)
        assertNull(state.finishedVolume())
        val ended = state.copy(pourEnded = true)
        assertEquals("约 0.27 L", ended.finishedVolume())
        assertEquals("0.42 L", ended.copy(measuredMl = 420).finishedVolume())
        assertNull(ended.copy(estimatedLiters = null).finishedVolume())
        assertNull(ended.copy(authorized = true).finishedVolume())
    }

    @Test fun missingPointsAreNotShownAsZero() {
        assertNull(waterCardPoints(null))
        assertNull(waterCardPoints(-1))
        assertEquals("0", waterCardPoints(0))
        assertEquals("25", waterCardPoints(25))
    }

    @Test fun displayEstimateRequiresReadingsAndKeepsTheSessionPeak() {
        assertNull(estimatedWaterLiters(null, 1.0, null))
        assertNull(estimatedWaterLiters(1.0, Double.NaN, null))
        assertNull(estimatedWaterLiters(1.0, 0.8, null))
        assertEquals(0.5, requireNotNull(estimatedWaterLiters(1.0, 1.5, null)), 0.0001)
        assertEquals(0.5, requireNotNull(estimatedWaterLiters(1.0, 1.2, 0.5)), 0.0001)
    }

    private val midnight = Instant.parse("2026-12-16T16:00:00Z").toEpochMilli()
    private val row = WaterBillRow("b", "¥0.00", "00:00", "记录信息", midnight)

    @Test fun groupsByShanghaiDayAndKeepsUnknownDatesSeparate() {
        val sameDay = row.copy(id = "later", millis = midnight + 60_000)
        val groups = waterReceiptGroups(listOf(sameDay, row, row.copy(millis = midnight - 1), row.copy(millis = 0)))
        assertEquals(listOf(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 16), null), groups.keys.toList())
        assertEquals(listOf(sameDay, row), groups.values.first())
    }

    @Test fun simplifiesOnlyTheRecognizedMachineEnvelope() {
        assertEquals("西区11号楼 · 6楼西1", waterReceiptTitle("水控/直饮机设备(西区11号6楼西1)消费"))
        assertEquals("西区11号楼 · 6楼西2", waterReceiptTitle("水控/直饮机设备（西区11号楼6楼西2）消费"))
        assertEquals("东区7号楼 · 2楼南3", waterReceiptTitle("水控/直饮机设备(东区7号2楼南3)消费"))
    }

    @Test fun keepsUnknownProviderMessagesIntact() {
        listOf(
            "水控/直饮机设备(宿舍楼一楼东侧)消费",
            "水控/直饮机设备(西区11号6楼西1）消费",
            "水控/直饮机设备(西区11号6楼西1)退款",
            "补录 水控/直饮机设备(西区11号6楼西1)消费",
            "  未知的服务记录  ",
        ).forEach { assertEquals(it, waterReceiptTitle(it)) }
        assertEquals("饮水消费", waterReceiptTitle(""))
    }
}
