package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.core.network.Http

class HttpTest {
    private val read = "https://mock.invalid/find/homePage/getGroupCode"
    private val write = "https://mock.invalid/submit"

    /** No sockets, Android cookies, or actual service responses. */
    private class Stub(
        val status: Int = 200, val bytes: ByteArray = "成功".toByteArray(),
        val failure: IOException? = null
    ) : HttpURLConnection(URL("https://mock.invalid/")) {
        var closed = 0
        var readClosed = false
        var writeClosed = false
        val sent = object : ByteArrayOutputStream() {
            override fun close() { writeClosed = true; super.close() }
        }
        val fixedSize get() = fixedContentLength
        override fun getResponseCode() = status
        override fun connect() { error("Unexpected network") }
        override fun usingProxy() = false
        override fun disconnect() { closed++ }
        override fun getOutputStream() = sent
        override fun getInputStream(): InputStream {
            check(status < 400)
            return object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (failure != null) throw failure
                    return super.read(b, off, len)
                }
                override fun close() { readClosed = true; super.close() }
            }
        }
        override fun getErrorStream(): InputStream? = if (bytes.isEmpty()) null else bytes.inputStream()
    }

    @Test fun plainAndExplicitHeadersNeverConsultSession() {
        val plain = Http.configure(Stub(), "GET", 17, 31, mapOf("Accept" to "text/plain", "Other" to null))
        assertFalse(plain.useCaches)
        assertFalse(plain.instanceFollowRedirects)
        assertEquals(17, plain.connectTimeout)
        assertEquals(31, plain.readTimeout)
        assertEquals("text/plain", plain.getRequestProperty("Accept"))
        assertNull(plain.getRequestProperty("Other"))
        assertNull(plain.getRequestProperty("Cookie"))
        val explicit = Http.configure(Stub(), "GET", 0, 0, mapOf("cookie" to "test-only")) { error("session read") }
        assertEquals("test-only", explicit.getRequestProperty("cookie"))
        val inherited = Http.configure(Stub(), "GET", 0, 0, null) { "test-only" }
        assertEquals("test-only", inherited.getRequestProperty("Cookie"))
    }

    @Test fun rejectedConfigurationDisconnects() {
        val stub = Stub()
        assertThrows(IllegalArgumentException::class.java) {
            Http.configure(stub, "GET", -1, 10, null)
        }
        assertEquals(1, stub.closed)
    }

    @Test fun onlyExactReadPathsCanReplay() {
        assertTrue(Http.retryablePost("$read?x=1"))
        for (path in listOf("/find/loanInfo/loanList", "/find/loanInfo/loanHistoryList",
            "/execCardMethod/8093480480929783/CUS_CARD_ZZFW", "/v1/update", "/v1/cats/catalog", "/v1/cats/updates"))
            assertTrue(path, Http.retryablePost("https://mock.invalid$path"))
        for (url in listOf(null, "", "bad url", "$write?next=$read", "$write#/v1/update", "$read/submit",
            read + "Extra", "https://mock.invalid/execCardMethod/unrelated", "https://mock.invalid/find/lendbook/reNew",
            "https://mock.invalid/%76%31/update", "https://user@mock.invalid/v1/update"))
            assertFalse(url, Http.retryablePost(url))
    }

    @Test fun getAndReadOnlyPostRetryOnceAfterTransientFailure() {
        for (json in listOf(null, """{"msg":"课程"}""")) {
            val first = Stub(failure = SocketTimeoutException())
            val second = Stub()
            val calls = mutableListOf<String>()
            assertEquals("成功", Http.request(read, json) {
                calls += it
                if (calls.size == 1) first else second
            })
            assertEquals(List(2) { if (json == null) "GET" else "POST" }, calls)
            for (stub in listOf(first, second)) {
                assertEquals(1, stub.closed)
                assertTrue(stub.readClosed)
                if (json == null) assertFalse(stub.doOutput) else {
                    assertTrue(stub.writeClosed)
                    assertEquals("application/json;charset=UTF-8", stub.getRequestProperty("Content-Type"))
                    assertEquals(json.toByteArray().size, stub.fixedSize)
                    assertArrayEquals(json.toByteArray(), stub.sent.toByteArray())
                }
            }
        }
    }

    @Test fun writesNeverReplayEvenIfResponseReadingFails() {
        for (url in listOf(write, "$write?next=$read", "$read/submit")) {
            val stub = Stub(failure = IOException("failed after write"))
            assertThrows(IOException::class.java) { Http.request(url, "{}") { stub } }
            assertEquals(1, stub.closed)
            assertEquals("{}", stub.sent.toString("UTF-8"))
        }
    }

    @Test fun getStopsAfterTwoConnectionFailuresAndCancellationStopsImmediately() {
        var attempts = 0
        assertThrows(IOException::class.java) {
            Http.request(read, null) { attempts++; throw IOException() }
        }
        assertEquals(2, attempts)
        val stub = Stub(failure = InterruptedIOException())
        assertThrows(InterruptedIOException::class.java) { Http.request(read, null) { stub } }
        assertEquals(1, stub.closed)
        assertTrue(stub.readClosed)
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { Http.request(read, null) { error("interrupted") } }
        } finally { Thread.interrupted() }
    }

    @Test fun statusErrorsNeverReplayOrIncludeTheUrlButRawCallersCanReadErrorBodies() {
        for (code in listOf(403, 429, 503)) {
            for (json in listOf(null, "{}")) {
                val stub = Stub(code, "error".toByteArray())
                val failure = assertThrows(Http.HttpStatusException::class.java) {
                    Http.request("$read?private=sample", json) { stub }
                }
                assertEquals(code, failure.code)
                assertEquals("http $code", failure.message)
                assertEquals(1, stub.closed)
                assertEquals("error", Http.text(stub))
            }
        }
        assertEquals("", Http.text(Stub(500, ByteArray(0))))
    }

    @Test fun responseLimitIsInBytesAndOversizeDoesNotDownloadTwice() {
        assertEquals(4 * 1024 * 1024, Http.MAX_BYTES)
        assertEquals(Http.MAX_BYTES, Http.text(Stub(bytes = ByteArray(Http.MAX_BYTES))).length)
        val stub = Stub(bytes = ByteArray(Http.MAX_BYTES + 1))
        assertThrows(IOException::class.java) { Http.request(read, null) { stub } }
        assertTrue(stub.readClosed)
        assertEquals(1, stub.closed)
    }
}
