package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.HomeworkPortalAssignments
import cn.nynu.campusdemo.feature.learning.HomeworkReadState
import cn.nynu.campusdemo.feature.learning.JournalGroup
import cn.nynu.campusdemo.feature.learning.StudyJournal
import cn.nynu.campusdemo.feature.learning.mergeHomework
import cn.nynu.campusdemo.feature.learning.studyJournal

/**
 * AND-018 无编号同名异期作业不再互相覆盖；AND-019 显式“未交”的逾期组合保留，已交仍过滤。
 * 断言最终读回快照与看板结果，而不只检查解析列表长度。
 */
class HomeworkIdentityStatusTest {
    private val courseA = JSONObject().put("name", "样例课程").put("url", "https://mooc1.chaoxing.com/course-a")
    private val courseB = JSONObject().put("name", "另一门课").put("url", "https://mooc1.chaoxing.com/course-b")

    private fun row(
        title: String,
        status: String = "未交",
        workId: String = "",
        due: String = "",
        deadline: String = "",
    ) = JSONObject().put("title", title).put("rawStatus", status)
        .put("workId", workId).put("due", due).put("deadline", deadline)

    private fun page(index: Int = 1, more: Boolean = false, vararg rows: JSONObject): JSONObject {
        val fields = JSONArray()
        rows.forEach { fields.put(it) }
        return JSONObject().put("index", index).put("more", more)
            .put("section", "作业").put("assignmentFields", fields)
    }

    private fun read(course: JSONObject, vararg pages: JSONObject): HomeworkReadState {
        val state = HomeworkReadState()
        pages.forEachIndexed { i, observed ->
            val normalized = HomeworkPortalAssignments.normalize(observed)
            assertFalse("normalize failed: $normalized", normalized.has("error"))
            val next = HomeworkSyncReadback.acceptPage(state, course, normalized, null, true) { "1:1" }
            if (i < pages.lastIndex) assertEquals(i + 2, next)
        }
        return state
    }

    private fun items(state: HomeworkReadState, now: Long = 1_800_000_000_000L): JSONArray =
        state.snapshot(true, 1, 1, JSONArray(), JSONArray(), false, false, false, "", null, now)
            .getJSONArray("items")

    private fun board(state: HomeworkReadState, now: Long = 1_800_000_000_000L): StudyJournal {
        val snapshot = state.snapshot(true, 1, 1, JSONArray(), JSONArray(), false, false, false, "", null, now)
        val merged = mergeHomework(JSONObject().put("data", snapshot).put("start", ""))
        val dashboard = JSONObject().put("ready", true).put("connected", true)
            .put("synced", now).put("items", merged.getJSONArray("items"))
        return studyJournal(dashboard, now)
    }

    private fun deadlines(state: HomeworkReadState): List<String> {
        val out = items(state)
        return (0 until out.length()).map { out.getJSONObject(it).getString("deadline") }.sorted()
    }

    // ------------------------------------------------------------------ AND-018

    @Test fun sameCourseSameTitleWithoutWorkIdKeepsDifferentDeadlinesInSnapshotAndBoard() {
        val state = read(courseA, page(1, false,
            row("期中作业", "未交", "", "2026-12-31 23:35", "2026-12-31 23:35"),
            row("期中作业", "未交", "", "2027-01-02 18:00", "2027-01-02 18:00"),
        ))
        val out = items(state)
        assertEquals("both same-title different-deadline rows survive", 2, out.length())
        assertEquals(listOf("2026-12-31 23:35", "2027-01-02 18:00"), deadlines(state))
        val journal = board(state)
        assertEquals("both reach the dashboard", 2, journal.tasks.size)
        assertEquals(setOf("2026-12-31 23:35", "2027-01-02 18:00"), journal.tasks.map { it.deadline }.toSet())
        // 持久化条目不保留内部去重辅助字段。
        for (i in 0 until out.length()) {
            assertFalse(out.getJSONObject(i).has("key"))
            assertFalse(out.getJSONObject(i).has("fallbackKey"))
            assertFalse(out.getJSONObject(i).has("workId"))
        }
    }

    @Test fun numericTitleNeverCollidesWithRealWorkIdEvenWithoutDates() {
        // 无编号纯数字标题 vs 同值真实编号（均有日期）。
        val dated = read(courseA, page(1, false,
            row("11", "未交", "", "2026-12-31 23:35", "2026-12-31 23:35"),
            row("另一份", "未交", "11", "2027-01-02 18:00", "2027-01-02 18:00"),
        ))
        assertEquals(listOf("2026-12-31 23:35", "2027-01-02 18:00"), deadlines(dated))
        assertEquals(2, board(dated).tasks.size)

        // 都缺日期时仍按“真实编号 / 回退标识”命名空间区分。
        val undated = read(courseA, page(1, false,
            row("11", "未交", ""),
            row("十一号作业", "未交", "11"),
        ))
        assertEquals(2, items(undated).length())

        // 回退标题自身带标题值，数值展示不变。
        val normalized = HomeworkPortalAssignments.normalize(page(1, false, row("11", "未交", "")))
        val pending = normalized.getJSONArray("pending").getJSONObject(0)
        assertEquals("11", pending.getString("key"))
        assertEquals("", pending.getString("workId"))
        assertEquals("11", pending.getString("fallbackKey"))
    }

