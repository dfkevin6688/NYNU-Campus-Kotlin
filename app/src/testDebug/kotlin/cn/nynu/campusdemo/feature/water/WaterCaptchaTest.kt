package cn.nynu.campusdemo.feature.water

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the bounded captcha download helper (no real network). */
class WaterCaptchaTest {
    private class FakeConnection(
        url: String,
        private val code: Int,
        private val body: ByteArray,
    ) : HttpURLConnection(URL(url)) {
        val disconnected = AtomicBoolean(false)
        override fun connect() {}
        override fun disconnect() { disconnected.set(true) }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
    }

    @Test fun rejectsNonHttpsWithoutOpeningConnection() {
        var opened = false
        val result = waterCaptchaBytes("http://insecure.example/captcha.png") { _, _, _, _, _ ->
            opened = true
            throw AssertionError("must not open")
        }
        assertNull(result)
        assertFalse(opened)
        assertNull(waterCaptchaBytes("file:///etc/passwd") { _, _, _, _, _ -> throw AssertionError("must not open") })
    }

    @Test fun downloadsBytesWithTimeoutsAndDisconnects() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val ok = FakeConnection("https://captcha.example.invalid/a.png", 200, payload)
        var seenTimeout = 0
        val bytes = waterCaptchaBytes("https://captcha.example.invalid/a.png") { _, _, connectMs, readMs, _ ->
            seenTimeout = connectMs * 1000 + readMs
            ok
        }
        assertArrayEquals(payload, bytes)
        assertTrue(ok.disconnected.get())
        assertTrue(seenTimeout > 0)
    }

    @Test fun nonSuccessStatusReturnsNullAndStillDisconnects() {
        val failing = FakeConnection("https://captcha.example.invalid/a.png", 503, ByteArray(0))
        assertNull(waterCaptchaBytes("https://captcha.example.invalid/a.png") { _, _, _, _, _ -> failing })
        assertTrue(failing.disconnected.get())
    }
}
