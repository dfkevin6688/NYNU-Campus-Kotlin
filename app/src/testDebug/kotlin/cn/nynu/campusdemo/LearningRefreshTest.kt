package cn.nynu.campusdemo

import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningPlan
import cn.nynu.campusdemo.feature.learning.LearningReader
import cn.nynu.campusdemo.feature.learning.LearningWindow
import cn.nynu.campusdemo.feature.learning.renderTasks
import cn.nynu.campusdemo.feature.learning.learningPlan
import cn.nynu.campusdemo.feature.learning.runLearningRefresh
import cn.nynu.campusdemo.feature.learning.projectLearningTasks
import cn.nynu.campusdemo.feature.learning.acceptLearningHandoff
import cn.nynu.campusdemo.feature.learning.mergeHomework

class LearningRefreshTest {
    private val start = LocalDate.of(2026, 9, 7)
    private val term = start.toString()
    private val now = 100_000_000L
    private fun row(id: String = "1:1", title: String = "旧") = JSONObject()
        .put("title", title).put("course", "统计").put("due", "剩余 1 天")
        .put("status", "待办").put("courseId", id)
    private fun cache() = JSONObject().put("scope", "A").put("connected", true)
        .put("homework", JSONObject().put("start", term).put("synced", now - 1000)
            .put("sweepAt", now - 2000).put("items", JSONArray().put(row()).put(row("2:2", "保留"))))
    private fun result() = JSONObject().put("scanned", 1).put("total", 2)
        .put("checkedCourseIds", JSONArray().put("1:1")).put("synced", now)
        .put("items", JSONArray().put(row(title = "新"))).put("manualSelection", true)
    private class Fake(val read: suspend (String) -> JSONObject?) : LearningReader {
        val calls = mutableListOf<String>()
        override suspend fun assignments(scope: String): JSONObject? {
            calls += "sweep"
            return read(scope)
        }
    }

    @Test fun disabledBusyOfflineUnauthenticatedAndFreshDoNothing() {
        assertNull(learningPlan(cache(), term, now, false, true, false))
        assertNull(learningPlan(cache(), term, now, true, false, false))
        assertNull(learningPlan(cache(), term, now, true, true, true))
        assertNull(learningPlan(cache(), "", now, true, true, false))
        assertNull(learningPlan(cache().put("connected", false), term, now, true, true, false))
        assertNull(learningPlan(cache().put("connected", true).put("authRequired", true), term, now, true, true, false))
        assertNull(learningPlan(cache(), term, now, true, true, false))
    }

    @Test fun sixHoursClockRollbackAndNewTerm() {
        val c = cache()
        fun due() = learningPlan(c, term, now, true, true, false)
        val work = c.getJSONObject("homework")
        work.put("sweepAt", now - 21_600_000 + 1)
        assertNull(due())
        work.put("sweepAt", now - 21_600_000)
        assertEquals(LearningPlan(true), due())
        work.put("sweepAt", now + 1)
        assertEquals(LearningPlan(true), due())
        assertEquals(LearningPlan(true), learningPlan(cache(), "NEXT", now, true, true, false))
    }

    @Test fun foregroundAndTabCompeteForOneClaim() {
        val gate = LearningWindow()
        assertTrue(gate.claim("A", term))
        assertFalse(gate.claim("A", term))
        gate.background()
        assertTrue(gate.claim("A", term))
        assertTrue(gate.claim("B", term))
        assertTrue(gate.claim("B", "NEXT"))
        assertFalse(gate.claim("", term))
    }

    @Test fun sweepUpdatesHomeworkAndPublishes() = runTest {
        val c = cache()
        val reader = Fake { result() }
        var view: JSONObject? = null
        runLearningRefresh(c, start, listOf("统计"), LearningPlan(true), reader, { now }, { true })
            { state, changed -> if (changed) view = projectLearningTasks(state.getJSONObject("homework"), start, listOf("统计")) }
        assertEquals(listOf("sweep"), reader.calls)
        assertEquals("新", view!!.getJSONArray("items").getJSONObject(0).getString("title"))
        assertEquals(now, c.getJSONObject("homework").getLong("sweepAt"))
    }

