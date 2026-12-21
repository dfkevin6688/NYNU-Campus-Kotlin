package cn.nynu.campusdemo

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeStandardHttpTest {
    private class Fake : HttpURLConnection(URL("https://example.invalid/never-connect")) {
        val events = mutableListOf<String>()
        val buffer = ByteArrayOutputStream()
        var writingFails = false
        var openingFails = false
        var methodFails = false
        var closeFailure: IOException? = null
        override fun connect(): Unit = error("fake must never open a connection")
        override fun usingProxy() = false
        override fun disconnect() { events += "disconnect" }

        override fun setRequestMethod(method: String?) {
            events += "method:$method"
            if (methodFails) throw ProtocolException("synthetic method error")
            super.setRequestMethod(method)
        }

        override fun getOutputStream(): OutputStream {
            events += "output"
            if (openingFails) throw IOException("synthetic open error")
            return object : OutputStream() {
                override fun write(value: Int) { buffer.write(value) }
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    events += "write"
                    if (writingFails) throw IOException("synthetic write error")
                    buffer.write(bytes, offset, length)
                }
                override fun close() {
                    events += "close output"
                    closeFailure?.let { throw it }
                }
            }
        }
    }

    @Test fun queryEncodingKeepsTheExistingSeparatorIterationAndUtf8FormEscaping() {
        val query = linkedMapOf("sp ace" to "x+&", "名" to "测试", "empty" to "")
        val part = "sp+ace=x%2B%26&%E5%90%8D=%E6%B5%8B%E8%AF%95&empty="
        assertEquals("?$part", IlifeStandardHttp.querySuffix("/fixture", query))
        assertEquals("&$part", IlifeStandardHttp.querySuffix("/fixture?p=1", query))
        assertEquals("", IlifeStandardHttp.querySuffix("/fixture", null))
        assertEquals("", IlifeStandardHttp.querySuffix("/fixture?p=1", emptyMap()))
    }

    @Test fun getReadsOnceFromTheProvidedConnectionAndThenDisconnects() {
        val connection = Fake()
        val reply = JSONObject().put("code", 3)
        assertSame(reply, IlifeStandardHttp.receive(connection) {
            assertSame(connection, it)
            assertFalse(it.doOutput)
            connection.events += "read"
            reply
        })
        assertEquals(listOf("method:GET", "read", "disconnect"), connection.events)
    }

    @Test fun jsonPostWritesUtf8AndClosesOutputBeforeReadingEvenIfBodyIsAbsent() {
        for (body in listOf(null, JSONObject().put("label", "合成"))) {
            val connection = Fake()
            val reply = JSONObject()
            assertSame(reply, IlifeStandardHttp.sendJson(connection, body) {
                assertEquals("application/json; charset=utf-8", it.getRequestProperty("Content-Type"))
                assertTrue(it.doOutput)
                assertArrayEquals(body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0),
                    connection.buffer.toByteArray())
                connection.events += "read"
                reply
            })
            assertEquals(listOf("method:POST", "output", "write", "close output", "read", "disconnect"),
                connection.events)
        }
    }

    @Test fun responseFailurePropagatesWithoutRetryAndDisconnects() {
        val connection = Fake()
        val failure = IOException("synthetic read error")
        val thrown = assertThrows(IOException::class.java) {
            IlifeStandardHttp.receive(connection) { connection.events += "read"; throw failure }
        }
        assertSame(failure, thrown)
        assertEquals(listOf("method:GET", "read", "disconnect"), connection.events)
    }

    @Test fun failureOpeningOrWritingOutputStillReleasesTheConnectionAndNeverReads() {
        for (openFail in listOf(true, false)) {
            val connection = Fake().also { it.openingFails = openFail; it.writingFails = !openFail }
            assertThrows(IOException::class.java) {
                IlifeStandardHttp.sendJson(connection, JSONObject()) { error("no response before successful write") }
            }
            val expected = if (openFail) listOf("method:POST", "output", "disconnect")
            else listOf("method:POST", "output", "write", "close output", "disconnect")
            assertEquals(expected, connection.events)
        }
    }

    @Test fun outputCloseFailureIsNotSwallowedOrRetriedAndStillDisconnects() {
        val failure = IOException("synthetic close failure")
        val connection = Fake().also { it.closeFailure = failure }
        val thrown = assertThrows(IOException::class.java) {
            IlifeStandardHttp.sendJson(connection, JSONObject()) { error("must not read after close failure") }
        }
        assertSame(failure, thrown)
        assertEquals(listOf("method:POST", "output", "write", "close output", "disconnect"), connection.events)
    }
    @Test fun earlyMethodFailureAlsoReleasesTheConnection() {
        val connection = Fake().also { it.methodFails = true }
        assertThrows(ProtocolException::class.java) {
            IlifeStandardHttp.receive(connection) { error("not called") }
        }
        assertEquals(listOf("method:GET", "disconnect"), connection.events)
    }
}
