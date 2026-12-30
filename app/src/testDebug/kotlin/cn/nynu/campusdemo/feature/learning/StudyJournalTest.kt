package cn.nynu.campusdemo.feature.learning

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.JournalFilter
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.feature.learning.renderTaskDashboard
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.learning.studyJournal
import cn.nynu.campusdemo.feature.home.remaining
import cn.nynu.campusdemo.feature.home.homeTaskSummary

class StudyJournalTest {
    private fun time(value: String) = LocalDateTime.parse(value).atZone(campusZone).toInstant().toEpochMilli()
    private val now = time("2026-12-17T12:00:00")
    private val hour = 3_600_000L
    private fun row(title: String, end: Long? = null) = JSONObject().put("title", title).put("endAt", end)
    private fun snapshot(vararg rows: JSONObject) = JSONObject().put("connected", true).put("ready", true)
        .put("format", 2).put("synced", now).put("items", JSONArray().apply { rows.forEach { put(it) } })

    @Test fun expiredRowsRemainVisibleAsOverdueAndLeaveScopedCacheIntact() {
        val data = snapshot(row("expired", now - 1), row("exact", now), row("next", now + 1), row("undated"))
        val before = data.toString()
        val current = studyJournal(data, now)
        assertEquals(listOf("expired", "exact", "next", "undated"), current.tasks.map { it.title })
        assertEquals(listOf(JournalGroup.Overdue, JournalGroup.Overdue, JournalGroup.Soon, JournalGroup.Undated),
            current.tasks.map { it.group })
        assertTrue(current.tasks[0].overdue)
        assertEquals("已逾期", current.tasks[0].remaining)
        assertEquals("已逾期", current.tasks[1].remaining)
        assertEquals(1L, current.wakeAfterMillis)
        assertEquals(1, current.today)
        assertEquals("4 项 · 今日 1 项", homeTaskSummary(data, current))
        val later = studyJournal(data, now + 1)
        assertEquals(listOf("expired", "exact", "next", "undated"), later.tasks.map { it.title })
        assertEquals(3, later.tasks.count { it.group == JournalGroup.Overdue })
        assertEquals(0, later.today)
        assertEquals("4 项 · 今日 0 项", homeTaskSummary(data, later))
        assertEquals(before, data.toString())
    }

    @Test fun boundariesSortChronologicallyAndNeverDuplicateGroups() {
        val data = snapshot(row("undated"), row("tomorrow", now + 24 * hour), row("later", now + 48 * hour),
            row("today", now + 3 * hour + 1), row("urgent", now + 3 * hour), row("first", now + hour))
        val shown = studyJournal(data, now)
        assertEquals(listOf("first", "urgent", "today", "tomorrow", "later", "undated"), shown.tasks.map { it.title })
        assertEquals(listOf(JournalGroup.Soon, JournalGroup.Today, JournalGroup.Tomorrow, JournalGroup.Later,
            JournalGroup.Undated), shown.tasks.map { it.group }.distinct())
        assertEquals(1L, shown.wakeAfterMillis)
        assertEquals(3, shown.today)
        assertEquals(3, studyJournal(data, now + 1).tasks.count { it.group == JournalGroup.Soon })
    }

    @Test fun threeHourWindowAcrossShanghaiMidnightIsNotAlwaysToday() {
        val late = time("2026-12-17T23:30")
        val data = snapshot(row("before", late + hour / 4), row("after", late + hour))
        val shown = studyJournal(data, late)
        assertTrue(shown.tasks.all { it.group == JournalGroup.Soon })
        assertEquals(1, shown.today)
        assertEquals("before", shown.visible(JournalFilter.Today).single().title)
        assertEquals("after", shown.visible(JournalFilter.Recent).single().title)
        assertEquals("after", studyJournal(data, late + hour / 2).visible(JournalFilter.Today).single().title)
    }

    @Test fun filtersPartitionByLocalDayAndRetainUnrecognizedDeadlines() {
        val data = snapshot(row("next", now + 24 * hour), row("day3", now + 72 * hour),
            row("later", now + 96 * hour), row("unknown").put("due", "待公布"))
        val shown = studyJournal(data, now)
        assertTrue(shown.visible(JournalFilter.Today).isEmpty())
        assertEquals(listOf("next","day3"), shown.visible(JournalFilter.Recent).map { it.title })
        assertEquals(listOf("later","unknown"), shown.visible(JournalFilter.Other).map { it.title })
        assertEquals("待公布", shown.tasks.last().dateLabel)
        assertFalse(shown.urgent)
    }

    @Test fun listMayTrimAnExactRepeatedCourseButDetailKeepsTheOriginal() {
        val shown = studyJournal(snapshot(row("大学英语：单元测试").put("course", "大学英语"),
            row("大学英语语法").put("course","大学英语")), now)
        assertEquals("单元测试", shown.tasks.first().shortTitle)
        assertEquals("大学英语：单元测试", shown.tasks.first().title)
        assertEquals("大学英语语法", shown.tasks.last().shortTitle)
    }

    @Test fun noSessionOrFailedSyncNeverMeansAllDone() {
        val data = snapshot(row("cached", now - 1))
        assertEquals("1 项 · 今日 0 项", homeTaskSummary(data, studyJournal(data, now)))
        data.put("authRequired", true)
        assertEquals("登录学习通", homeTaskSummary(data, studyJournal(data, now)))
        val signedOut = snapshot(row("unavailable")).put("connected", false)
        assertTrue(studyJournal(signedOut, now).tasks.isEmpty())
        assertTrue(studyJournal(snapshot(row("unconfirmed")).put("ready", false), now).tasks.isEmpty())
    }

