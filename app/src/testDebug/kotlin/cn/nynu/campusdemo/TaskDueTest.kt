package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import cn.nynu.campusdemo.feature.learning.renderTasks
import cn.nynu.campusdemo.feature.learning.taskDue
import cn.nynu.campusdemo.core.model.campusZone

class TaskDueTest {
    @Test
    fun deadlinePreferredAndHot() {
        val due = "2024/1/1 0:00"
        val deadline = "截止时间：2024/3/5 8:05:09"
        val result = taskDue(due, deadline, "进行中", null, 0L, LocalDate.of(2024, 3, 5))
        val expectedEnd = LocalDateTime.of(2024, 3, 5, 8, 5, 9)
            .atZone(campusZone).toInstant().toEpochMilli()

        assertEquals(expectedEnd, result.endAt)
        assertEquals("3月5日 08:05", result.label)
        assertTrue(result.hot)
        assertEquals("今天截止", result.tag)
    }

    @Test
    fun invalidDeadlineFallsBackToRelativeFromReadAtAndPriorTag() {
        val readAt = LocalDateTime.of(2024, 3, 1, 1, 0)
            .atZone(campusZone).toInstant().toEpochMilli()
        val synced = readAt - 86_400_000L
        val deadline = "2024-2-30 10:00"

        val result = taskDue("剩余 2 小时", deadline, "待办", readAt, synced, LocalDate.of(2024, 3, 1))

        assertEquals(readAt + 2L * 60 * 60 * 1000, result.endAt)
        assertEquals("3月1日 03:00", result.label)
        assertTrue(result.hot)
        assertEquals("上次查到", result.tag)
    }

    @Test
    fun englishRelativeUsesSyncedAndStatus() {
        val synced = LocalDateTime.of(2024, 1, 1, 0, 0)
            .atZone(campusZone).toInstant().toEpochMilli()

        val result = taskDue("2 days 3 hours left", "", "待办", null, synced, LocalDate.of(2024, 1, 1))

        assertEquals(synced + (2L * 24 + 3) * 3_600_000, result.endAt)
        assertEquals("1月3日 03:00", result.label)
        assertFalse(result.hot)
        assertEquals("待办", result.tag)
    }

    @Test
    fun invalidRelativeUsesTrimmedDueAndSameReadAtIsNotPrior() {
        val result = taskDue("  0 分钟  ", "", "进行中", null, 100L, LocalDate.of(2024, 3, 1))
        assertNull(result.endAt)
        assertEquals("0 分钟", result.label)
        assertFalse(result.hot)
        assertEquals("进行中", result.tag)

        val empty = taskDue("  ", "", "待处理", 7L, 7L, LocalDate.of(2024, 3, 1))
        assertNull(empty.endAt)
        assertEquals("未显示截止时间", empty.label)
        assertFalse(empty.hot)
        assertEquals("待处理", empty.tag)
    }

    @Test
    fun dueAbsoluteLeapDayAndNotHot() {
        val end = LocalDateTime.of(2024, 2, 29, 23, 59, 59)
            .atZone(campusZone).toInstant().toEpochMilli()

        val result = taskDue("2024/2/29 23:59:59", "", "待处理", null, 0L, LocalDate.of(2024, 3, 1))

        assertEquals(end, result.endAt)
        assertEquals("2月29日 23:59", result.label)
        assertFalse(result.hot)
        assertEquals("待处理", result.tag)
    }

    @Test fun zeroMinutesIsADeadlineButMissingReferenceIsNot() {
        val day = LocalDate.of(2026, 12, 13)
        val start = day.atStartOfDay(campusZone).toInstant().toEpochMilli()
        assertEquals(start, taskDue("剩余 ０ 分钟", "", "", null, start, day).endAt)
        assertNull(taskDue("剩余 2 天", "", "", null, 0, day).endAt)
        assertNull(taskDue("剩余 1 分钟", "", "", null, Long.MAX_VALUE, day).endAt)
    }

    @Test fun liveAndOfflineKeepActionAndRegroupAfterMidnight() {
        val day = LocalDate.of(2026, 12, 13)
        val start = day.atStartOfDay(campusZone).toInstant().toEpochMilli()
        val raw = """{"format":2,"synced":$start,"items":[{"due":"剩余 1 天","status":"待办","action":"task-8"}]}"""
        fun view(date: LocalDate) = renderTasks(raw, date).getJSONArray("items").getJSONObject(0)
        assertFalse(view(day).getBoolean("hot"))
        assertEquals("今天截止", view(day.plusDays(1)).getString("tag"))
        assertEquals("task-8", view(day.plusDays(1)).getString("action"))
        assertEquals("待办", view(day.plusDays(2)).getString("tag"))
        val old = """{"items":[{"endAt":$start,"tag":"上次查到"}]}"""
        assertEquals("上次查到", renderTasks(old,day).getJSONArray("items").getJSONObject(0).getString("tag"))
    }

