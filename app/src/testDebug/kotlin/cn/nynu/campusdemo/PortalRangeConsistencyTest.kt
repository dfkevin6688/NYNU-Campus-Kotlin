package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetProjection

import cn.nynu.campusdemo.widget.widgetWindow

import cn.nynu.campusdemo.widget.WidgetAvailability

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.home.lessonMinutes
import cn.nynu.campusdemo.feature.home.periodLabel
import cn.nynu.campusdemo.feature.home.plan
import cn.nynu.campusdemo.feature.home.remaining
import cn.nynu.campusdemo.widget.courseContent

/**
 * AND-020：门户生成的“（门户）”精确区间与普通精确区间在首页剩余课程、桌面组件窗口及最终卡片一致；
 * “所属时段”、非法时间、未覆盖周与扩展周保持原有保守规则。
 */
class PortalRangeConsistencyTest {
    private val day = LocalDate.of(2026, 9, 7) // 周一，第 1 周
    private val portalRange = "19:40–21:10（门户）"
    private val plainRange = "19:40–21:10"
    private val uncertainRange = "19:40–21:10（所属时段）"

    private val slots = listOf(
        "08:00–08:45", "08:55–09:50", "10:00–10:45", "10:55–11:40",
        "15:00–15:45", "15:45–16:30", "16:50–17:35", "17:35–18:20",
        "19:30–20:15", "20:15–21:00", "19:40–21:10",
    )

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant =
        date.atTime(LocalTime.of(hour, minute)).atZone(campusZone).toInstant()

    private fun row(week: Int = 1, start: Int = 11, length: Int = 1, time: String = portalRange, name: String = "晚课门户") =
        Occurrence(week, 1, start, length, name, "R101", time)

    private fun schedule(
        rows: List<Occurrence>,
        covered: Set<Int> = setOf(1),
        start: LocalDate = day,
    ) = Schedule("demo", start, Instant.EPOCH, covered, rows, slots)

    private fun window(schedule: Schedule, now: Instant) =
        widgetWindow(widgetProjection(schedule), false, now.toEpochMilli())

    @Test fun exactRangeParserOnlyAcceptsGeneratedPortalSuffix() {
        assertEquals(1180..1269, lessonMinutes(portalRange))
        assertEquals(1180..1269, lessonMinutes(plainRange))
        assertEquals(1180..1269, lessonMinutes(" 19:40–21:10（门户） "))
        assertEquals(1215..1269, lessonMinutes("20:15–21:10（门户）"))
        // 其他括号后缀、半角括号、多余内容、非法时间一律保持无法解析。
        for (invalid in listOf(
            uncertainRange, "19:40–21:10(门户)", "19:40–21:10（门户）x", "19:40–21:10（门户 ）",
            "19:40–21:10（其他）", "25:70–27:90", "08:00–07:50", "", "19:40",
        )) {
            assertNull("[$invalid]", lessonMinutes(invalid))
        }
        assertEquals(portalRange, row().periodLabel())
        assertEquals("第 11 节 · 时间待确认", row(time = uncertainRange).periodLabel())
    }

    @Test fun portalRangeMatchesPlainRangeAcrossEntireEveningOnFirstWeek() {
        for (range in listOf(portalRange, plainRange)) {
            val s = schedule(listOf(row(time = range)))
            val expected = listOf(
                // hm, home remaining, home status, widget availability, widget lessons, card title, refresh
                arrayOf<Any>("19:39", 1, "1 分钟后上课", WidgetAvailability.HAS_LESSONS, 1, "晚课门户", "19:40"),
                arrayOf<Any>("19:40", 1, "正在上课", WidgetAvailability.HAS_LESSONS, 1, "晚课门户", "21:10"),
                arrayOf<Any>("20:00", 1, "正在上课", WidgetAvailability.HAS_LESSONS, 1, "晚课门户", "21:10"),
                arrayOf<Any>("21:09", 1, "正在上课", WidgetAvailability.HAS_LESSONS, 1, "晚课门户", "21:10"),
                arrayOf<Any>("21:10", 0, "暂无后续课程", WidgetAvailability.KNOWN_EMPTY, 0, "今日课程已结束", "00:00"),
            )
            for (e in expected) {
                val (hm, minutes) = (e[0] as String).split(":").map { it.toInt() }
                val now = at(day, hm, minutes)
                val plan = plan(s, now)
                val win = window(s, now)
                val content = courseContent(Panel.Next, plan, win, now.toEpochMilli())
                assertEquals("[$range $hm] remaining", e[1], plan.remaining(now).size)
                assertEquals("[$range $hm] home status", e[2], plan.status)
                assertEquals("[$range $hm] widget", e[3], win.availability)
                assertEquals("[$range $hm] widget lessons", e[4], win.lessons.size)
                assertEquals("[$range $hm] card title", e[5], content.title)
                val expectedRefresh = if ((e[6] as String) == "00:00") {
                    at(day.plusDays(1), 0, 0).toEpochMilli()
                } else {
                    val (rh, rm) = (e[6] as String).split(":").map { it.toInt() }
                    at(day, rh, rm).toEpochMilli() + 1000L
                }
                assertEquals("[$range $hm] refresh instant", expectedRefresh, win.refresh)
            }
        }
    }

