package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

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
}