    @Test fun commonAbsoluteDateFormatsResolveToTheSameShanghaiInstant() {
        val day = LocalDate.of(2026, 12, 24)
        val synced = LocalDateTime.of(2026, 12, 24, 10, 0).atZone(campusZone).toInstant().toEpochMilli()
        val expected = LocalDateTime.of(2026, 12, 25, 21, 30).atZone(campusZone).toInstant().toEpochMilli()
        val formats = listOf(
            "2026-12-25 21:30",
            "2026/12/25 21:30:00",
            "2026.12.25 21:30",
            "2026-12-25T21:30:00",
            "2026-12-25 21:30:00.000",
            "2026年12月25日 21:30",
            "2026年12月25日21时30分",
            "截止时间：2026-12-25 21:30",
            "截止日期 2026-12-25 21:30",
            "2026-12-25 21:30 周五",
            "２０２６－１２－２５　２１：３０"
        )
        formats.forEach { format ->
            val viaDeadline = taskDue("", format, "未交", null, synced, day)
            assertEquals(format, expected, viaDeadline.endAt)
            assertEquals(format, "12月25日 21:30", viaDeadline.label)
            assertFalse(format, viaDeadline.hot)
            val viaDue = taskDue(format, "", "未交", null, synced, day)
            assertEquals(format, expected, viaDue.endAt)
        }
        val dateOnly = taskDue("", "2026-12-25", "未交", null, synced, day)
        assertEquals(LocalDateTime.of(2026, 12, 25, 23, 59).atZone(campusZone).toInstant().toEpochMilli(), dateOnly.endAt)
        assertEquals("12月25日 23:59", dateOnly.label)
        val chineseDateOnly = taskDue("", "2026年12月25日", "未交", null, synced, day)
        assertEquals(dateOnly.endAt, chineseDateOnly.endAt)
    }

    @Test fun monthDayDeadlinesGetTheNearestYearAcrossNewYear() {
        val lateYear = LocalDateTime.of(2026, 12, 31, 10, 0).atZone(campusZone).toInstant().toEpochMilli()
        val nextYear = taskDue("", "01-02 23:59", "未交", null, lateYear, LocalDate.of(2026, 12, 31))
        assertEquals(
            LocalDateTime.of(2027, 1, 2, 23, 59).atZone(campusZone).toInstant().toEpochMilli(),
            nextYear.endAt
        )
        val sameYear = taskDue("", "12月25日 21:30", "未交", null, lateYear, LocalDate.of(2026, 12, 24))
        assertEquals(
            LocalDateTime.of(2026, 12, 25, 21, 30).atZone(campusZone).toInstant().toEpochMilli(),
            sameYear.endAt
        )
        val january = LocalDateTime.of(2027, 1, 1, 9, 0).atZone(campusZone).toInstant().toEpochMilli()
        val recentPast = taskDue("", "12-31 23:59", "未交", null, january, LocalDate.of(2027, 1, 1))
        assertEquals(
            LocalDateTime.of(2026, 12, 31, 23, 59).atZone(campusZone).toInstant().toEpochMilli(),
            recentPast.endAt
        )
    }

    @Test fun timezoneOffsetsAndShanghaiMidnightBoundariesAreHonoured() {
        val day = LocalDate.of(2026, 12, 24)
        val utc = taskDue("", "2026-12-24T16:30:00Z", "未交", null, 0L, day)
        val shanghaiNextDay = LocalDateTime.of(2026, 12, 25, 0, 30)
            .atZone(campusZone).toInstant().toEpochMilli()
        assertEquals(shanghaiNextDay, utc.endAt)
        assertEquals("12月25日 00:30", utc.label)
        assertFalse(utc.hot)

        val explicit = taskDue("", "2026-12-25T00:30:00+08:00", "未交", null, 0L, day)
        assertEquals(shanghaiNextDay, explicit.endAt)

        val west = taskDue("", "2026-12-24 23:30:00 -0500", "未交", null, 0L, day)
        assertEquals(
            LocalDateTime.of(2026, 12, 25, 12, 30).atZone(campusZone).toInstant().toEpochMilli(),
            west.endAt
        )
        assertEquals("12月25日 12:30", west.label)

        val localLate = taskDue("", "2026-12-24 23:30 +0800", "未交", null, 0L, day)
        assertTrue(localLate.hot)
        val nextDay = taskDue("", "2026-12-24 23:30 +0800", "未交", null, 0L, day.plusDays(1))
        assertFalse(nextDay.hot)
        val justAfterMidnight = taskDue("", "2026-12-25 00:00 +0800", "未交", null, 0L, day)
        assertFalse(justAfterMidnight.hot)
    }