    @Test fun noCoverageFailureOrLateAccountNeverPublish() = runTest {
        for (kind in listOf("empty", "late", "failed", "partial")) {
            var live = true
            val reader = Fake {
                when (kind) {
                    "empty" -> result().put("scanned", 0).put("items", JSONArray())
                    "late" -> result().also { live = false }
                    "partial" -> result().put("partialFullScan", true)
                    else -> null
                }
            }
            val c = cache()
            val old = c.toString()
            runLearningRefresh(c, start, listOf("统计"), LearningPlan(true), reader, { now }, { live })
                { _, _ -> fail("must not publish " + kind) }
            assertEquals(listOf("sweep"), reader.calls)
            assertEquals(old, c.toString())
        }
    }

    @Test fun cancellationDoesNotPublish() = runTest {
        val started = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<JSONObject?>()
        val reader = Fake { started.complete(Unit); blocked.await() }
        val job = launch {
            runLearningRefresh(cache(), start, listOf("统计"), LearningPlan(true), reader, { now }, { true })
                { _, _ -> fail("cancelled") }
        }
        started.await()
        job.cancelAndJoin()
        blocked.complete(result())
        assertTrue(job.isCancelled)
    }

    @Test fun nonDuePlanDoesNothing() = runTest {
        val c = cache()
        val old = c.toString()
        val reader = Fake { fail(); null }
        runLearningRefresh(c, start, listOf("统计"), LearningPlan(false), reader, { now }, { true }) { _, _ -> fail() }
        assertTrue(reader.calls.isEmpty())
        assertEquals(old, c.toString())
    }

    @Test fun invalidOrBusyBridgeSnapshotCannotEraseGoodCache() {
        val c = cache()
        val next = cache().put("busy", true)
        assertNull(acceptLearningHandoff(c, next, "A"))
        next.put("busy", false)
        assertNotNull(acceptLearningHandoff(c, next, "A"))
        next.getJSONObject("homework").put("synced", 1)
        assertNull(acceptLearningHandoff(c, next, "A"))
        next.remove("homework")
        assertNull(acceptLearningHandoff(c, next, "A"))
        val stale = renderTasks(projectLearningTasks(c.getJSONObject("homework"), start,
            listOf("统计")).toString(), start.plusDays(140))
        assertFalse(stale.getBoolean("ready"))
        assertEquals(0, stale.getJSONArray("items").length())
    }

    @Test fun handoffAllowsOnlyApprovedFieldsAndRejectsStaleEmpty() {
        val incoming = cache().put("busy", false)
        val work = incoming.getJSONObject("homework")
        work.put("extra", "unwanted")
        work.getJSONArray("items").getJSONObject(0).put("private", "unwanted")
        val imported = acceptLearningHandoff(null, incoming, "A")!!
        assertFalse(imported.toString().contains("unwanted"))
        work.put("items", JSONArray())
        assertNull(acceptLearningHandoff(imported, incoming, "A"))
        assertEquals(2, imported.getJSONObject("homework").getJSONArray("items").length())
        work.put("start", "not-a-term")
        assertNull(acceptLearningHandoff(null, incoming, "A"))
    }

    @Test fun emptyManualSelectionNeverFallsBackToScanningAll() = runTest {
        val c = cache().put("pick", JSONObject().put("start", term)
            .put("known", JSONArray().put("1:1")).put("selected", JSONArray()))
        val reader = Fake { fail(); null }
        runLearningRefresh(c, start, listOf("统计"), LearningPlan(true), reader, { now }, { true })
            { _, _ -> fail("must not publish") }
        assertTrue(reader.calls.isEmpty())
    }

    @Test fun ambiguousEmptyResponseIsNotConfirmedEmpty() {
        val old = cache().getJSONObject("homework")
        val data = result().put("items", JSONArray()).put("scanned", 0)
        val request = JSONObject().put("data", data).put("homework", old).put("start", term)
        assertThrows(IllegalArgumentException::class.java) { mergeHomework(request) }
        data.put("scanned", 1)
        assertEquals(0, mergeHomework(request).getJSONArray("items").length())
    }
}
