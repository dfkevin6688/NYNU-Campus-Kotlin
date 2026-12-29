package cn.nynu.campusdemo

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningManualMode
import cn.nynu.campusdemo.feature.learning.LearningManualRead
import cn.nynu.campusdemo.feature.learning.LearningManualReply
import cn.nynu.campusdemo.feature.learning.LearningTerm
import cn.nynu.campusdemo.feature.learning.nativeLearningPick
import cn.nynu.campusdemo.feature.learning.commitLearningPick
import cn.nynu.campusdemo.feature.learning.needsAssignmentRead
import cn.nynu.campusdemo.feature.learning.manualLearningResult
import cn.nynu.campusdemo.feature.learning.nativeLearningDashboard
import cn.nynu.campusdemo.feature.learning.scopedLearningState
import cn.nynu.campusdemo.feature.learning.fetchManualLearning
import cn.nynu.campusdemo.feature.learning.checkedLearningSelection
import cn.nynu.campusdemo.feature.learning.manualLearningNeedsLogin
import cn.nynu.campusdemo.feature.learning.markManualLearningLoginRequired
import cn.nynu.campusdemo.feature.learning.activeLearningTerm

class LearningTaskModuleTest {
    private val term = LearningTerm(LocalDate.of(2026, 9, 7), listOf("A", "B"))
    private fun arr(vararg values: Any) = JSONArray(values.toList())
    private fun row(id: String, name: String) = JSONObject().put("id", id).put("name", name).put("suggested", true)
    private fun item(course: String, id: String, name: String) = JSONObject()
        .put("course", course).put("courseId", id).put("title", name).put("due", "").put("status", "待提交")
    private fun reply(ts: Long, rows: JSONArray, checked: JSONArray, scanned: Int, partial: Boolean = false) =
        JSONObject().put("synced", ts).put("items", rows).put("checkedCourseIds", checked)
            .put("scanned", scanned).put("total", 2).put("partialFullScan", partial)

    @Test fun manualSelectionUsesKnownCourseIdsAndExplicitEmptyDoesNotRead() {
        val catalog = arr(row("1:1", "A"), row("", "unknown"), row("2:2", "B"))
        val choice = nativeLearningPick(catalog, arr(), term)
        val cache = commitLearningPick(null, "scope-a", choice)
        assertFalse(needsAssignmentRead(cache, term, LearningManualMode.Sync))
        assertTrue(needsAssignmentRead(cache, term, LearningManualMode.Courses))
        assertTrue(needsAssignmentRead(cache, term, LearningManualMode.Full))
        assertEquals(2, choice.getJSONArray("known").length())
        assertThrows(IllegalArgumentException::class.java) { nativeLearningPick(catalog, arr("3:3"), term) }
        assertEquals("[\"1:1\"]", nativeLearningPick(catalog, arr("1:1", "1:1"), term).getJSONArray("selected").toString())
        assertTrue(needsAssignmentRead(commitLearningPick(cache, "scope-a", null), term, LearningManualMode.Sync))
    }

    @Test fun fullPartialOnlyReplacesSuccessfullyReadCoursesAndDoesNotAdvanceSweep() {
        val first = manualLearningResult(null, reply(100, arr(item("A", "1:1", "old A"), item("B", "2:2", "old B")),
            arr("1:1", "2:2"), 2), "scope-a", term, LearningManualMode.Full)
        val update = manualLearningResult(first, reply(200, arr(item("A", "1:1", "new A")),
            arr("1:1"), 1, true), "scope-a", term, LearningManualMode.Full)
        val homework = update.getJSONObject("homework")
        assertEquals(100L, homework.getLong("sweepAt"))
        val rows = nativeLearningDashboard(update, term).getJSONArray("items")
        assertEquals("new A", rows.getJSONObject(0).getString("title"))
        assertEquals("old B", rows.getJSONObject(1).getString("title"))
        assertThrows(IllegalArgumentException::class.java) {
            manualLearningResult(update, reply(250, arr(), arr(), 0, true), "scope-a", term, LearningManualMode.Full)
        }
    }