    @Test fun differentValidIdsPreservedAndSameIdStillDeduplicatesAndUpdates() {
        val distinct = read(courseA, page(1, false,
            row("作业", "未交", "1", "", "2026-12-31 23:35"),
            row("作业", "未交", "2", "", "2027-01-02 18:00"),
        ))
        assertEquals(2, items(distinct).length())

        // 同一有效编号在重复页/跨页出现时只保留一条并更新为最新内容。
        val updated = read(courseA,
            page(1, true, row("作业旧", "未交", "1", "", "2026-12-31 23:35")),
            page(2, false, row("作业新", "打回重做", "1", "", "2027-01-02 18:00")),
        )
        val out = items(updated)
        assertEquals(1, out.length())
        assertEquals("作业新", out.getJSONObject(0).getString("title"))
        assertEquals("打回重做", out.getJSONObject(0).getString("status"))
        assertEquals("2027-01-02 18:00", out.getJSONObject(0).getString("deadline"))
        assertEquals(1, board(updated).tasks.size)

        // 同页重复同一编号：后写覆盖前写。
        val samePage = read(courseA, page(1, false,
            row("同页旧", "未交", "7", "", "2026-12-20 10:00"),
            row("同页新", "未交", "7", "", "2026-12-21 10:00"),
        ))
        val single = items(samePage)
        assertEquals(1, single.length())
        assertEquals("同页新", single.getJSONObject(0).getString("title"))
    }

    @Test fun sameAssignmentLikeRowInDifferentCoursesAndMissingDateFallback() {
        val state = HomeworkReadState()
        val pageCommon = page(1, false, row("统一标题", "未交", "", "", "2026-12-31 23:35"))
        HomeworkSyncReadback.acceptPage(state, courseA, HomeworkPortalAssignments.normalize(pageCommon), null, true) { "1:1" }
        HomeworkSyncReadback.acceptPage(state, courseB, HomeworkPortalAssignments.normalize(pageCommon), null, true) { "1:2" }
        val out = items(state)
        assertEquals("different courses never merge", 2, out.length())
        assertEquals(setOf("样例课程", "另一门课"), (0 until out.length()).map { out.getJSONObject(it).getString("course") }.toSet())

        // 完全缺日期且无编号同名：没有可用稳定字段区分，按重复页去重为一条（不生成随机值）。
        val undated = read(courseA, page(1, false,
            row("无日期作业", "未交", ""),
            row("无日期作业", "未交", ""),
        ))
        assertEquals(1, items(undated).length())
        // 一个带稳定截止、一个不带：可区分，均保留。
        val mixed = read(courseA, page(1, false,
            row("同名", "未交", "", "", "2026-12-31 23:35"),
            row("同名", "未交", ""),
        ))
        assertEquals(2, items(mixed).length())
    }

    @Test fun relativeCountdownIsNotUsedAsStableIdentity() {
        // 仅相对倒计时（会变化）不应当作唯一区分依据：同一标题只在相对倒计时上不同仍按同任务合并。
        val state = read(courseA, page(1, false,
            row("倒计时作业", "未交", "", "剩余45分钟", ""),
            row("倒计时作业", "未交", "", "剩余30分钟", ""),
        ))
        assertEquals(1, items(state).length())
    }

    @Test fun halfwayFailureDoesNotCommitStagingOrOverwritePreviousSnapshot() {
        val state = HomeworkReadState()
        // 已有一份此前成功提交的完整快照。
        HomeworkSyncReadback.acceptPage(state, courseA,
            HomeworkPortalAssignments.normalize(page(1, false, row("旧作业", "未交", "1", "", "2026-12-20 10:00"))),
            null, true) { "1:1" }
        assertEquals(1, items(state).length())

        // 新一轮完整同步：第一页暂存成功，第二页中途损坏（workId 类型错误）。
        HomeworkSyncReadback.acceptPage(state, courseA,
            HomeworkPortalAssignments.normalize(page(1, true, row("新作业", "未交", "2", "", "2026-12-21 10:00"))),
            null, true) { "1:1" }
        val broken = page(2, false, row("坏页", "未交", "3", "", "2026-12-22 10:00"))
        broken.getJSONArray("assignmentFields").getJSONObject(0).put("workId", 9)
        val rejected = HomeworkPortalAssignments.normalize(broken)
        assertTrue(rejected.has("error"))
        assertFalse(rejected.has("pending"))
        assertThrows(Throwable::class.java) {
            HomeworkSyncReadback.acceptPage(state, courseA, rejected, null, true) { "1:1" }
        }
        // 半途失败：暂存的新页不提交，旧快照仍保留。
        state.skipCourse("格式变化")
        val preserved = items(state)
        assertEquals(1, preserved.length())
        assertEquals("旧作业", preserved.getJSONObject(0).getString("title"))
        assertEquals(1, board(state).tasks.size)
    }

