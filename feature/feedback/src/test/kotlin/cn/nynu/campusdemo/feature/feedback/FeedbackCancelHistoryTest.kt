package cn.nynu.campusdemo.feature.feedback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-015：撤销收到肯定回执后按本次反馈 id 更新历史，失败/迟到查询不得让旧记录继续阻断。 */
class FeedbackCancelHistoryTest {
    private fun record(
        id: String,
        message: String = "示例反馈内容",
        status: String = "pending",
        images: Int = 2,
    ) = FeedbackRecord(id, "issue", message, "2026-12-25T17:45:00+08:00", status, images)

    @Test fun acceptedCancelUpdatesOnlyThatIdAndBlocksNoLongerWithFailedHistory() = runBlocking {
        var postCalls = 0
        val ids = mutableListOf<String?>()
        var submits = 0
        var historyReply: List<FeedbackRecord>? = null
        val flow = FeedbackFlow { id, category, _, _ ->
            postCalls++
            ids += id
            if (category != null) {
                submits++
                if (submits == 1) FeedbackReply.Rejected(FeedbackFailure.TIMEOUT) else FeedbackReply.Accepted
            } else FeedbackReply.Accepted
        }
        val pendingImages = listOf("data:image/jpeg;base64,AAAA")
        flow.submit("issue", "示例反馈内容", pendingImages)
        assertFalse(flow.state.value.sent)
        // 相同草稿（同文案同图片）重试复用请求键。
        flow.submit("issue", "示例反馈内容", pendingImages)
        assertTrue(flow.state.value.sent)
        assertEquals("same draft retry reuses request key", ids[0], ids[1])
        val cancelledId = ids[1]!!

        // 提交成功但历史拉取为空/畸形/超时：旧记录仍在，重复提交会被拦截。
        val store = FeedbackHistoryStore(this) { historyReply }
        historyReply = listOf(
            record(cancelledId, "示例反馈内容", "pending", 2),
            record("other-id", "示例反馈内容", "pending", 1),
        )
        store.refresh()
        while (store.state.value.busy) yield()
        assertNotNull(findDuplicateFeedback(store.state.value.records, "示例反馈内容"))

        // 撤销成功：仅按本次 id 更新，并清空不再展示的正文/图片摘要。
        val before = flow.state.value.cancelledId
        flow.cancel()
        val confirmedId = feedbackCancelConfirmedId(before, flow.state.value)
        assertEquals(cancelledId, confirmedId)
        assertFalse("cancel accepted clears sent", flow.state.value.sent)
        store.applyCancelled(confirmedId!!)

        val immediate = store.state.value.records
        val updated = immediate.first { it.id == cancelledId }
        assertEquals("cancelled", updated.status)
        assertEquals("", updated.message)
        assertEquals(0, updated.images)
        assertEquals("other-id unchanged", "pending", immediate.first { it.id == "other-id" }.status)
        assertEquals("other-id message unchanged", "示例反馈内容", immediate.first { it.id == "other-id" }.message)
        assertNotNull("same-text other id must still block", findDuplicateFeedback(immediate, "示例反馈内容"))

        // 历史超时（null）与畸形（null）：本地已撤销更新必须保留，旧正文不再显示。
        for (attempt in 1..2) {
            historyReply = null
            store.refresh()
            while (store.state.value.busy) yield()
            assertEquals(immediate, store.state.value.records)
            assertEquals("cancelled", store.state.value.records.first { it.id == cancelledId }.status)
            assertNotNull("other valid id still blocks after failed history", findDuplicateFeedback(store.state.value.records, "示例反馈内容"))
        }

        // 后续成功刷新即使服务端仍返回旧的 pending 正文，本会话已确认撤销的 id 不会复活。
        historyReply = listOf(record(cancelledId, "示例反馈内容", "pending", 2))
        store.refresh()
        while (store.state.value.busy) yield()
        val afterSuccess = store.state.value.records.single()
        assertEquals("cancelled", afterSuccess.status)
        assertEquals("", afterSuccess.message)
        assertEquals(0, afterSuccess.images)
        assertNull("only cancelled record left: no duplicate block", findDuplicateFeedback(store.state.value.records, "示例反馈内容"))
        // 没有自动重发反馈/撤销：提交超时 1 + 重试 1 + 撤销 1。
        assertEquals(3, postCalls)
        assertEquals(cancelledId, ids.last())
    }

