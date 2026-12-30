package cn.nynu.campusdemo.feature.laundry

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.LaundryAvailabilityView
import cn.nynu.campusdemo.feature.laundry.laundryAvailabilityView

class LaundryAvailabilityViewTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private fun view(raw: String): LaundryAvailabilityView =
        requireNotNull(laundryAvailabilityView(JSONObject(raw), shanghai))

    @Test fun storeGroupsReuseAvailabilityLabelsAndShowOnlyApplicableWait() {
        val converted = view("""{
            "mode":"store","place":"合成楼栋","title":"设备状态",
            "rows":[{"group":true,"name":"滚筒","total":2,"free":0,"wait":8},
            {"group":true,"name":"波轮","total":3,"free":1,"wait":5}]
        }""")
        assertEquals("洗衣房", converted.status)
        assertEquals("合成楼栋", converted.place)
        assertEquals(listOf("滚筒 · 空闲 0 占用 2 · 预计等 8 分钟", "波轮 · 空闲 1 占用 2"), converted.lines)
    }

    @Test fun storeFallbackDoesNotRepeatTheLocationAndHandlesSingleAndEmptyCounts() {
        val result = view("""{"mode":"store","place":"合成楼栋","rows":[
            {"group":false,"name":"合成楼栋","total":1,"free":0},
            {"group":false,"name":"合成楼栋","total":0,"free":0},
            {"group":false,"name":"合成楼栋","total":1,"free":1}]}""")
        assertEquals(listOf("占用","暂无可查设备","空闲"), result.lines)
    }

    @Test fun closedOverridesOlderCountsAndKeepsTheLastAcceptedTimestamp() {
        val at = Instant.parse("2026-12-15T12:34:00Z").toEpochMilli()
        val payload = JSONObject().put("mode", "closed").put("updatedAt", at)
            .put("rows", JSONArray().put(JSONObject().put("free", 2).put("total", 2)))
        val result = requireNotNull(laundryAvailabilityView(payload, shanghai))
        assertEquals("已停用", result.status)
        assertEquals(listOf("每日 22:30 至次日 06:00 停止服务", "上次刷新 20:34"), result.lines)
    }

    @Test fun nearbySingleNeverGuessesRemainingTimeOrAnUnrecognizedStatus() {
        val occupied = view("""{"mode":"nearbySingle","singleStatus":"占用"}""")
        assertEquals("占用", occupied.status)
        assertEquals(listOf("U净未提供剩余时间"), occupied.lines)
        val paused = view("""{"mode":"nearbySingle","singleStatus":"暂停开放","singleFree":1}""")
        assertEquals("暂停开放", paused.status)
        assertTrue(paused.lines.isEmpty())
        assertEquals("空闲", view("""{"mode":"nearbySingle","singleFree":1}""").status)
        assertEquals("状态待确认", view("""{"mode":"nearbySingle","singleStatus":"未经确认","singleFree":1}""").status)
    }

    @Test fun malformedDataDoesNotBecomeAvailableNorCarryOtherFields() {
        val result = view("""{"mode":"store","extra":"仅夹具","updatedAt":"旧字段不代表真实时间",
            "rows":[{"total":2,"free":3},{"total":3,"free":0.5},{"total":1,"free":"0"},{"total":null,"free":0}]}
        """)
        assertEquals(listOf("空闲数待确认","空闲数待确认","状态待确认","空闲数待确认"), result.lines)
        assertFalse(result.toString().contains("仅夹具"))
        assertNull(laundryAvailabilityView(JSONObject().put("mode", "another"), shanghai))
        assertNull(laundryAvailabilityView(JSONObject().put("mode", "store"), shanghai))
    }
}
