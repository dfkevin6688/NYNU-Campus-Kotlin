package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetWindow

import cn.nynu.campusdemo.widget.WidgetAvailability

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class WidgetWindowTest {
    private val sh = ZoneId.of("Asia/Shanghai")

    private fun ms(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(sh).toInstant().toEpochMilli()

    private fun nextMidnight(y: Int, m: Int, d: Int): Long =
        LocalDate.of(y, m, d).plusDays(1).atStartOfDay(sh).toInstant().toEpochMilli()

    private fun lesson(
        date: String,
        from: Int,
        to: Int,
        name: String = "Math",
        room: String = "A101",
        time: String = "08:00",
        start: Long = 0L
    ): JSONObject = JSONObject()
        .put("date", date)
        .put("from", from)
        .put("to", to)
        .put("name", name)
        .put("room", room)
        .put("time", time)
        .put("start", start)


    private fun snapshot(vararg items: JSONObject) = JSONObject()
        .put("school", true).put("term", "2024-12-30")
        .put("covered", JSONArray(listOf(1,24))).put("lessons", JSONArray(items.toList()))

    @Test fun workWeekAcrossNewYear() {
        val data = snapshot(lesson("2025-01-01",3,4,"C"), lesson("2025-01-01",1,2,"B"),
            lesson("2024-12-30",1,2,"A"), lesson("2025-01-04",1,2,"D"))
        val week = widgetWindow(data,true,ms(2025,1,5))
        assertEquals(1,week.week)
        assertEquals(listOf("A","B","C"),week.lessons.map { it.name })
        assertEquals(nextMidnight(2025,1,5),week.refresh)
    }

    @Test fun todayExcludesStartedLessonsAndRefreshesAtNextClass() {
        val start = ms(2025,1,4,9)
        val now = ms(2025,1,4,8)
        val data = snapshot(lesson("2025-01-04",3,4,"B",start=start+7200000),
            lesson("2025-01-04",1,2,"A",start=start),lesson("2025-01-04",1,2,"old",start=now),
            lesson("2025-01-05",1,2,"tomorrow",start=ms(2025,1,5,8)))
        val day = widgetWindow(data,false,now)
        assertEquals(listOf("A","B"),day.lessons.map { it.name })
        assertEquals(start+1000,day.refresh)
    }

    @Test fun coverageAndSchoolIdentity() {
        val data = snapshot(lesson("2025-01-01",1,2))
        assertEquals(WidgetAvailability.PENDING_WEEK, widgetWindow(data,true,ms(2025,1,7)).availability)
        assertNull(widgetWindow(data,true,ms(2024,12,29)).week)
        assertEquals(24,widgetWindow(data,true,ms(2025,6,15)).week)
        assertNull(widgetWindow(data,true,ms(2025,6,16)).week)
        val signedOut = widgetWindow(data.put("school",false),true,ms(2025,1,1))
        assertEquals(WidgetAvailability.UNAVAILABLE, signedOut.availability)
        assertNull(signedOut.week)
        assertTrue(signedOut.lessons.isEmpty())
    }

    @Test fun invalidEntriesAreIsolated() {
        val d = "2025-01-01"
        val data = snapshot(lesson(d,0,2),lesson(d,2,1),lesson(d,1,25),lesson(d,1,2," "),
            lesson("2024-12-32",1,2),lesson(d,3,4,"ok"))
        assertEquals(listOf("ok"),widgetWindow(data,true,ms(2025,1,1)).lessons.map { it.name })
    }

    @Test fun missingOrMalformedSnapshotNeverLooksEmpty() {
        val now = ms(2025, 1, 1)
        val invalid = listOf(JSONObject(), snapshot().put("term", "invalid"),
            snapshot().put("covered", JSONArray()), snapshot().put("covered", JSONArray(listOf("1", 26))),
            snapshot().put("school", "true"), snapshot().apply { remove("lessons") })
        for (data in invalid) {
            val window = widgetWindow(data, true, now)
            assertEquals(WidgetAvailability.UNAVAILABLE, window.availability)
            assertEquals(nextMidnight(2025, 1, 1), window.refresh)
        }
    }

    @Test fun outOfTermIsDistinctFromOrdinaryUncoveredWeek() {
        val data = snapshot().put("covered", JSONArray(listOf(1)))
        val start = LocalDate.of(2024, 12, 30)
        fun projected(day: LocalDate) = widgetWindow(data, true, ms(day.year, day.monthValue, day.dayOfMonth))
        assertEquals(WidgetAvailability.KNOWN_EMPTY, projected(start).availability)
        assertEquals(WidgetAvailability.PENDING_WEEK, projected(start.plusDays(139)).availability)
        assertEquals(20, projected(start.plusDays(139)).week)
        assertEquals(WidgetAvailability.OUTSIDE_TERM, projected(start.plusDays(140)).availability)
        assertEquals(WidgetAvailability.OUTSIDE_TERM, projected(start.minusDays(1)).availability)
        assertEquals(WidgetAvailability.OUTSIDE_TERM, projected(start.plusDays(168)).availability)
    }

    @Test fun extendedWeekRepresentedOnlyWithItsOwnCoverage() {
        val data = snapshot(lesson("2025-05-19", 1, 2, "Extended"))
            .put("covered", JSONArray(listOf(1, 21, 24)))
        assertEquals(WidgetAvailability.HAS_LESSONS, widgetWindow(data, true, ms(2025,5,19)).availability)
        assertEquals(21, widgetWindow(data, true, ms(2025,5,19)).week)
        assertEquals(WidgetAvailability.OUTSIDE_TERM, widgetWindow(data, true, ms(2025,5,26)).availability)
        assertEquals(WidgetAvailability.KNOWN_EMPTY, widgetWindow(data, true, ms(2025,6,15)).availability)
        assertEquals(24, widgetWindow(data, true, ms(2025,6,15)).week)
    }

    @Test fun weeklyExcludesWeekendButDailyStillDisplaysIt() {
        val start = ms(2025, 1, 4, 9)
        val now = ms(2025, 1, 4, 8)
        val data = snapshot(lesson("2025-01-04", 1, 2, "Saturday", start = start))
        val week = widgetWindow(data, true, now)
        assertEquals(WidgetAvailability.KNOWN_EMPTY, week.availability)
        assertEquals(nextMidnight(2025, 1, 4), week.refresh)
        val day = widgetWindow(data, false, now)
        assertEquals(WidgetAvailability.HAS_LESSONS, day.availability)
        assertEquals(listOf("Saturday"), day.lessons.map { it.name })
        assertEquals(start + 1000, day.refresh)
    }

    @Test fun dailyBecomesKnownEmptyAfterLastClassWithoutLosingWeekHistory() {
        val start = ms(2025, 1, 1, 9)
        val now = ms(2025, 1, 1, 12)
        val data = snapshot(lesson("2025-01-01", 1, 2, start = start))
        val day = widgetWindow(data, false, now)
        assertEquals(WidgetAvailability.KNOWN_EMPTY, day.availability)
        assertEquals(nextMidnight(2025, 1, 1), day.refresh)
        assertEquals(WidgetAvailability.HAS_LESSONS, widgetWindow(data, true, now).availability)
    }

    @Test fun emptyMessageOnlyClaimsNoClassForKnownCoverage() {
        assertEquals("今天没课了", WidgetAvailability.KNOWN_EMPTY.emptyMessage(false))
        assertEquals("本周工作日暂无课程", WidgetAvailability.KNOWN_EMPTY.emptyMessage(true))
        assertEquals("本周课表待同步", WidgetAvailability.PENDING_WEEK.emptyMessage(false))
        assertEquals("当前不在课表学期内", WidgetAvailability.OUTSIDE_TERM.emptyMessage(true))
        assertEquals("同步课表后查看今日课程", WidgetAvailability.UNAVAILABLE.emptyMessage(false))
        assertEquals("登录学校账号并同步课表", WidgetAvailability.UNAVAILABLE.emptyMessage(true))
    }

    @Test fun exactAliasOnly() {
        assertEquals("英语三",WidgetCourseAliases.displayName("[1234567] 大学英语（三）"))
        assertEquals("大学英语四",WidgetCourseAliases.displayName("大学英语四"))
        assertEquals("劳动课",WidgetCourseAliases.displayName("传统发酵食品制作"))
    }
}
