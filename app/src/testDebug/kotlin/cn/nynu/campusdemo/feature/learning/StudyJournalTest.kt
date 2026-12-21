package cn.nynu.campusdemo

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyJournalTest {
    private fun time(value: String) = LocalDateTime.parse(value).atZone(campusZone).toInstant().toEpochMilli()
    private val now = time("2026-12-17T12:00:00")
    private val hour = 3_600_000L
    private fun row(title: String, end: Long? = null) = JSONObject().put("title", title).put("endAt", end)
    private fun snapshot(vararg rows: JSONObject) = JSONObject().put("connected", true).put("ready", true)
        .put("format", 2).put("synced", now).put("items", JSONArray().apply { rows.forEach { put(it) } })

    @Test fun expiresExactlyAtDeadlineAndLeavesScopedCacheIntact() {
        val data = snapshot(row("expired", now - 1), row("exact", now), row("next", now + 1), row("undated"))
        val before = data.toString()
        val current = studyJournal(data, now)
        assertEquals(listOf("next", "undated"), current.tasks.map { it.title })
        assertEquals(1L, current.wakeAfterMillis)
        assertEquals("2 项 · 今日 1 项", homeTaskSummary(data, current))
        val later = studyJournal(data, now + 1)
        assertEquals(listOf("undated"), later.tasks.map { it.title })
        assertEquals("1 项 · 今日 0 项", homeTaskSummary(data, later))
        assertEquals(before, data.toString())
    }

    @Test fun boundariesSortChronologicallyAndNeverDuplicateGroups() {
        val data = snapshot(row("undated"), row("tomorrow", now + 24 * hour), row("later", now + 48 * hour),
            row("today", now + 3 * hour + 1), row("urgent", now + 3 * hour), row("first", now + hour))
        val shown = studyJournal(data, now)
        assertEquals(listOf("first", "urgent", "today", "tomorrow", "later", "undated"), shown.tasks.map { it.title })
        assertEquals(JournalGroup.entries.toList(), shown.tasks.map { it.group }.distinct())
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
        assertEquals("暂无待办", homeTaskSummary(data, studyJournal(data, now)))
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
        assertTrue(studyJournal(data, now + hour).tasks.isEmpty())
        assertEquals(1, data.getJSONArray("items").length())
    }
}
