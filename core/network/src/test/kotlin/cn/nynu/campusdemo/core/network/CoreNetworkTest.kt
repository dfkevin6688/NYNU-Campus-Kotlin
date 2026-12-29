package cn.nynu.campusdemo.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class CoreNetworkTest {
    @Test fun statusClassificationSeparatesAuthTimeoutRateLimitAndServer() {
        assertEquals(RequestFailureKind.AUTH_EXPIRED, RequestFailures.classifyStatus(401))
        assertEquals(RequestFailureKind.AUTH_EXPIRED, RequestFailures.classifyStatus(403))
        assertEquals(RequestFailureKind.TIMEOUT, RequestFailures.classifyStatus(408))
        assertEquals(RequestFailureKind.RATE_LIMITED, RequestFailures.classifyStatus(429))
        assertEquals(RequestFailureKind.SERVER_ERROR, RequestFailures.classifyStatus(503))
        assertEquals(RequestFailureKind.EMPTY_RESPONSE, RequestFailures.classifyStatus(404))
        assertTrue(RequestFailures.classify(Http.HttpStatusException(503)) == RequestFailureKind.SERVER_ERROR)
    }

    @Test fun throwableClassificationKeepsCancellationAndTimeoutSeparate() {
        assertEquals(RequestFailureKind.CANCELLED, RequestFailures.classify(kotlinx.coroutines.CancellationException("stop")))
        assertEquals(RequestFailureKind.TIMEOUT, RequestFailures.classify(SocketTimeoutException("t")))
        assertEquals(RequestFailureKind.OFFLINE, RequestFailures.classify(IOException("io")))
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.TIMEOUT))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.AUTH_EXPIRED))
    }

    @Test fun loginHtmlAndEmptyBodyAreNotMistakenForEmptyData() {
        assertEquals(RequestFailureKind.HTML_LOGIN, RequestFailures.classifyUnexpectedBody("text/html; charset=utf-8", "<html>"))
        assertEquals(RequestFailureKind.EMPTY_RESPONSE, RequestFailures.classifyUnexpectedBody("application/json", "  "))
        assertEquals(null, RequestFailures.classifyUnexpectedBody("application/json", "{\"items\":[]}"))
    }

    @Test fun retryOnlyAllowsGetOrAllowlistedHttpsReadOnlyPost() {
        assertTrue(Http.retryablePost("https://example.test/v1/cats/catalog"))
        assertTrue(Http.retryablePost("https://example.test/v1/cats/catalog?page=2"))
        assertFalse(Http.retryablePost("https://example.test/v1/cats/catalog/extra"))
        assertFalse(Http.retryablePost("https://example.test/v1/feedback?next=/v1/cats/catalog"))
        assertFalse(Http.retryablePost("http://example.test/v1/cats/catalog"))
        assertFalse(Http.retryablePost("https://user:pass@example.test/v1/cats/catalog"))
        assertFalse(Http.retryablePost(null))
    }

    @Test fun clientIdentityHeadersOverrideCallerValuesCaseInsensitively() {
        val headers = ClientHeaders.headers(
            packageName = "cn.nynu.campus.dev",
            versionCode = 11,
            extra = mapOf(
                "x-nynu-package" to "spoofed",
                "X-NYNU-Channel" to "spoofed",
                "Accept" to "application/json",
            ),
        )
        assertEquals("cn.nynu.campus.dev", headers["X-NYNU-Package"])
        assertEquals("11", headers["X-NYNU-Version"])
        assertEquals("dev", headers["X-NYNU-Channel"])
        assertEquals("application/json", headers["Accept"])
        assertEquals(4, headers.size)
    }
}
