package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import cn.nynu.campusdemo.feature.learning.projectLearningTasks

class LearningProjectionTest {
    private val fall = LocalDate.parse("2026-09-07")

    private fun item(title: String, course: String = "Other", section: String = "", selected: String = "",
                     starts: String = "") = JSONObject().put("title", title).put("course", course)
        .put("section", section).put("selectionTerm", selected).put("starts", starts)
        .put("due", "剩余 2 天").put("deadline", "2026-09-21 21:00").put("status", "未交").put("readAt", 1234L)

    private fun homework(start: LocalDate, vararg items: JSONObject) = JSONObject().put("start", start.toString())
        .put("synced", 2345L).put("items", JSONArray(items.toList()))

    @Test fun fallRulesMatchLegacyPriorityAndFilteredOrder() {
        val input = homework(fall,
            item("作业 2027 春", "数据结构", selected = "$fall"),
            item("作业 ２６—２７ 学年 第一学期", section = "2027春"),
            item("手选", section = "2027春", selected = "$fall"),
            item("冲突", "Other 2026 秋", section = "2027春", starts = "$fall"),
            item("课程标签", "Other 2026 秋"),
            item("同名", " 中国近现代史纲要"),
            item("课程名后缀", "其他课（2026秋季学期）"),
            item("第一天", starts = "$fall"),
            item("最后一天", starts = fall.plusDays(139).toString()),
            item("早一天", starts = fall.minusDays(1).toString()),
            item("迟一天", starts = fall.plusDays(140).toString()),
            item("无证据", starts = "2026-09-xx"))
        val result = projectLearningTasks(input, fall, listOf("中国近代史纲要", "数据结构"))
        val rows = result.getJSONArray("items")
        assertEquals(listOf("作业 ２６—２７ 学年 第一学期", "手选", "课程标签", "同名", "课程名后缀", "第一天", "最后一天"),
            (0 until rows.length()).map { rows.getJSONObject(it).getString("title") })
        assertEquals((0..6).map { "task-$it" }, (0 until rows.length()).map { rows.getJSONObject(it).getString("action") })
        assertEquals("剩余 2 天", rows.getJSONObject(0).getString("due"))
        assertEquals("2026-09-21 21:00", rows.getJSONObject(0).getString("deadline"))
        assertEquals("未交", rows.getJSONObject(0).getString("status"))
        assertEquals(1234L, rows.getJSONObject(0).getLong("readAt"))
        assertEquals(2345L, result.getLong("synced"))
        assertEquals("$fall", result.getString("start"))
        assertEquals(2, result.getInt("format"))
        assertTrue(result.getBoolean("ready"))
        assertTrue(result.getBoolean("connected"))
        assertFalse(result.getBoolean("busy"))
    }

    @Test fun springTermUsesAcademicYearAndRejectsStaleSnapshot() {
        val spring = LocalDate.parse("2027-02-22")
        val rows = projectLearningTasks(homework(spring, item("2027春"), item("2026/2027/二"), item("2027秋")),
            spring, emptyList()).getJSONArray("items")
        assertEquals(listOf("2027春", "2026/2027/二"), (0 until rows.length()).map { rows.getJSONObject(it).getString("title") })
        val stale = projectLearningTasks(homework(fall, item("2027春")), spring, emptyList())
        assertTrue(stale.isNull("synced"))
        assertEquals(0, stale.getJSONArray("items").length())
    }
}