    // ------------------------------------------------------------------ AND-019

    @Test fun explicitUnsubmittedOverdueCombinationsStayPendingAndReachOverdueBoard() {
        for (text in listOf("逾期未交", "过期未交", "　逾期未交　", "逾期　未交")) {
            val state = read(courseA, page(1, false, row("作业", text, "11", "", "2026-12-31 23:35")))
            val out = items(state)
            assertEquals("[$text] kept by reader", 1, out.length())
            val journal = board(state)
            assertEquals("[$text] one journal task", 1, journal.tasks.size)
            assertEquals("[$text] classified overdue", JournalGroup.Overdue, journal.tasks.single().group)
            assertTrue("[$text] overdue flag", journal.tasks.single().overdue)
        }
        // 状态栏/时间栏组合：状态为未交、时间栏给出上述文字，同样保留并判为逾期。
        for (due in listOf("逾期未交", "过期未交", "已逾期")) {
            val state = read(courseA, page(1, false, row("时间栏组合", "未交", "12", due, "")))
            assertEquals("[$due] kept", 1, items(state).length())
            assertEquals("[$due] overdue group", JournalGroup.Overdue, board(state).tasks.single().group)
        }
    }

    @Test fun completedStatesStillDropAndUnknownStatusesAreNotBlanketAccepted() {
        val state = read(courseA, page(1, false,
            row("已提交", "已提交", "1", "逾期未交", "2026-12-31 23:35"),
            row("已完成", "已完成", "2", "过期未交", "2026-12-31 23:35"),
            row("打回重做", "打回重做", "3", "逾期未交", "2026-12-31 23:35"),
            row("未知一", "进行中", "4", "", "2026-12-31 23:35"),
            row("未知二", "已撤回", "5", "逾期未交", "2026-12-31 23:35"),
            row("普通未交", "未交", "6", "已截止", "2026-12-31 23:35"),
        ))
        val out = items(state)
        assertEquals(listOf("打回重做", "普通未交"), (0 until out.length()).map { out.getJSONObject(it).getString("title") })
        // 打回重做 + 逾期未交 仍是需重做的待办（看板归逾期），普通未交已截止也保留。
        val journal = board(state)
        assertEquals(2, journal.tasks.size)
        assertEquals(JournalGroup.Overdue, journal.tasks.first { it.title == "打回重做" }.group)
    }

    @Test fun trueEmptyPageIsSuccessfulEmptyListWhileMalformedPageNeverOverwritesOldSnapshot() {
        val empty = HomeworkPortalAssignments.normalize(page(1, false))
        assertFalse(empty.has("error"))
        assertEquals(0, empty.getJSONArray("pending").length())
        val state = read(courseA, page(1, false, row("旧作业", "未交", "1", "", "2026-12-20 10:00")))
        assertEquals(1, items(state).length())

        // 错字段（title 缺失/类型错误）不会生成成功空列表；旧快照保持不变。
        val bad = page(1, false, row("会坏的", "未交", "2", "", "2026-12-21 10:00"))
        bad.getJSONArray("assignmentFields").getJSONObject(0).remove("title")
        val malformed = HomeworkPortalAssignments.normalize(bad)
        assertTrue(malformed.has("error"))
        assertFalse(malformed.has("pending"))
        assertThrows(Throwable::class.java) {
            HomeworkSyncReadback.acceptPage(state, courseA, malformed, null, true) { "1:1" }
        }
        assertEquals("旧作业", items(state).getJSONObject(0).getString("title"))
    }

    @Test fun and018And019TogetherKeepDistinctOverdueRowsAndTheirBoardItems() {
        val state = read(courseA, page(1, false,
            row("联测作业", "逾期未交", "", "2026-12-31 23:35", "2026-12-31 23:35"),
            row("联测作业", "过期未交", "", "2027-01-02 18:00", "2027-01-02 18:00"),
        ))
        assertEquals(listOf("2026-12-31 23:35", "2027-01-02 18:00"), deadlines(state))
        val journal = board(state)
        assertEquals(2, journal.tasks.size)
        assertTrue(journal.tasks.all { it.group == JournalGroup.Overdue })
        assertEquals(setOf("逾期未交", "过期未交"), journal.tasks.map { it.status }.toSet())
    }
}