    @Test fun renderedRelativeDeadlineIsNotRebasedOnEachClockTick() {
        val raw = snapshot(row("read", null).put("due", "剩余 3 小时").put("readAt", now - 2 * hour))
        val data = renderTaskDashboard(raw, java.time.LocalDate.parse("2026-12-17"))
        val shown = studyJournal(data, now)
        assertEquals(now + hour, shown.tasks.single().endAt)
        assertTrue(shown.tasks.single().previous)
        val expired = studyJournal(data, now + hour).tasks.single()
        assertTrue(expired.overdue)
        assertEquals(JournalGroup.Overdue, expired.group)
        assertEquals("已逾期", expired.remaining)
        assertEquals(1, data.getJSONArray("items").length())
    }

    @Test fun unfinishedOverdueKeepsOriginalDeadlineAndStatus() {
        val raw = snapshot(
            row("作业", null).put("due", "已截止").put("deadline", "2026-12-16 21:00").put("status", "未交")
        )
        val data = renderTaskDashboard(raw, java.time.LocalDate.parse("2026-12-17"))
        val task = studyJournal(data, now).tasks.single()
        assertTrue(task.overdue)
        assertEquals(JournalGroup.Overdue, task.group)
        assertEquals("2026年12月16日 21:00", task.dateLabel)
        assertEquals("已逾期 15 小时", task.remaining)
        assertEquals("2026-12-16 21:00", task.deadline)
        assertEquals("未交", task.status)
        assertEquals("1 项 · 今日 0 项", homeTaskSummary(data, studyJournal(data, now)))
    }

    @Test fun onlyExplicitCompletionHidesRows() {
        val data = snapshot(
            row("done", now - hour).put("status", "已完成"),
            row("submitted", now - hour).put("status", "已提交"),
            row("handed", now - hour).put("status", "已交"),
            row("graded", now - hour).put("status", "已批阅"),
            row("closed", now - hour).put("status", "已截止"),
            row("expired-status", now - hour).put("status", "已过期")
        )
        val shown = studyJournal(data, now)
        assertEquals(listOf("closed", "expired-status"), shown.tasks.map { it.title })
        assertTrue(shown.tasks.all { it.group == JournalGroup.Overdue })
        assertEquals(2, shown.visible(JournalFilter.All).size)
        assertEquals(2, shown.visible(JournalFilter.Other).size)
        assertTrue(shown.visible(JournalFilter.Today).isEmpty())
        assertTrue(shown.visible(JournalFilter.Recent).isEmpty())
    }

    @Test fun overdueCueWithoutTimestampStillCountsAsOverdueNotUndated() {
        val raw = snapshot(
            row("closed", null).put("due", "已截止").put("deadline", "").put("status", "未交"),
            row("unparsed", null).put("due", "已截止").put("deadline", "9月31日 25:00").put("status", "未交")
        )
        val data = renderTaskDashboard(raw, java.time.LocalDate.parse("2026-12-17"))
        val shown = studyJournal(data, now)
        assertEquals(listOf("closed", "unparsed"), shown.tasks.map { it.title })
        assertTrue(shown.tasks.all { it.overdue && it.group == JournalGroup.Overdue })
        assertEquals("已截止", shown.tasks[0].dateLabel)
        assertEquals("已逾期", shown.tasks[0].remaining)
        assertEquals("已截止", shown.tasks[0].deadline)
        assertEquals("9月31日 25:00", shown.tasks[1].dateLabel)
        assertEquals("已逾期", shown.tasks[1].remaining)
        assertEquals("9月31日 25:00", shown.tasks[1].deadline)
        assertTrue(shown.tasks.none { it.dateLabel == "暂无截止时间" })
    }

    @Test fun unparsedDeadlineIsDisplayedVerbatimWhileTrulyMissingStaysUndated() {
        val raw = snapshot(
            row("unreadable", null).put("due", "").put("deadline", "下周五 23:59").put("status", "未交"),
            row("missing", null).put("due", "").put("deadline", "").put("status", "未交"),
            row("pending-notice", null).put("due", "待公布").put("status", "未交")
        )
        val data = renderTaskDashboard(raw, java.time.LocalDate.parse("2026-12-17"))
        val shown = studyJournal(data, now)
        val unreadable = shown.tasks.single { it.title == "unreadable" }
        assertFalse(unreadable.overdue)
        assertEquals(JournalGroup.Undated, unreadable.group)
        assertEquals("下周五 23:59", unreadable.dateLabel)
        assertEquals("下周五 23:59", unreadable.deadline)
        assertFalse(unreadable.dateLabel == "暂无截止时间")
        val missing = shown.tasks.single { it.title == "missing" }
        assertEquals(JournalGroup.Undated, missing.group)
        assertEquals("暂无截止时间", missing.dateLabel)
        val notice = shown.tasks.single { it.title == "pending-notice" }
        assertEquals("待公布", notice.dateLabel)
    }

    @Test fun overdueAppearsInOtherFilterWithoutDoubleCountingToday() {
        val data = snapshot(
            row("overdueToday", now - hour),
            row("today", now + hour),
            row("recent", now + 25 * hour),
            row("later", now + 96 * hour),
            row("undated")
        )
        val shown = studyJournal(data, now)
        assertTrue(shown.tasks.first { it.title == "overdueToday" }.overdue)
        assertEquals(1, shown.today)
        assertEquals(listOf("today"), shown.visible(JournalFilter.Today).map { it.title })
        assertEquals(listOf("recent"), shown.visible(JournalFilter.Recent).map { it.title })
        assertEquals(listOf("overdueToday", "later", "undated"), shown.visible(JournalFilter.Other).map { it.title })
        assertEquals(shown.tasks.size,
            listOf(JournalFilter.Today, JournalFilter.Recent, JournalFilter.Other).sumOf { shown.visible(it).size })
    }
}