    @Test fun uncertainRangeAndInvalidTimesKeepConservativeRules() {
        for (range in listOf(uncertainRange, "25:70–27:90", "19:40–21:10（其他）")) {
            val s = schedule(listOf(row(time = range)))
            for (hm in listOf(19 to 39, 20 to 0, 21 to 10)) {
                val now = at(day, hm.first, hm.second)
                val plan = plan(s, now)
                val win = window(s, now)
                val content = courseContent(Panel.Next, plan, win, now.toEpochMilli())
                assertNull("[$range $hm] featured unknown", plan.featured)
                assertEquals("[$range $hm] home keeps uncertain course", 1, plan.remaining(now).size)
                assertTrue("[$range $hm] home status待确认", plan.status.contains("待确认"))
                if (range == uncertainRange) {
                    // 所属时段：组件窗口与卡片保持原有保守展示（全天保留、不自动消失）。
                    assertEquals("[$range $hm] widget keeps uncertain", WidgetAvailability.HAS_LESSONS, win.availability)
                    assertEquals(1, win.lessons.size)
                    assertEquals("晚课门户", content.title)
                    assertEquals(at(day.plusDays(1), 0, 0).toEpochMilli(), win.refresh)
                } else {
                    // 非法时间不产生精确结束点，卡片按“时间待确认”处理而非精确区间。
                    assertEquals("晚课门户", content.title)
                    assertNull(lessonMinutes(range))
                }
            }
        }
    }

    @Test fun extendedWeek22UsesSamePortalRangeForWindowAndCard() {
        val date22 = day.plusWeeks(21) // 显式覆盖的第 22 周
        val ext = schedule(listOf(row(week = 22, time = portalRange)), covered = setOf(1, 22))
        // 第 22 周超出常规 20 周：首页计划保持原有“覆盖外不可用”，由组件扩展周回退展示。
        assertEquals("本机暂无本周课表", plan(ext, at(date22, 20)).status)

        val cases = listOf(
            Triple(19, 39, WidgetAvailability.HAS_LESSONS),
            Triple(19, 40, WidgetAvailability.HAS_LESSONS),
            Triple(20, 0, WidgetAvailability.HAS_LESSONS),
            Triple(21, 9, WidgetAvailability.HAS_LESSONS),
            Triple(21, 10, WidgetAvailability.KNOWN_EMPTY),
        )
        for ((h, m, availability) in cases) {
            val now = at(date22, h, m)
            val win = window(ext, now)
            val content = courseContent(Panel.Next, plan(ext, now), win, now.toEpochMilli())
            assertEquals("[$h:$m] week22 availability", availability, win.availability)
            assertEquals("[$h:$m] week22 lessons", if (availability == WidgetAvailability.HAS_LESSONS) 1 else 0, win.lessons.size)
            if (availability == WidgetAvailability.HAS_LESSONS) {
                assertEquals("[$h:$m] week22 card shows course", "晚课门户", content.title)
                assertFalse(content.title == "今天没课了")
                assertEquals("[$h:$m] room from widget lesson", "R101", content.detail)
            } else {
                assertEquals("[$h:$m] week22 ended", "今天没课了", content.title)
            }
        }
        // 刷新时点：开课前与精确结束点后。
        assertEquals(at(date22, 19, 40).toEpochMilli() + 1000L, window(ext, at(date22, 19, 39)).refresh)
        assertEquals(at(date22, 21, 10).toEpochMilli() + 1000L, window(ext, at(date22, 20)).refresh)
        assertEquals(at(date22.plusDays(1), 0, 0).toEpochMilli(), window(ext, at(date22, 21, 10)).refresh)
    }

