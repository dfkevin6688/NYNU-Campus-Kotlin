package cn.nynu.campusdemo

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.core.network.RequestFailureKind
import cn.nynu.campusdemo.core.network.RequestFailures

class RequestFailureTest {
    @Test fun exceptionKindsAreMappedWithoutLeakingRawMessages() {
        assertEquals(RequestFailureKind.TIMEOUT, RequestFailures.classify(SocketTimeoutException("secret-host")))
        assertEquals(RequestFailureKind.DNS, RequestFailures.classify(UnknownHostException("internal.example")))
        assertEquals(RequestFailureKind.OFFLINE, RequestFailures.classify(ConnectException("refused 10.0.0.1")))
        assertEquals(RequestFailureKind.INVALID_RESPONSE, RequestFailures.classify(JSONException("bad token abc")))
        assertEquals(RequestFailureKind.UNAVAILABLE, RequestFailures.classify(SSLHandshakeException("cert details")))
        assertEquals(RequestFailureKind.TIMEOUT, RequestFailures.classify(InterruptedIOException("socket")))
        assertEquals(RequestFailureKind.OFFLINE, RequestFailures.classify(IOException("host detail")))
        assertEquals(RequestFailureKind.CANCELLED, RequestFailures.classify(CancellationException("user left")))
    }

    @Test fun userFacingMessagesNeverEchoExceptionDetails() {
        val errors = listOf(
            SocketTimeoutException("10.1.2.3:443 timeout"), UnknownHostException("private.domain"),
            ConnectException("10.1.2.3 refused"), JSONException("unexpected token"),
            SSLHandshakeException("CN=internal"), IllegalStateException("stack detail"),
        )
        for (error in errors) {
            val message = RequestFailures.message(error)
            assertTrue(message.isNotBlank())
            assertTrue("raw detail leaked: $message", "10.1" !in message && "private" !in message &&
                "unexpected token" !in message && "CN=" !in message && "stack detail" !in message &&
                "Exception" !in message)
        }
    }

    @Test fun httpStatusMappingDistinguishesAuthRateLimitAndServer() {
        assertEquals(RequestFailureKind.AUTH_EXPIRED, RequestFailures.classifyStatus(401))
        assertEquals(RequestFailureKind.AUTH_EXPIRED, RequestFailures.classifyStatus(403))
        assertEquals(RequestFailureKind.EMPTY_RESPONSE, RequestFailures.classifyStatus(404))
        assertEquals(RequestFailureKind.TIMEOUT, RequestFailures.classifyStatus(408))
        assertEquals(RequestFailureKind.RATE_LIMITED, RequestFailures.classifyStatus(429))
        assertEquals(RequestFailureKind.SERVER_ERROR, RequestFailures.classifyStatus(500))
        assertEquals(RequestFailureKind.SERVER_ERROR, RequestFailures.classifyStatus(503))
        assertEquals(RequestFailureKind.UNAVAILABLE, RequestFailures.classifyStatus(400))
        assertEquals(RequestFailureKind.TIMEOUT,
            RequestFailures.classify(Http.HttpStatusException(408)))
        assertEquals(RequestFailureKind.AUTH_EXPIRED,
            RequestFailures.classify(Http.HttpStatusException(401)))
    }

    @Test fun htmlLoginPageAndEmptyBodyAreDistinguished() {
        assertEquals(RequestFailureKind.HTML_LOGIN,
            RequestFailures.classifyUnexpectedBody("text/html; charset=utf-8", "<html>login</html>"))
        assertEquals(RequestFailureKind.HTML_LOGIN,
            RequestFailures.classifyUnexpectedBody("application/json", "\n  <!DOCTYPE html><html>"))
        assertEquals(RequestFailureKind.EMPTY_RESPONSE,
            RequestFailures.classifyUnexpectedBody("application/json", "   "))
        assertEquals(null, RequestFailures.classifyUnexpectedBody("application/json", """{"ok":true}"""))
    }

    @Test fun onlyTransientFailuresAreRetryable() {
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.TIMEOUT))
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.OFFLINE))
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.DNS))
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.RATE_LIMITED))
        assertTrue(RequestFailures.isRetryable(RequestFailureKind.SERVER_ERROR))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.AUTH_EXPIRED))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.HTML_LOGIN))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.INVALID_RESPONSE))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.CANCELLED))
        assertFalse(RequestFailures.isRetryable(RequestFailureKind.EMPTY_RESPONSE))
    }

    @Test fun distinctKindsKeepDistinctUserMessages() {
        val kinds = listOf(
            RequestFailureKind.OFFLINE, RequestFailureKind.TIMEOUT, RequestFailureKind.DNS,
            RequestFailureKind.AUTH_EXPIRED, RequestFailureKind.HTML_LOGIN,
            RequestFailureKind.RATE_LIMITED, RequestFailureKind.EMPTY_RESPONSE,
            RequestFailureKind.INVALID_RESPONSE, RequestFailureKind.SERVER_ERROR,
        )
        val messages = kinds.map { RequestFailures.message(it) }
        assertTrue(messages.all { it.isNotBlank() })
        assertEquals("login and html page should not be treated as plain server failure",
            RequestFailures.message(RequestFailureKind.AUTH_EXPIRED),
            RequestFailures.message(RequestFailureKind.HTML_LOGIN))
        assertEquals("暂无数据", RequestFailures.message(RequestFailureKind.EMPTY_RESPONSE))
    }
}