    @Test fun rejectedOrUnknownCancelNeverMarksHistoryCancelled() = runBlocking {
        val failures = listOf(
            FeedbackReply.Rejected(FeedbackFailure.SERVER),
            FeedbackReply.Rejected(FeedbackFailure.TIMEOUT),
            FeedbackReply.Rejected(FeedbackFailure.NETWORK),
            FeedbackReply.Rejected(FeedbackFailure.INVALID_RESPONSE),
            FeedbackReply.Rejected(FeedbackFailure.NOT_ACCEPTED),
            FeedbackReply.Rejected(FeedbackFailure.RATE_LIMITED),
        )
        for (failure in failures) {
            var cancelled = false
            val flow = FeedbackFlow { _, category, _, _ ->
                if (category == null) { cancelled = true; failure } else FeedbackReply.Accepted
            }
            flow.submit("issue", "示例反馈内容")
            assertTrue(flow.state.value.sent)
            val before = flow.state.value.cancelledId
            flow.cancel()
            assertTrue("[$failure] cancel attempted", cancelled)
            assertNull("[$failure] no confirmed cancel id", feedbackCancelConfirmedId(before, flow.state.value))
            assertTrue("[$failure] sent remains so retry is possible", flow.state.value.sent)
            assertFalse(flow.state.value.busy)

            val history = FeedbackHistoryStore(this) { listOf(record("same-id")) }
            history.refresh()
            while (history.state.value.busy) yield()
            assertNotNull("[$failure] record stays blocking", findDuplicateFeedback(history.state.value.records, "示例反馈内容"))
            assertEquals("pending", history.state.value.records.single().status)
            assertEquals("示例反馈内容", history.state.value.records.single().message)
        }
    }

    @Test fun staleInFlightHistoryResponseCannotResurrectCancelledRecord() = runBlocking {
        val first = CompletableDeferred<List<FeedbackRecord>?>()
        val second = CompletableDeferred<List<FeedbackRecord>?>()
        var calls = 0
        val store = FeedbackHistoryStore(this) {
            calls++
            if (calls == 1) first.await() else second.await()
        }
        store.refresh()
        // 旧查询已发出并悬在网络上。
        while (calls < 1) yield()

        var submittedId = ""
        val flow = FeedbackFlow { id, _, _, _ -> submittedId = id; FeedbackReply.Accepted }
        flow.submit("issue", "示例反馈内容")
        flow.cancel()
        val confirmedId = feedbackCancelConfirmedId("", flow.state.value)
        assertEquals(submittedId, confirmedId)
        assertEquals(flow.state.value.cancelledId, confirmedId)
        val pendingRecord = record(submittedId, "示例反馈内容", "pending", 3)
        store.applyCancelled(confirmedId!!)
        // 撤销确认后立即触发刷新：旧请求仍在途，新查询排队。
        store.refresh()
        assertEquals(1, calls)

        // 旧响应迟到：必须失效，不能把 pending 正文写回。
        first.complete(listOf(pendingRecord))
        while (calls < 2) yield()
        assertTrue(store.state.value.busy)
        assertTrue("stale response ignored", store.state.value.records.isEmpty())

        // 新查询即使取到服务端短暂滞留的 pending 旧正文，也按本会话确认撤销结果展示。
        second.complete(listOf(pendingRecord))
        while (store.state.value.busy) yield()
        val final = store.state.value.records.single()
        assertEquals("cancelled", final.status)
        assertEquals("", final.message)
        assertEquals(0, final.images)
        assertNull(findDuplicateFeedback(store.state.value.records, "示例反馈内容"))
        assertEquals(2, calls)
    }

    @Test fun duplicateCancelDoesNotReapplyStaleIdToUnrelatedRecord() = runBlocking {
        val flow = FeedbackFlow { _, category, _, _ -> FeedbackReply.Accepted }
        flow.submit("issue", "示例反馈内容")
        flow.cancel()
        val firstId = flow.state.value.cancelledId
        assertTrue(firstId.isNotEmpty())
        // 重复调用 cancel（sent 已为 false）不会产生新的确认事件。
        flow.cancel()
        assertNull(feedbackCancelConfirmedId(firstId, flow.state.value))
        assertEquals(firstId, flow.state.value.cancelledId)
    }
}
