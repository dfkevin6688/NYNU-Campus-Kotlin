package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerPoint

/**
 * Synthetic fixture shaped like the three WebView keys written by v0.6.1's power page.
 * Exercises the actual MeterCache handoff after the caller supplies those values;
 * does not assert Android/WebView will supply them after a signed same-package upgrade.
 */
class LegacyPowerUpgradeTest {
    private val room = "nynu-power-room"
    private val reading = "nynu-power-reading"
    private val history = "nynu-power-history"
    private val old = mapOf(
        room to """{"areaId":"77","areaName":"合成校区","buildId":"88","buildName":"合成楼","compCode":"9","roomId":"0001","roomName":"合成房间","floor":"1","savedAt":1000000}""",
        reading to """{"power":"24.80","at":1200000}""",
        history to """{"v":1,"points":[{"t":999999,"p":60},{"t":1000000,"p":27.1},{"t":1200000,"p":24.8}]}""",
    )
    private val nativeKey = "meter.synthetic-upgrade.77:88:0001"

    // Same projection as power-page.js -> ServiceActivity.dormCache; only the Kotlin
    // import below is under test. The old browser values and the new store are fakes.
    private fun payload(source: Map<String, String>) = JSONObject()
        .put("reading", JSONObject(source.getValue(reading)))
        .put("points", JSONObject(source.getValue(history)).getJSONArray("points"))
        .toString()

    private fun meter(
        disk: Map<String, String>, sink: (String, String) -> Boolean,
    ) = MeterCache("synthetic-upgrade", disk::get) { key, value ->
        assertEquals(nativeKey, key)
        assertFalse("Legacy keys must not be rewritten by migration", key in old)
        sink(key, value)
    }

    @Test fun failedFirstWriteLeavesTheOldSnapshotAvailableAndRetryImportsOnlyThisRoom() {
        val disk = old.toMutableMap()
        var writes = 0
        val rejected = meter(disk) { _, _ -> writes++; false }
        assertEquals("", rejected.update("load", disk.getValue(room), payload(disk)))
        assertEquals(old, disk)
        val restarted = meter(disk) { key, value -> writes++; disk[key] = value; true }

        val saved = restarted.update("load", disk.getValue(room), payload(disk))
        val decoded = PowerLedger.restore(JSONObject(saved))
        assertEquals(PowerPoint(1200000, 24.8), decoded.last)
        assertEquals(listOf(PowerPoint(1000000, 27.1), PowerPoint(1200000, 24.8)), decoded.points)
        assertEquals(2, writes)
        assertEquals(saved, disk[nativeKey])
        assertEquals(old, disk.filterKeys { it in old })
    }

    @Test fun reopeningDoesNotReimportOverANewerNativeReadingOrDuplicateTheHistory() {
        val disk = old.toMutableMap()
        var writes = 0
        fun restart() = meter(disk) { key, value -> writes++; disk[key] = value; true }
        val first = restart()
        first.update("load", disk.getValue(room), payload(disk))
        val newest = first.update("record", disk.getValue(room), """{"power":"21.40","at":1300000}""")
        assertTrue(newest.isNotBlank())
        repeat(3) {
            assertEquals(newest, restart().update("load", disk.getValue(room), payload(disk)))
        }
        val decoded = PowerLedger.restore(JSONObject(newest))
        assertEquals(PowerPoint(1300000, 21.4), decoded.last)
        assertEquals(listOf(1000000L, 1200000L, 1300000L), decoded.points.map { it.at })
        assertEquals(2, writes)
        assertEquals(old, disk.filterKeys { it in old })
    }
}