    @Test fun uncoveredWeekStaysPendingAndCalendarWeekBoundariesUnchanged() {
        val s = schedule(listOf(row()), covered = setOf(1))
        val week8 = day.plusWeeks(7)
        val now = at(week8, 20)
        assertEquals("本机暂无本周课表", plan(s, now).status)
        val win = window(s, now)
        assertEquals(WidgetAvailability.PENDING_WEEK, win.availability)
        assertTrue(win.lessons.isEmpty())
        assertEquals("本周课表待同步", courseContent(Panel.Next, plan(s, now), win, now.toEpochMilli()).title)

        assertEquals(
            listOf(null, 1, 1, 2, 20, null),
            listOf(-1L, 0L, 6L, 7L, 139L, 140L).map { CampusClock.week(day, day.plusDays(it)) },
        )
    }

    @Test fun multiCourseAndCrossDayStillUseExactPortalEnd() {
        val morning = Occurrence(1, 1, 1, 2, "早课", "A101", "08:00–09:40")
        val evening = row(time = portalRange)
        val s = schedule(listOf(morning, evening))
        // 20:00：早课已结束不在剩余列表，晚课仍在课内。
        val eveningNow = at(day, 20)
        val plan20 = plan(s, eveningNow)
        assertEquals(1, plan20.remaining(eveningNow).size)
        assertSame(evening, plan20.featured)
        assertEquals(1, window(s, eveningNow).lessons.size)
        assertEquals("晚课门户", courseContent(Panel.Next, plan20, window(s, eveningNow), eveningNow.toEpochMilli()).title)

        // 早上 09:00：早课进行中，晚课仍在今日剩余中（共 2 节）。
        val morningNow = at(day, 9)
        val plan09 = plan(s, morningNow)
        assertEquals(2, plan09.remaining(morningNow).size)
        assertSame(morning, plan09.featured)
        assertEquals(2, window(s, morningNow).lessons.size)

        // 跨日：周二同一时段使用周二日期，结束点后不再残留。
        val next = day.plusDays(1)
        val tueRow = Occurrence(1, 2, 11, 1, "周二晚课", "R102", portalRange)
        val tue = schedule(listOf(tueRow))
        assertEquals("周二晚课", courseContent(Panel.Next, plan(tue, at(next, 20)), window(tue, at(next, 20)), at(next, 20).toEpochMilli()).title)
        assertEquals("今日课程已结束", courseContent(Panel.Next, plan(tue, at(next, 21, 10)), window(tue, at(next, 21, 10)), at(next, 21, 10).toEpochMilli()).title)
        // 前一天（周一）没有该课程。
        assertEquals("今天没有课程", courseContent(Panel.Next, plan(tue, at(day, 20)), window(tue, at(day, 20)), at(day, 20).toEpochMilli()).title)
    }

    @Test fun widgetProjectionStartUsesUnifiedExactParser() {
        val s = schedule(listOf(row(time = portalRange), row(start = 10, length = 2, time = "20:15–21:10（门户）")))
        val projection = widgetProjection(s)
        val lessons = projection.getJSONArray("lessons")
        // 第 11 节 19:40 开始；第 10–11 节跨门户时段从 20:15 开始。
        // widgetProjection 按开始节次排序：第 10 节在前，第 11 节在后。
        assertEquals(at(day, 20, 15).toEpochMilli(), lessons.getJSONObject(0).getLong("start"))
        assertEquals(at(day, 19, 40).toEpochMilli(), lessons.getJSONObject(1).getLong("start"))
        assertEquals("20:15–21:10（门户）", lessons.getJSONObject(0).getString("time"))
        assertEquals("19:40–21:10（门户）", lessons.getJSONObject(1).getString("time"))
    }

    private fun assertSame(expected: Occurrence, actual: Occurrence?) {
        assertTrue("expected same occurrence $expected but was $actual", expected === actual)
    }
}
