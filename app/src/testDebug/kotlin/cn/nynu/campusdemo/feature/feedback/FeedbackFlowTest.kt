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
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http

class FeedbackFlowTest {
    private val image = "data:image/jpeg;base64,AAAA"

    @Test
    fun submitsAndWithdrawsOnlyAtTheConfiguredHttpsOrigin() {
        val host = "https://service.example"
        assertEquals("$host/nynu/v1/suggestions", feedbackEndpoint("$host/nynu/", false))
        assertEquals("$host/v1/suggestions/cancel", feedbackEndpoint(host, true))
        for (invalid in listOf("", "http://service.example", "https://user@service.example",
            "$host/?query", "$host/#fragment", "$host/../other", "$host//other")) {
            assertNull(feedbackEndpoint(invalid, false))
        }
    }

    @Test
    fun clientHeadersCarryRuntimeIdentityAndNeverLeakCredentials() {
        val release = ClientHeaders.headers("cn.nynu.campus", 4, mapOf("Content-Type" to "application/json"))
        assertEquals("cn.nynu.campus", release["X-NYNU-Package"])
        assertEquals("4", release["X-NYNU-Version"])
        assertEquals("release", release["X-NYNU-Channel"])
        assertEquals("application/json", release["Content-Type"])
        assertEquals("dev", ClientHeaders.headers("cn.nynu.campus.dev", 4)["X-NYNU-Channel"])
        assertEquals("auditproof", ClientHeaders.headers("cn.nynu.campus.dev.auditproof", 4)["X-NYNU-Channel"])
        assertEquals("mimicandidate", ClientHeaders.headers("cn.nynu.campus.mimicandidate", 4)["X-NYNU-Channel"])
        assertEquals("nativepreview", ClientHeaders.headers("cn.nynu.campus.nativepreview", 4)["X-NYNU-Channel"])
        // Caller-supplied identity keys cannot spoof another package/channel/version.
        val spoof = ClientHeaders.headers("cn.nynu.campus.dev", 4, mapOf(
            "X-NYNU-Package" to "cn.nynu.campus", "X-NYNU-Version" to "99", "X-NYNU-Channel" to "release"))
        assertEquals("cn.nynu.campus.dev", spoof["X-NYNU-Package"])
        assertEquals("4", spoof["X-NYNU-Version"])
        assertEquals("dev", spoof["X-NYNU-Channel"])
        val keys = release.keys.map { it.lowercase() }
        assertFalse("cookie" in keys)
        assertFalse("authorization" in keys)
        assertFalse(release.keys.any { it.contains("student", true) || it.contains("owner", true) })
    }

    @Test
    fun clientHeadersFilterMixedCaseAndEmptyIdentityExtrasAfterInjection() {
        val headers = ClientHeaders.headers("cn.nynu.campus.dev", 4, mapOf(
            "x-nynu-package" to "cn.nynu.campus",
            "X-NyNu-VeRsIoN" to "99",
            "X-NYNU-CHANNEL" to "",
            "content-type" to "application/json",
            "X-Empty" to "",
            "X-Optional" to null,
            "X-Trace" to "kept-value",
        ))
        val identityKeys = headers.keys.filter {
            it.lowercase() in setOf("x-nynu-package", "x-nynu-version", "x-nynu-channel")
        }.sorted()
        assertEquals(listOf("X-NYNU-Channel", "X-NYNU-Package", "X-NYNU-Version"), identityKeys)
        assertEquals("cn.nynu.campus.dev", headers["X-NYNU-Package"])
        assertEquals("4", headers["X-NYNU-Version"])
        assertEquals("dev", headers["X-NYNU-Channel"])
        // Non-identity extras are preserved verbatim, including empty string and null values.
        assertEquals("application/json", headers["content-type"])
        assertTrue(headers.containsKey("X-Empty"))
        assertEquals("", headers["X-Empty"])
        assertTrue(headers.containsKey("X-Optional"))
        assertNull(headers["X-Optional"])
        assertEquals("kept-value", headers["X-Trace"])
        assertEquals(7, headers.size)
    }

