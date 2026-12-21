package cn.nynu.campusdemo

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SchoolTimingTest {
    @Test fun timingUsesLocalLabelsAndMonotonicDurations() {
        val timer = SchoolTiming("account", 100)
        timer.step("untrusted", 120)
        timer.step("已核对身份，正在读取课表", 180)
        val raw = timer.finish("invalid", 260, 1000)
        assertFalse(raw.contains("untrusted"))
        val row = JSONArray(raw).getJSONObject(0)
        assertEquals(160, row.getInt("ms"))
        val phases = row.getJSONArray("phases")
        assertEquals(3, phases.length())
        assertEquals(80, phases.getJSONObject(2).getInt("ms"))
        assertEquals(160, (0 until 3).sumOf { phases.getJSONObject(it).getInt("ms") })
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
