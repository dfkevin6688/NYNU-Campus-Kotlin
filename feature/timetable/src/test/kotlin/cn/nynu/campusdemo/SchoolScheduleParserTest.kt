package cn.nynu.campusdemo

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.ScheduleDecoder
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleCalendar
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleParseException
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleParser
import cn.nynu.campusdemo.feature.timetable.matchNativeTimetableAssessment

class SchoolScheduleParserTest {
    private val now = Instant.parse("2026-09-07T00:00:00Z")
    private val calendar = checkNotNull(SchoolScheduleCalendar.at(now))
    private val owner = "fixture-owner"

    private fun time(value: String, slots: Int = 12) = SchoolScheduleParser.lessonTime(value, slots)

    @Test fun parsesContinuousWeeksAndPeriods() {
        val lesson = time("[1-8周]星期一[1-2节]")
        assertEquals(1, lesson.day)
        assertEquals(1, lesson.start)
        assertEquals(2, lesson.length)
        assertEquals("1-8周", lesson.rule)
        assertEquals((1..8).toList(), lesson.weeks)
    }

    @Test fun parsesParityDiscontinuousWeeksAndSundayAliases() {
        assertEquals(listOf(1, 3, 5, 7, 9), time("[1-9周](单)星期三[3-4节]").weeks)
        assertEquals(listOf(2, 4, 6, 8), time("[2-8周](双)星期日[5-6节]").weeks)
        val split = time("[1,3,5周] 星期二[3节]")
        assertEquals(listOf(1, 3, 5), split.weeks)
        assertEquals(1, split.length)
        assertEquals("1,3,5周", split.rule)
        assertEquals(7, time("[1-4周]星期天[9-10节]").day)
        assertEquals(listOf(1, 3, 5), time("［５至１周］（奇）周天［１１节］".replace("５至１", "１至５")).weeks)
        assertEquals(listOf(2, 4, 6), time("\uFEFF［２～６周］（偶）周日［１１节］").weeks)
    }

    @Test fun refusesBrokenWeeksAndUsesThePublishedElevenPeriodLimit() {
        val broken = listOf("[1-30周]星期一[1-2节]", "[9-4周]星期一[1-2节]",
            "[1-8周]星期一[1-30节]", "周一第1节", "[1-8周]星期一[0-1节]",
            "[2周](单)星期一[1节]", "[1、周]星期一[1节]")
        for (value in broken) assertThrows(SchoolScheduleParseException::class.java) { time(value) }
        assertThrows(SchoolScheduleParseException::class.java) { time("[1-8周]星期五[10-12节]", calendar.slotCount) }
        assertEquals(2, time("[1-8周]星期五[10-11节]", calendar.slotCount).length)
    }

    @Test fun normalizesCourseLabelsAndSortsAfterCheckingEveryOccupiedCell() {
        val monday = listOf(
            listOf("课程名称", "［Ａ１１］\n 示例　课程"), listOf("课程编号", "B11"),
            listOf("上课时间", "[1-20周](双)星期一[10-11节]"), listOf("上课地点", " A101 "),
            listOf("任课教师", " 示例教师 ")
        )
        val sunday = lesson("大学英语（六）", "[1周]星期天[3节]")
        val schedule = calendar.parseTimetable(raw(cell("weekly07_3", sunday),
            cell("weekly01_11", monday), cell("weekly01_10", monday)))
        val rows = schedule.getJSONArray("courses")
        assertEquals(2, rows.length())
        val first = rows.getJSONObject(0)
        assertEquals("示例 课程", first.getString("name"))
        assertEquals("B11", first.getString("code"))
        assertEquals("A101", first.getString("room"))
        assertEquals("示例教师", first.getString("teacher"))
        assertEquals(2, first.getInt("length"))
        assertEquals("1-20周(双)", first.getString("rule"))
        for (key in listOf("weeks", "ruleWeeks")) {
            assertEquals((2..20 step 2).toList(), first.getJSONArray(key).let { weeks ->
                List(weeks.length(), weeks::getInt)
            })
        }
        assertEquals("大学英语（六）", rows.getJSONObject(1).getString("name"))
        assertFalse(rows.getJSONObject(1).has("code"))
        assertEquals(20, schedule.getJSONArray("covered").length())
    }

    @Test fun refusesInconsistentOrEmptyGridAsAnAtomicRead() {
        val monday = lesson("[B1] 示例", "[1周]星期一[10-11节]")
        val cells = listOf(raw(), raw(cell("weekly01_10", monday)).put("occupiedCells", 2),
            raw(cell("weekly08_10", monday)), raw(cell("weekly02_10", monday)),
            raw(cell("weekly01_10", monday), cell("weekly01_9", monday)),
            raw(cell("weekly01_10", monday + listOf(listOf("课程名称", "缺时间")))),
            raw(cell("weekly01_10", listOf(listOf("上课时间", "[1周]星期一[10节]")))))
        for (input in cells) assertThrows(SchoolScheduleParseException::class.java) { calendar.parseTimetable(input) }
        assertThrows(IllegalArgumentException::class.java) {
            calendar.parseTimetable(raw(cell("weekly01_10", monday)).put("term", "2026-2"))
        }
    }