    @Test
    fun feedbackEndpointStaysOnConfiguredHttpsOriginAndHttpNeverFollowsRedirects() {
        val host = "https://service.example"
        val headers = ClientHeaders.headers("cn.nynu.campus.dev", 4, mapOf(
            "Content-Type" to "application/json", "x-nynu-package" to "evil.example", "X-Trace" to "kept",
        ))
        val requestUrl = feedbackEndpoint("$host/nynu/", false)!!
        assertTrue(requestUrl.startsWith("$host/nynu/v1/suggestions"))
        assertEquals("$host/nynu/v1/suggestions/cancel", feedbackEndpoint("$host/nynu", true))
        for (invalid in listOf(
            "http://service.example/nynu", "https://service.example/nynu/extra",
            "https://service.example/ny nu", "https://service.example\\@evil.example/nynu",
            "https://service.example/%2e%2e/other", "ftp://service.example/nynu",
        )) {
            assertNull(invalid, feedbackEndpoint(invalid, false))
            assertNull(invalid, feedbackEndpoint(invalid, true))
        }
        // Http.configure disables automatic redirect following, so X-NYNU-* headers are only
        // ever sent to the configured service URL and never forwarded to a redirect target.
        val connection = Http.openPlain("POST", requestUrl, 1000, 1000, headers)
        try {
            assertFalse(connection.instanceFollowRedirects)
            assertEquals("cn.nynu.campus.dev", connection.getRequestProperty("X-NYNU-Package"))
            assertEquals("4", connection.getRequestProperty("X-NYNU-Version"))
            assertEquals("dev", connection.getRequestProperty("X-NYNU-Channel"))
            assertEquals("kept", connection.getRequestProperty("X-Trace"))
        } finally {
            connection.disconnect()
        }
        // Redirects/error responses are classified as failures, never treated as accepted.
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.SERVER), classifyFeedbackResponse(302, "{}"))
        assertEquals(FeedbackReply.Rejected(FeedbackFailure.SERVER), classifyFeedbackResponse(307, """{"accepted":true}"""))
    }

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

    @Test
    fun privacyHintExplainsAttachedDiagnosticsAndInstallScope() {
        assertTrue(FEEDBACK_PRIVACY_HINT.contains("手机型号"))
        assertTrue(FEEDBACK_PRIVACY_HINT.contains("应用版本"))
        assertTrue(FEEDBACK_PRIVACY_HINT.contains("系统版本"))
        assertTrue(FEEDBACK_PRIVACY_HINT.contains("匿名标识"))
        assertTrue(FEEDBACK_PRIVACY_HINT.contains("与校园账号无关"))
    }

    @Test
    fun previewSampleSizeDownscalesLargePhotosForThumbnails() {
        assertEquals(8, feedbackPreviewSampleSize(1280, 1280, 192))
        assertEquals(8, feedbackPreviewSampleSize(1280, 720, 192))
        assertEquals(4, feedbackPreviewSampleSize(700, 700, 192))
        assertEquals(1, feedbackPreviewSampleSize(192, 192, 192))
        assertEquals(1, feedbackPreviewSampleSize(128, 128, 192))
        assertEquals(1, feedbackPreviewSampleSize(0, 1280, 192))
        assertEquals(1, feedbackPreviewSampleSize(1280, 0, 192))
    }

    @Test
    fun clientMetadataIsReadableBoundedAndSanitized() {
        assertEquals("HUAWEI CLS-AL30", feedbackClientModel(" HUAWEI ", " CLS-AL30 "))
        assertEquals("HUAWEI P30", feedbackClientModel("HUAWEI", "HUAWEI P30"))
        assertEquals("CLS-AL30", feedbackClientModel("", "CLS-AL30"))
        assertEquals("0.2.5 (9)", feedbackClientVersion("0.2.5", 9))
        assertEquals("9", feedbackClientVersion(null, 9))
        assertEquals("Android 12 (API 31)", feedbackOsVersion("12", 31))
        assertEquals("Android (API 31)", feedbackOsVersion(" ", 31))
        assertEquals("a b c d", feedbackClientText(" a\u0000b\n\tc  d ", 64))
        assertTrue(feedbackClientModel("m".repeat(200), "x").length == FEEDBACK_CLIENT_MODEL_MAX)
        assertTrue(feedbackClientVersion("v".repeat(200), 9).length == FEEDBACK_CLIENT_VERSION_MAX)
        assertTrue(feedbackOsVersion("9".repeat(200), 31).length == FEEDBACK_OS_VERSION_MAX)
    }
}
