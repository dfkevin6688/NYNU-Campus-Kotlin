package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LaundrySunshineTest {
    @Test fun unitsRemainDistinctAndNumbersAreNotListIndices() {
        val names = listOf("东区-7B5楼2", "东区-7A5楼10", "东区-7A5楼3", "东区-7A2楼5")
        val rows = laundryNearbyRows("东区 7号楼", false, JSONArray().apply {
            names.forEachIndexed { i, name -> put(JSONObject().put("id", i + 1).put("name", name)) }
        })
        val groups = laundrySections(rows.reversed(), false)
        assertEquals(listOf("7A", "7A", "7B"), groups.map { it.unit })
        assertEquals(listOf("2", "5", "5"), groups.map { it.floor })
        assertEquals(listOf("3号机", "10号机"), groups[1].rows.map { it.point })
        assertEquals(names.first(), groups.last().rows.single().name)
    }

    @Test fun queueTimeAndMissingDataAreNotCountdowns() {
        listOf("预计等 2 分钟", "状态待确认", "剩余 0 分钟", "暂无可查设备").forEach {
            assertEquals(WasherScene.Unknown, washerScene(it))
        }
        assertEquals(WasherScene.Free, washerScene("空闲"))
        assertEquals(WasherScene.Busy, washerScene("占用"))
        assertEquals(WasherScene.Busy, washerScene("剩余 23 分钟"))
        assertEquals(WasherScene.Soon, washerScene("剩余 5 分钟"))
        assertEquals(WasherScene.Offline, washerScene("离线"))
        assertEquals(WasherScene.Fault, washerScene("故障"))
        assertEquals(WasherScene.Busy, washerScene("所在洗衣房 · 占用"))
        assertEquals(WasherScene.Free, washerScene("所在洗衣房 · 空闲"))
        assertEquals(WasherScene.Busy, washerScene("空闲 0 占用 1"))
        assertEquals(WasherScene.Free, washerScene("空闲 1 占用 1"))
    }
}