    @Test fun keepsDistinctCoursesAtTheSameStartInPortalOrder() {
        val time = "[1-7周](单)星期一[1-2节]"
        val base = lesson("[B1] 示例", time)
        val differentRoom = base + listOf(listOf("上课地点", "示例楼"))
        val differentCode = base + listOf(listOf("课程代码", "C2"))
        val differentRule = lesson("[B1] 示例", "[1、3、5、7周]星期一[1-2节]")
        val schedule = calendar.parseTimetable(raw(
            cell("weekly01_2", base + differentRoom + differentCode + differentRule),
            cell("weekly01_1", base)
        ))
        val courses = schedule.getJSONArray("courses")
        assertEquals(4, courses.length())
        val rows = List(courses.length(), courses::getJSONObject)
        assertEquals(listOf("B1", "B1", "C2", "B1"), rows.map { it.getString("code") })
        assertEquals(listOf("", "示例楼", "", ""), rows.map { it.getString("room") })
        assertEquals(listOf("1-7周(单)", "1-7周(单)", "1-7周(单)", "1、3、5、7周"),
            rows.map { it.getString("rule") })
    }

    @Test fun decodesTheSecondSemesterWithItsOwnCanonicalTerm() {
        val spring = checkNotNull(SchoolScheduleCalendar.at(Instant.parse("2027-02-21T16:00:00Z")))
        val grid = raw(cell("weekly07_11", lesson("示例", "[1-3周](单)星期日[11节]")))
        assertThrows(IllegalArgumentException::class.java) { spring.parseTimetable(grid) }
        val data = spring.parseTimetable(grid.put("term", "2026-2")).put("schoolAccount", owner)
        val decoded = ScheduleDecoder.decode(data, owner, Instant.parse("2027-02-21T16:00:00Z"))
        assertEquals("2026-1", spring.readerConfig().getString("portalTerm"))
        assertEquals("2026-2", data.getString("term"))
        assertEquals("2027-02-22", decoded.termStart.toString())
        assertEquals(listOf(1, 3), decoded.rows.map { it.week })
        assertTrue(decoded.rows.all { it.day == 7 && it.start == 11 })
    }

    @Test fun v2KeepsCodeAndNameForBothAssessmentPathsAndCacheDecoding() {
        val courses = raw(cell("weekly01_1", lesson("［Ｂ１］ 示例", "[1周]星期一[1节]") +
            lesson("大学英语（六）", "[1周]星期一[1节]")))
        val native = calendar.parseTimetable(courses)
        val compatibility = calendar.parseTimetable(courses)
        val plan = JSONArray(listOf(JSONObject().put("code", "b1").put("name", "不同表名").put("method", "考试"),
            JSONObject().put("code", "en6").put("name", "大学英语六").put("method", "考察")))
        val nativeInput = SchoolScheduleParser.assessmentInput(native, true)
        assertEquals(setOf("term"), nativeInput.keys().asSequence().toSet())
        val labels = SchoolScheduleParser.assessmentInput(compatibility, false).getJSONArray("courses")
        assertEquals(setOf("name", "code"), labels.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("B1", labels.getJSONObject(0).getString("code"))
        assertEquals("大学英语（六）", labels.getJSONObject(1).getString("name"))
        assertFalse(labels.getJSONObject(1).has("code"))
        SchoolScheduleParser.attachAssessment(native, JSONObject().put("schoolAccount", owner)
            .put("assessmentSource", JSONObject().put("term", "2026-1").put("plan", plan)))
        val matches = JSONArray(listOf(plan.getJSONObject(0),
            JSONObject(plan.getJSONObject(1).toString()).put("timetableName", "大学英语（六）")))
        SchoolScheduleParser.attachAssessment(compatibility, JSONObject().put("schoolAccount", owner)
            .put("assessment", JSONObject().put("term", "2026-1").put("matches", matches)))
        assertEquals(listOf("考试", "考查"), ScheduleDecoder.decode(native, owner, now,
            matchNativeTimetableAssessment(native)).rows.map { it.method })
        assertEquals(listOf("考试", "考查"),
            ScheduleDecoder.decode(JSONObject(compatibility.toString()), owner, now).rows.map { it.method })
    }

    private fun raw(vararg cells: JSONArray) = JSONObject().put("term", "2026-1")
        .put("occupiedCells", cells.size).put("cells", JSONArray(cells.toList()))

    private fun cell(id: String, fields: List<List<String>>) = JSONArray(listOf(id, JSONArray(fields)))
    private fun lesson(name: String, time: String) = listOf(listOf("课程名称", name), listOf("上课时间", time))
}