    @Test fun unparsedDeadlineKeepsSuppliedTextInsteadOfLookingMissing() {
        val day = LocalDate.of(2026, 12, 24)
        val unparsed = taskDue("", "以老师通知为准", "未交", null, 1_000L, day)
        assertNull(unparsed.endAt)
        assertEquals("以老师通知为准", unparsed.label)
        val prefixed = taskDue("", "截止时间待定", "未交", null, 1_000L, day)
        assertEquals("截止时间待定", prefixed.label)
        assertNull(prefixed.endAt)
        val missing = taskDue("   ", "", "未交", null, 1_000L, day)
        assertEquals("未显示截止时间", missing.label)

        val raw = """{"format":2,"synced":1000,"items":[{"title":"作业","due":"","deadline":"下周五 23:59","status":"未交","readAt":1000}]}"""
        val row = renderTasks(raw, day).getJSONArray("items").getJSONObject(0)
        assertTrue(row.isNull("endAt"))
        assertEquals("下周五 23:59", row.getString("due"))
        assertEquals("下周五 23:59", row.getString("deadline"))
    }

    @Test fun relativeAndNaturalDeadlinesUseTheSyncAnchor() {
        val base = LocalDateTime.of(2024, 3, 1, 10, 0).atZone(campusZone).toInstant().toEpochMilli()
        val day = LocalDate.of(2024, 3, 1)
        val cn = taskDue("剩余 2 天 3 小时 30 分", "", "待办", base, base, day)
        assertEquals(base + ((2L * 24 + 3) * 60 + 30) * 60_000L, cn.endAt)
        assertEquals("3月3日 13:30", cn.label)
        val suffix = taskDue("3小时30分后截止", "", "待办", base, base, day)
        assertEquals(base + (3L * 60 + 30) * 60_000L, suffix.endAt)
        val daysOnly = taskDue("2天后截止", "", "待办", base, base, day)
        assertEquals(base + 2L * 24 * 3_600_000L, daysOnly.endAt)
        val prefix = taskDue("距截止还有 2 小时", "", "待办", base, base, day)
        assertEquals(base + 2L * 3_600_000L, prefix.endAt)
        val tomorrow = taskDue("明天截止", "", "待办", base, base, day)
        assertEquals(
            LocalDateTime.of(2024, 3, 2, 23, 59).atZone(campusZone).toInstant().toEpochMilli(),
            tomorrow.endAt
        )
        assertEquals("3月2日 23:59", tomorrow.label)
    }

    @Test fun relativeDayNeedsReliableCollectionTimeAndNeverDriftsDaily() {
        val day = LocalDate.of(2026, 12, 24)
        val missing = taskDue("明天截止", "", "未交", null, 0L, day)
        assertNull(missing.endAt)
        assertEquals("明天截止", missing.label)
        assertFalse(missing.hot)
        val laterDay = taskDue("明天截止", "", "未交", null, 0L, day.plusDays(3))
        assertEquals("明天截止", laterDay.label)
        assertNull(laterDay.endAt)

        val synced = LocalDateTime.of(2026, 12, 24, 10, 0).atZone(campusZone).toInstant().toEpochMilli()
        val anchored = taskDue("明天截止", "", "未交", null, synced, day)
        val sameSyncNextDay = taskDue("明天截止", "", "未交", null, synced, day.plusDays(1))
        val expected = LocalDateTime.of(2026, 12, 25, 23, 59).atZone(campusZone).toInstant().toEpochMilli()
        assertEquals(expected, anchored.endAt)
        assertEquals(expected, sameSyncNextDay.endAt)
        assertEquals(anchored.label, sameSyncNextDay.label)
        assertTrue(sameSyncNextDay.hot)

        val readAt = synced + 3_600_000L
        val rowAnchor = taskDue("明天下班前", "", "未交", readAt, synced, day)
        assertEquals("明天下班前", rowAnchor.label)
        assertNull(rowAnchor.endAt)
    }
}
