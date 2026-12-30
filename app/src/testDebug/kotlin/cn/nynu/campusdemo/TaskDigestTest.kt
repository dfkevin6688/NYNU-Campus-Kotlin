package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import cn.nynu.campusdemo.feature.learning.renderTasks
import cn.nynu.campusdemo.feature.home.homeTaskSummary
import cn.nynu.campusdemo.feature.learning.studyJournal

class TaskDigestTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun renderTasks_recomputesHotOnShanghaiMidnightBoundaries() {
        val day = LocalDate.of(2024, 5, 20)
        val start = startMillis(day)
        val nextStart = startMillis(day.plusDays(1))
        val raw = snapshot(
            item("before", start - 1L),
            item("atStart", start),
            item("afterStart", start + 1L),
            item("lastMillis", nextStart - 1L),
            item("nextStart", nextStart)
        )

        val rendered = renderTasks(raw, day)
        assertFalse(hot(rendered, "before"))
        assertTrue(hot(rendered, "atStart"))
        assertTrue(hot(rendered, "afterStart"))
        assertTrue(hot(rendered, "lastMillis"))
        assertFalse(hot(rendered, "nextStart"))
    }

    @Test
    fun renderTasks_recomputesHotAcrossDays() {
        val day = LocalDate.of(2024, 5, 20)
        val endAt = startMillis(day) + 1L
        val raw = snapshot(item("跨日", endAt))

        assertTrue(hot(renderTasks(raw, day), "跨日"))
        assertFalse(hot(renderTasks(raw, day.plusDays(1)), "跨日"))
    }

    @Test
    fun homeTaskSummary_countsOnlyHotAndIgnoresMissingEndAt() {
        val day = LocalDate.of(2024, 5, 20)
        val raw = snapshot(
            item("今日", startMillis(day) + 60_000L),
            item("无结束时间")
        )

        val rendered = renderTasks(raw, day)
        assertEquals("2 项 · 今日 1 项", homeTaskSummary(rendered, studyJournal(rendered, startMillis(day))))
    }

    private fun startMillis(day: LocalDate): Long =
        day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun snapshot(vararg items: JSONObject): String =
        JSONObject()
            .put("connected", true)
            .put("ready", true)
            .put("items", JSONArray().apply { items.forEach { put(it) } })
            .toString()

    private fun item(title: String, endAt: Long? = null): JSONObject =
        JSONObject().put("title", title).apply {
            if (endAt != null) put("endAt", endAt)
        }

    private fun hot(snapshot: JSONObject, title: String): Boolean {
        val items = snapshot.getJSONArray("items")
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            if (item.optString("title") == title) {
                return item.optBoolean("hot", false)
            }
        }
        throw AssertionError("missing item: $title")
    }
}
