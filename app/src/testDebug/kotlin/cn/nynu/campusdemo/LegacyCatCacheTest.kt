package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class LegacyCatCacheTest {
    @Test fun legacyFileKeyUsesExactUtf8AndLowercaseFixedWidthHex() {
        val inputs = listOf("", " fake 图 像  ", "A", "a", "模拟键#图\n猫", "\u00c5", "A\u030a")
        for (key in inputs) {
            val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            val legacy = bytes.joinToString("") { String.format("%02x", it) } + ".webp"
            val actual = LegacyCatCache.fileName(key)
            assertEquals(legacy, actual)
            assertTrue(Regex("[0-9a-f]{64}\\.webp").matches(actual))
        }
        assertNotEquals(LegacyCatCache.fileName(inputs[5]), LegacyCatCache.fileName(inputs[6]))
    }

    @Test fun emptyAndExactByteLimitBothSucceed() {
        for (size in listOf(0, 4_000_000)) {
            val input = ByteArray(size) { (it % 251).toByte() }
            val saved = ByteArrayOutputStream()
            LegacyCatCache.copyBody(ByteArrayInputStream(input), saved)
            assertArrayEquals(input, saved.toByteArray())
        }
    }

    @Test fun rejectsFirstOverflowingChunkBeforeAnyOfThatChunkIsWritten() {
        val saved = ByteArrayOutputStream()
        try {
            LegacyCatCache.copyBody(ByteArrayInputStream(ByteArray(4_000_001)), saved)
            fail("expected the original byte cap")
        } catch (error: IOException) {
            assertEquals("too large", error.message)
        }
        assertEquals((4_000_000 / 16_384) * 16_384, saved.size())
    }

    @Test fun shortReadsPassUnchangedWithoutClosingOrFlushingCallerStreams() {
        val input = object : ByteArrayInputStream(byteArrayOf(8, 0, -7, 20)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(2, len))
            override fun close(): Unit = error("input still owned by caller")
        }
        val out = object : ByteArrayOutputStream() {
            override fun flush(): Unit = error("caller flushes")
            override fun close(): Unit = error("caller closes")
        }
        LegacyCatCache.copyBody(input, out)
        assertArrayEquals(byteArrayOf(8, 0, -7, 20), out.toByteArray())
    }

    @Test fun ioFailurePropagatesUnchanged() {
        val expected = IOException("synthetic storage unavailable")
        val out = object : OutputStream() {
            override fun write(b: Int): Unit = throw expected
        }
        try {
            LegacyCatCache.copyBody(ByteArrayInputStream(byteArrayOf(4)), out)
            fail("unexpected success")
        } catch (error: IOException) {
            assertSame(expected, error)
        }
    }
}
