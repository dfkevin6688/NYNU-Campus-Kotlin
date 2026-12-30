package cn.nynu.campusdemo

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.SchoolTiming
import cn.nynu.campusdemo.feature.academic.combinedTimings

class SchoolTimingTest {
    @Test fun timingUsesLocalLabelsAndMonotonicDurations() {
        val timer = SchoolTiming("account", 100)
        timer.step("login", 120)
        timer.step("open", 150)
        timer.step("verify", 180)
        timer.step("read", 200)
        val raw = timer.finish("invalid", 260, 1000)
        assertFalse(raw.contains("untrusted"))
        val row = JSONArray(raw).getJSONObject(0)
        assertEquals(160, row.getInt("ms"))
        val phases = row.getJSONArray("phases")
        assertEquals(4, phases.length())
        assertEquals("统一认证/门户", phases.getJSONObject(0).getString("name"))
        assertEquals("教务首页", phases.getJSONObject(1).getString("name"))
        assertEquals("核对学号", phases.getJSONObject(2).getString("name"))
        assertEquals("读取教务数据", phases.getJSONObject(3).getString("name"))
        assertEquals(160, (0 until 4).sumOf { phases.getJSONObject(it).getInt("ms") })
        assertEquals(row.getInt("ms"), (0 until phases.length()).sumOf {
            phases.getJSONObject(it).getInt("ms")
        })
    }

    @Test fun lastPerOperationMergesWithServicesInReverseChronologicalOrder() {
        val first = SchoolTiming("grades", 0).finish("", 2, 10)
        val second = SchoolTiming("trajectory", 0).finish(first, 4, 20)
        val third = SchoolTiming("grades", 0).finish(second, 5, 40)
        assertEquals(third, SchoolTiming("unknown", 0).finish(third, 5, 50))
        val rows = combinedTimings(third, "[{\"at\":30}]", "bad")
        assertEquals(listOf(40, 30, 20), (0 until rows.length()).map { rows.getJSONObject(it).getInt("at") })
    }
}
