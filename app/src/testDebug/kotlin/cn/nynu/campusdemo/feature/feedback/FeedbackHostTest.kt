package cn.nynu.campusdemo.feature.feedback

import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 宿主侧反馈接线回归：服务地址校验、客户端元数据、隐私提示、预览采样与历史端点。 */
class FeedbackHostTest {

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

    @Test
    fun mineEndpointStaysOnConfiguredOrigin() {
        assertEquals("https://service.example/nynu/v1/suggestions/mine", feedbackMineEndpoint("https://service.example/nynu/"))
        assertNull(feedbackMineEndpoint("http://service.example"))
        assertNull(feedbackMineEndpoint(""))
    }
}
