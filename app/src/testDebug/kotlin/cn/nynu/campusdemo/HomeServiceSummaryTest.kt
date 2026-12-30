package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.home.HomeWaterTotal
import cn.nynu.campusdemo.feature.learning.JournalFilter
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.feature.laundry.laundryOrder
import cn.nynu.campusdemo.feature.home.washerCountdown
import cn.nynu.campusdemo.feature.laundry.activeWasherUntil
import cn.nynu.campusdemo.feature.home.homeWaterTotals
import cn.nynu.campusdemo.feature.home.homeTaskSummary
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.learning.studyJournal

class HomeServiceSummaryTest {
    @Test fun onlyCurrentRunningOrderHasCountdown() {
        val order = laundryOrder(JSONObject().put("status", 40).put("remainTime", 120).put("now", 1000))
            .put("id", "3").toString()
        assertEquals("剩余 2 分钟", washerCountdown(activeWasherUntil("3", order), 1000))
        assertNull(washerCountdown(activeWasherUntil("4", order), 1000))
        assertNull(washerCountdown(activeWasherUntil("3", order), 121000))
        assertEquals(0L, activeWasherUntil(null, order))
        assertEquals(0L, activeWasherUntil("3", "broken"))
    }

    @Test fun waterTotalsRespectDateAndEstimateLabel() {
        val date = java.time.LocalDate.parse("2026-12-18")
        val measured = "2026-12-18|420|2"
        assertEquals(HomeWaterTotal(420, 2, false), homeWaterTotals(date, measured, "2026-12-17|220|1"))
        assertEquals(HomeWaterTotal(688, 3, true), homeWaterTotals(date, measured, "2026-12-18|268|1"))
        assertNull(homeWaterTotals(date.plusDays(1), measured, ""))
    }

    @Test
    fun homeSummary_connectedNotTrue_returnsLogin() {
        val missingConnected = JSONObject()
            .put("ready", true)
            .put("items", JSONArray())
        assertEquals("登录学习通", homeTaskSummary(missingConnected))

        val falseConnected = JSONObject()
            .put("connected", false)
            .put("ready", true)
            .put("items", JSONArray())
        assertEquals("登录学习通", homeTaskSummary(falseConnected))
    }

    @Test
    fun homeSummary_readyNotTrue_returnsSync() {
        val missingReady = JSONObject()
            .put("connected", true)
            .put("items", JSONArray())
        assertEquals("待同步", homeTaskSummary(missingReady))

        val falseReady = JSONObject()
            .put("connected", true)
            .put("ready", false)
            .put("items", JSONArray())
        assertEquals("待同步", homeTaskSummary(falseReady))
    }

    @Test
    fun homeSummary_noValidItems_returnsNoTodo() {
        val items = JSONArray()
            .put(JSONObject().put("title", "").put("hot", true))
            .put("not an object")
        val snapshot = JSONObject()
            .put("connected", true)
            .put("ready", true)
            .put("items", items)
        assertEquals("暂无待办", homeTaskSummary(snapshot))
    }

    @Test
    fun homeSummary_countsNonEmptyTitlesAndIgnoresStaleHotFlags() {
        val now = java.time.LocalDateTime.parse("2026-12-17T10:00").atZone(campusZone).toInstant().toEpochMilli()
        val items = JSONArray()
            .put(JSONObject().put("title", "A").put("endAt", now + 60_000L).put("hot", false))
            .put(JSONObject().put("title", "B").put("hot", true))
            .put(JSONObject().put("title", "").put("hot", true))
            .put(JSONObject().put("hot", true))
            .put("not an object")
        val snapshot = JSONObject()
            .put("connected", true)
            .put("ready", true)
            .put("items", items)
        val journal = studyJournal(snapshot, now)
        assertEquals("A", journal.visible(JournalFilter.Today).single().title)
        assertEquals(JournalGroup.Undated, journal.tasks.last().group)
        assertEquals("2 项 · 今日 1 项", homeTaskSummary(snapshot, journal))
    }

    @Test
    fun washerCountdown_boundaries() {
        val zero = 0.toLong()
        val oneMs = 1.toLong()
        val minuteMs = (60 * 1000).toLong()
        val dayMs = (24 * 60 * 60 * 1000).toLong()
        val now = 1000.toLong()

        assertNull(washerCountdown(now, now))
        assertNull(washerCountdown(now - oneMs, now))
        assertNull(washerCountdown(zero, now))
        assertNull(washerCountdown(now, zero))
        assertNull(washerCountdown(now + dayMs + oneMs, now))

        assertEquals("剩余 1440 分钟", washerCountdown(now + dayMs, now))
        assertEquals("剩余 1 分钟", washerCountdown(now + oneMs, now))
        assertEquals("剩余 2 分钟", washerCountdown(now + minuteMs + oneMs, now))
    }
}
