package cn.nynu.campusdemo.feature.feedback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackHistoryTest {
    @Test
    fun mineEndpointStaysOnConfiguredOrigin() {
        assertEquals("https://service.example/nynu/v1/suggestions/mine", feedbackMineEndpoint("https://service.example/nynu/"))
        assertNull(feedbackMineEndpoint("http://service.example"))
        assertNull(feedbackMineEndpoint(""))
    }

    @Test
    fun parsesItemsAndMapsStatuses() {
        val body = """{"items":[
            {"id":"a","received":"2026-12-25T17:45:00+08:00","category":"issue","message":"少了一张图","status":"pending","images":3},
            {"id":"b","received":"2026-12-24T09:05:00+08:00","category":"feature","message":"","status":"cancelled","images":0},
            {"id":"c","received":"2026-12-23T10:00:00+08:00","category":"improvement","message":"旧反馈","status":"handled","images":1}
        ]}"""
        val list = parseFeedbackHistory(body)!!
        assertEquals(3, list.size)
        assertEquals(FeedbackRecord("a", "issue", "少了一张图", "2026-12-25T17:45:00+08:00", "pending", 3), list[0])
        assertEquals("cancelled", list[1].status)
        assertEquals("handled", list[2].status)
        assertNull(parseFeedbackHistory("not json"))
        assertNull(parseFeedbackHistory("{}"))
        assertNull(parseFeedbackHistory("""{"items":[{"id":"a","category":"unknown"}]}"""))
        assertNull(parseFeedbackHistory("""{"items":[{"id":"","category":"issue"}]}"""))
    }

    @Test
    fun labelsAndTimeAreReadable() {
        assertEquals("新增功能", feedbackCategoryLabel("feature"))
        assertEquals("问题反馈", feedbackCategoryLabel("issue"))
        assertEquals("待处理", feedbackStatusLabel("pending"))
        assertEquals("已处理", feedbackStatusLabel("handled"))
        assertEquals("已撤销", feedbackStatusLabel("cancelled"))
        assertEquals("2026-12-25 17:45", formatFeedbackTime("2026-12-25T17:45:00+08:00"))
        assertEquals("未知", formatFeedbackTime("未知"))
    }

    @Test
    fun refreshesCoalesceAndInvalidateStaleHistoryQuery() = runBlocking {
        val first = CompletableDeferred<List<FeedbackRecord>?>()
        val second = CompletableDeferred<List<FeedbackRecord>?>()
        val pending = listOf(FeedbackRecord("a", "issue", "待处理内容", "2026-12-25T17:45:00+08:00", "pending", 0))
        val cancelled = listOf(FeedbackRecord("a", "issue", "已撤销该反馈", "2026-12-25T17:45:00+08:00", "cancelled", 0))
        val queue = ArrayDeque(listOf(first, second))
        var calls = 0
        val store = FeedbackHistoryStore(this) {
            calls++
            queue.removeFirst().await()
        }

        store.refresh()
        assertTrue(store.state.value.busy)
        while (calls < 1) yield()
        // 旧查询仍在进行时提交/撤销成功再次刷新：旧结果必须失效，多次刷新只排一次新查询。
        store.refresh()
        store.refresh()
        assertEquals(1, calls)

        first.complete(pending)
        while (calls < 2) yield()
        assertTrue(store.state.value.busy)
        assertTrue(store.state.value.records.isEmpty())

        second.complete(cancelled)
        while (store.state.value.busy) yield()
        assertFalse(store.state.value.busy)
        assertEquals(cancelled, store.state.value.records)
        assertEquals(2, calls)
    }

    @Test
    fun failedRefreshKeepsExistingRecordsAndReportsNoticeOnlyWhenEmpty() = runBlocking {
        val record = FeedbackRecord("a", "issue", "已有反馈", "2026-12-25T17:45:00+08:00", "pending", 0)
        var reply: List<FeedbackRecord>? = listOf(record)
        val store = FeedbackHistoryStore(this) { reply }

        store.refresh()
        while (store.state.value.busy) yield()
        assertEquals(listOf(record), store.state.value.records)

        reply = null
        store.refresh()
        while (store.state.value.busy) yield()
        assertEquals(listOf(record), store.state.value.records)
        assertEquals("", store.state.value.notice)

        val empty = FeedbackHistoryStore(this) { null }
        empty.refresh()
        while (empty.state.value.busy) yield()
        assertTrue(empty.state.value.notice.isNotEmpty())
        assertFalse(empty.state.value.busy)
    }

    @Test
    fun duplicateMatchesNormalizedStandingSubmissionsOnly() {
        val items = listOf(
            FeedbackRecord("a", "issue", "首页  偶尔\n空白", "2026-12-25T17:45:00+08:00", "pending", 0),
            FeedbackRecord("b", "feature", "夜间模式", "2026-12-24T09:00:00+08:00", "cancelled", 0),
        )
        assertEquals("a", findDuplicateFeedback(items, " 首页 偶尔 空白 ")?.id)
        assertNull(findDuplicateFeedback(items, "夜间模式"))
        assertNull(findDuplicateFeedback(items, "别的"))
        assertNull(findDuplicateFeedback(items, "   "))
        assertNull(findDuplicateFeedback(emptyList(), "首页偶尔空白"))
    }
}
