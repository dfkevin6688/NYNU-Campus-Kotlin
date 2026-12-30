package cn.nynu.campusdemo.feature.feedback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FeedbackFlowTest {
    private val image = "data:image/jpeg;base64,AAAA"

    @Test
    fun responseClassificationRequires2xxAndExplicitAcceptedTrue() {
        assertEquals(FeedbackReply.Accepted, classifyFeedbackResponse(202, """{"accepted":true}"""))
        assertEquals(FeedbackReply.Accepted, classifyFeedbackResponse(200, """{"accepted":true}"""))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.NOT_ACCEPTED),
            classifyFeedbackResponse(202, """{"accepted":false}"""))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.NOT_ACCEPTED),
            classifyFeedbackResponse(202, """{"ok":true}"""))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.NOT_ACCEPTED),
            classifyFeedbackResponse(202, """{"accepted":"true"}"""))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.INVALID_RESPONSE),
            classifyFeedbackResponse(202, "<html>login</html>"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.INVALID_RESPONSE),
            classifyFeedbackResponse(202, ""))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.INVALID_RESPONSE),
            classifyFeedbackResponse(204, null))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.BAD_REQUEST), classifyFeedbackResponse(400, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.TOO_LARGE), classifyFeedbackResponse(413, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.UPGRADE_REQUIRED), classifyFeedbackResponse(426, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.RATE_LIMITED), classifyFeedbackResponse(429, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.SERVER), classifyFeedbackResponse(500, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.SERVER), classifyFeedbackResponse(503, "{}"))
        assertEquals(FeedbackReply.Accepted, classifyFeedbackResponse(202, "{\"accepted\":true,\"extra\":1}"))
    }

    @Test
    fun failureMessagesAreDistinctAndNeverContainRawExceptionText() {
        val messages = FeedbackFailure.values().map { feedbackFailureMessage(it) }
        assertEquals(messages.size, messages.toSet().size)
        assertTrue(feedbackFailureMessage(FeedbackFailure.UPGRADE_REQUIRED).contains("版本"))
        assertTrue(feedbackFailureMessage(FeedbackFailure.RATE_LIMITED).contains("频繁"))
        assertTrue(feedbackFailureMessage(FeedbackFailure.TOO_LARGE).contains("过大"))
        assertTrue(feedbackFailureMessage(FeedbackFailure.TIMEOUT).contains("超时"))
        assertTrue(feedbackFailureMessage(FeedbackFailure.UNCONFIGURED).contains("未配置"))
        assertTrue(feedbackCancelFailureMessage(FeedbackFailure.UPGRADE_REQUIRED).contains("版本"))
        assertTrue(feedbackCancelFailureMessage(FeedbackFailure.TIMEOUT).contains("超时"))
        assertTrue(feedbackCancelFailureMessage(FeedbackFailure.SERVER).contains("未能撤销"))
    }

    @Test
    fun invalidCategoryDoesNotPost() = runBlocking {
        var called = false
        val flow = FeedbackFlow { _, _, _, _ ->
            called = true
            FeedbackReply.Accepted
        }

        flow.submit("other", "hello")

        assertFalse(called)
        assertFalse(flow.state.value.sent)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun blankAndTooLongTextDoNotPost() = runBlocking {
        var calls = 0
        val flow = FeedbackFlow { _, _, _, _ ->
            calls++
            FeedbackReply.Accepted
        }

        flow.submit("feature", "   ")
        flow.submit("feature", "a".repeat(501))

        assertEquals(0, calls)
        assertFalse(flow.state.value.sent)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun textOf500CharsIsValid() = runBlocking {
        var sentMessage: String? = null
        val flow = FeedbackFlow { _, _, message, _ ->
            sentMessage = message
            FeedbackReply.Accepted
        }

        flow.submit("feature", "a".repeat(500))

        assertEquals(500, sentMessage?.length)
        assertTrue(flow.state.value.sent)
        assertFalse(flow.state.value.busy)
    }

    @Test
    fun singleAndMultipleImagesReachThePostExactlyAsChosen() = runBlocking {
        val seen = mutableListOf<List<String>?>()
        val flow = FeedbackFlow { _, _, _, images ->
            seen.add(images)
            FeedbackReply.Accepted
        }

        flow.submit("feature", "one", listOf(image))
        assertEquals(listOf(image), seen.single())

        val five = List(5) { "data:image/jpeg;base64,AA$it" }
        val flowMany = FeedbackFlow { _, _, _, images ->
            seen.add(images)
            FeedbackReply.Accepted
        }
        flowMany.submit("issue", "many", five)
        assertEquals(five, seen.last())
    }

    @Test
    fun overLimitImagesAndInvalidImageDoNotPost() = runBlocking {
        var calls = 0
        val flow = FeedbackFlow { _, _, _, _ ->
            calls++
            FeedbackReply.Accepted
        }

        flow.submit("feature", "six", List(6) { "data:image/jpeg;base64,AA$it" })
        flow.submit("feature", "bad-prefix", listOf("data:image/png;base64,AAAA"))
        flow.submit("feature", "too-big", listOf("data:image/jpeg;base64," + "a".repeat(700_000)))

        assertEquals(0, calls)
        assertFalse(flow.state.value.sent)
    }

    @Test
    fun submitTrimsTextAndSendsValidContentOnce() = runBlocking {
        var calls = 0
        var capturedCategory: String? = null
        var capturedMessage: String? = null
        val flow = FeedbackFlow { _, category, message, _ ->
            calls++
            capturedCategory = category
            capturedMessage = message
            FeedbackReply.Accepted
        }

        flow.submit("feature", "  hello  ")

        assertEquals(1, calls)
        assertEquals("feature", capturedCategory)
        assertEquals("hello", capturedMessage)
        assertTrue(flow.state.value.sent)
        assertFalse(flow.state.value.busy)

        flow.submit("feature", "hello")

        assertEquals(1, calls)
        assertTrue(flow.state.value.sent)
    }

    @Test
    fun retrySameContentUsesOriginalIdAndChangedContentUsesNewId() = runBlocking {
        val calls = mutableListOf<Triple<String, String?, String?>>()
        var attempt = 0
        val flow = FeedbackFlow { id, category, message, _ ->
            calls.add(Triple(id, category, message))
            attempt++
            when (attempt) {
                1 -> FeedbackReply.Rejected(FeedbackFailure.SERVER)
                2 -> FeedbackReply.Rejected(FeedbackFailure.TIMEOUT)
                3 -> FeedbackReply.Accepted
                else -> FeedbackReply.Rejected(FeedbackFailure.NETWORK)
            }
        }

        flow.submit("feature", "hello")
        assertFalse(flow.state.value.sent)
        assertEquals(feedbackFailureMessage(FeedbackFailure.SERVER), flow.state.value.message)

        flow.submit("feature", "hello")
        assertFalse(flow.state.value.sent)
        assertEquals(feedbackFailureMessage(FeedbackFailure.TIMEOUT), flow.state.value.message)
        assertEquals(calls[0].first, calls[1].first)
        assertEquals("feature", calls[0].second)
        assertEquals("hello", calls[0].third)
        assertEquals("feature", calls[1].second)
        assertEquals("hello", calls[1].third)

        flow.submit("issue", "world")
        assertTrue(flow.state.value.sent)
        assertTrue(calls[1].first != calls[2].first)
        assertEquals("issue", calls[2].second)
        assertEquals("world", calls[2].third)
    }

    @Test
    fun firstAndSecondAttemptsRejectedKeepDraftAndThirdSucceedsWithSameId() = runBlocking {
        val ids = mutableListOf<String>()
        var attempt = 0
        val flow = FeedbackFlow { id, _, _, _ ->
            ids.add(id)
            attempt++
            if (attempt <= 2) FeedbackReply.Rejected(FeedbackFailure.RATE_LIMITED)
            else FeedbackReply.Accepted
        }

        flow.submit("issue", "draft")
        assertEquals(feedbackFailureMessage(FeedbackFailure.RATE_LIMITED), flow.state.value.message)
        flow.submit("issue", "draft")
        assertEquals(feedbackFailureMessage(FeedbackFailure.RATE_LIMITED), flow.state.value.message)
        flow.submit("issue", "draft")
        assertTrue(flow.state.value.sent)
        assertEquals("反馈已发送。", flow.state.value.message)
        assertEquals(3, ids.size)
        assertEquals(1, ids.toSet().size)
    }

    @Test
    fun ioExceptionKeepsRetryableAndUsesSameId() = runBlocking {
        val ids = mutableListOf<String>()
        var attempt = 0
        val flow = FeedbackFlow { id, _, _, _ ->
            ids.add(id)
            attempt++
            if (attempt == 1) {
                throw IOException("failed")
            }
            FeedbackReply.Accepted
        }

        flow.submit("feature", "hello")
        assertFalse(flow.state.value.sent)
        assertFalse(flow.state.value.busy)
        assertEquals(feedbackFailureMessage(FeedbackFailure.NETWORK), flow.state.value.message)

        flow.submit("feature", "hello")
        assertTrue(flow.state.value.sent)
        assertEquals(2, ids.size)
        assertEquals(ids[0], ids[1])
    }

    @Test
    fun cancelAfterSuccessSendsOnlyIdAndFailureKeepsSentForRetry() = runBlocking {
        var submitId: String? = null
        var cancelCalls = 0
        val flow = FeedbackFlow { id, category, message, _ ->
            if (category != null || message != null) {
                submitId = id
                FeedbackReply.Accepted
            } else {
                cancelCalls++
                assertEquals(submitId, id)
                assertNull(category)
                assertNull(message)
                if (cancelCalls > 1) FeedbackReply.Accepted
                else FeedbackReply.Rejected(FeedbackFailure.UPGRADE_REQUIRED)
            }
        }

        flow.submit("feature", "hello")
        assertTrue(flow.state.value.sent)

        flow.cancel()
        assertTrue(flow.state.value.sent)
        assertEquals(feedbackCancelFailureMessage(FeedbackFailure.UPGRADE_REQUIRED), flow.state.value.message)
        assertEquals(1, cancelCalls)

        flow.cancel()
        assertFalse(flow.state.value.sent)
        assertEquals("本次反馈已撤销。", flow.state.value.message)
        assertEquals(2, cancelCalls)
    }

    @Test
    fun unconfiguredReplyKeepsDraftAndReportsServiceMissing() = runBlocking {
        val flow = FeedbackFlow { _, _, _, _ -> FeedbackReply.Rejected(FeedbackFailure.UNCONFIGURED) }
        flow.submit("feature", "hello")
        assertFalse(flow.state.value.sent)
        assertEquals(feedbackFailureMessage(FeedbackFailure.UNCONFIGURED), flow.state.value.message)
        assertNotEquals("", flow.state.value.message)
    }

    @Test(timeout = 5000)
    fun concurrentSubmitOnlyRunsOnePost() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<FeedbackReply>()
        val secondStarted = CompletableDeferred<Unit>()
        var submitCalls = 0
        var secondPostCalled = false

        val flow = FeedbackFlow { _, category, _, _ ->
            if (category != null) {
                submitCalls++
                if (submitCalls == 1) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                } else {
                    secondPostCalled = true
                }
            }
            FeedbackReply.Accepted
        }

        val first = launch {
            flow.submit("feature", "hello")
        }

        firstStarted.await()
        assertTrue(flow.state.value.busy)

        val second = launch {
            secondStarted.complete(Unit)
            flow.submit("feature", "hello")
        }

        secondStarted.await()
        releaseFirst.complete(FeedbackReply.Accepted)
        first.join()
        second.join()

        assertFalse(secondPostCalled)
        assertEquals(1, submitCalls)
        assertTrue(flow.state.value.sent)
        assertFalse(flow.state.value.busy)
    }
}
