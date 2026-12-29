package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.HomeworkCourseScope
import cn.nynu.campusdemo.feature.learning.HomeworkCourseSelection
import cn.nynu.campusdemo.feature.learning.HomeworkPortalCourses

class HomeworkPortalCoursesTest {
    @Test fun `course results preserve order duplicate entries and legacy date values`() {
        val url = "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=1&clazzid=2"
        val observed = JSONObject("""{"courseFields":[["示例课程","$url","2026-09-07"],
            ["无日期课程","$url"],["示例课程","$url","2026-09-07"],["日期原文","$url","2026-99-00"]]}""")
        val courses = HomeworkPortalCourses.normalize(observed).getJSONArray("courses")
        assertEquals(4, courses.length())
        val expected = listOf("示例课程" to "2026-09-07", "无日期课程" to "",
            "示例课程" to "2026-09-07", "日期原文" to "2026-99-00")
        expected.forEachIndexed { index, (name, starts) ->
            val course = courses.getJSONObject(index)
            assertEquals(name, course.getString("name"))
            assertEquals(url, course.getString("url"))
            assertEquals(starts, course.getString("starts"))
        }
    }

    @Test fun `explicit empty and broken course entries are distinct outcomes`() {
        val empty = HomeworkPortalCourses.normalize(JSONObject("""{"courseFields":[]}"""))
        assertEquals(0, empty.getJSONArray("courses").length())
        val broken = HomeworkPortalCourses.normalize(JSONObject("""{"courseFields":null}"""))
        assertEquals("有课程的作业入口无法识别", broken.getString("error"))
        assertEquals(1, broken.length())
    }

    @Test fun `projected dates feed the existing course scope`() {
        val observed = JSONObject("""{"courseFields":[["日期匹配","https://mooc1.chaoxing.com/a","2026-09-07"],
            ["无日期","https://mooc1.chaoxing.com/b"],["坏日期","https://mooc1.chaoxing.com/c","2026-99-00"]]}""")
        val courses = HomeworkPortalCourses.normalize(observed).getJSONArray("courses")
        val scope = HomeworkCourseScope(LocalDate.parse("2026-09-01"), emptyList())
        val selected = HomeworkCourseSelection.selectHomeworkCourses(courses, false, null, scope) { "" }
        assertEquals(1, selected.courses.length())
        assertEquals("日期匹配", selected.courses.getJSONObject(0).getString("name"))
        assertEquals(listOf("无日期", "坏日期"), selected.skipped?.let { rows ->
            (0 until rows.length()).map(rows::getString)
        })
    }

    @Test(expected = JSONException::class)
    fun `invalid bridge shape reaches the existing parse failure path`() {
        HomeworkPortalCourses.normalize(JSONObject("""{"courseFields":[["缺少入口"]]}"""))
    }

    @Test fun `waiting login and homework observations pass through`() {
        for (payload in listOf("{}", """{"login":true}""", """{"waiting":"entry"}""",
            """{"assignmentFields":[],"index":1,"more":false,"section":""}""")) {
            val observed = JSONObject(payload)
            assertSame(observed, HomeworkPortalCourses.normalize(observed))
        }
    }
}