    @Test fun alreadyNewerAndForeignCacheCannotBeSilentlyReplacedOrMerged() {
        val base = manualLearningResult(null, reply(100, arr(item("A", "1:1", "recent")), arr("1:1"), 1),
            "scope-a", term, LearningManualMode.Full)
        assertNull(scopedLearningState(base.toString(), "scope-b"))
        assertThrows(IllegalArgumentException::class.java) {
            manualLearningResult(base, reply(90, arr(item("A", "1:1", "old")), arr("1:1"), 1),
                "scope-a", term, LearningManualMode.Full)
        }
        val pickedNone = commitLearningPick(base, "scope-a", nativeLearningPick(arr(row("1:1", "A")), arr(), term))
        assertEquals(0, nativeLearningDashboard(pickedNone, term).getJSONArray("items").length())
        assertEquals(1, pickedNone.getJSONObject("homework").getJSONArray("items").length())
        val explicitlyFull = manualLearningResult(pickedNone, reply(120, arr(item("A", "1:1", "full")),
            arr("1:1"), 1), "scope-a", term, LearningManualMode.Full)
        assertEquals(1, nativeLearningDashboard(explicitlyFull, term).getJSONArray("items").length())
    }


    @Test fun manualContinuationOnlyRunsForActiveOwnerAndDoesNotRequestExplicitEmpty() = runTest {
        val none = nativeLearningPick(arr(row("1:1", "A")), arr(), term)
        val state = commitLearningPick(null, "scope-a", none)
        val noRead = fetchManualLearning(state, term, LearningManualMode.Sync, { true }) {
            error("explicitly empty scope must not send a read")
        }
        assertEquals(LearningManualRead.NoSelection, noRead)
        var active = true
        val late = fetchManualLearning(state, term, LearningManualMode.Full, { active }) { raw ->
            assertTrue(JSONObject(raw).getBoolean("full"))
            active = false
            LearningManualReply(reply(100, arr(), arr("1:1"), 1))
        }
        assertEquals(LearningManualRead.Inactive, late)
        val inactive = fetchManualLearning(state, term, LearningManualMode.Sync, { false }) {
            error("inactive account must not send a read")
        }
        assertEquals(LearningManualRead.Inactive, inactive)
    }

    @Test fun oldSelectionDoesNotMatchANewerManualPick() = runTest {
        val cards = arr(row("1:1", "A"), row("2:2", "B"))
        val first = commitLearningPick(null, "scope-a", nativeLearningPick(cards, arr("1:1"), term))
        val next = commitLearningPick(first, "scope-a", nativeLearningPick(cards, arr("2:2"), term))
        val received = fetchManualLearning(first, term, LearningManualMode.Sync, { true }) { raw ->
            assertEquals("[\"1:1\"]", JSONObject(raw).getJSONArray("selected").toString())
            LearningManualReply()
        } as LearningManualRead.Received
        assertEquals(setOf("1:1"), received.selectedAtStart)
        assertNotEquals(checkedLearningSelection(next, term), received.selectedAtStart)
    }


    @Test fun onlyAuthenticationFailurePersistsAndDoesNotDeleteCachedAssignments() {
        assertTrue(manualLearningNeedsLogin(LearningManualReply(auth = true, error = "请登录学习通")))
        for (error in listOf("官方验证超时", "已取消学习通验证", "读取中断"))
            assertFalse(manualLearningNeedsLogin(LearningManualReply(auth = true, error = error)))
        assertFalse(manualLearningNeedsLogin(LearningManualReply(error = "暂未识别课程页面", auth = false)))
        val base = manualLearningResult(null, reply(100, arr(item("A", "1:1", "last good")), arr("1:1"), 1),
            "scope-a", term, LearningManualMode.Full)
        val failed = markManualLearningLoginRequired(base, "scope-a")
        assertTrue(failed.getBoolean("authRequired"))
        assertEquals(base.getJSONObject("homework").toString(), failed.getJSONObject("homework").toString())
        assertFalse(markManualLearningLoginRequired(base, "other-scope").has("homework"))
    }


    @Test fun chosenCourseFiltersTheOfflineViewButDoesNotEraseExistingRecords() {
        val base = manualLearningResult(null, reply(100,
            arr(item("A", "1:1", "keep A"), item("B", "2:2", "keep B")), arr("1:1", "2:2"), 2),
            "scope-a", term, LearningManualMode.Full)
        val picked = commitLearningPick(base, "scope-a",
            nativeLearningPick(arr(row("1:1", "A"), row("2:2", "B")), arr("2:2"), term))
        val view = nativeLearningDashboard(picked, term).getJSONArray("items")
        assertEquals(1, view.length())
        assertEquals("keep B", view.getJSONObject(0).getString("title"))
        assertEquals(2, picked.getJSONObject("homework").getJSONArray("items").length())
    }

    @Test fun configuredAcademicTermMatchesLegacyCalendarWithoutATimetable() {
        assertEquals(term.copy(names = emptyList()), activeLearningTerm(null, LocalDate.of(2026, 12, 15)))
        assertNull(activeLearningTerm(null, LocalDate.of(2027, 1, 25)))
    }
}
