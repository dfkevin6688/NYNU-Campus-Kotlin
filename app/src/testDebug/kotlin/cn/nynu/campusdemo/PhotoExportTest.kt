package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CancellationException
import cn.nynu.campusdemo.common.PendingPhotoExport
import cn.nynu.campusdemo.common.decodePhotoExport
import cn.nynu.campusdemo.common.photoExportName
import cn.nynu.campusdemo.common.writePhotoExport

class PhotoExportTest {
    private val jpeg = byteArrayOf(-1, -40, -1, 1, 2, 3)
    private fun data(bytes: ByteArray = jpeg) = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes)

    @Test fun boundedInlinePayloadPreservesRawBytes() {
        assertArrayEquals(jpeg, decodePhotoExport(data(), 1, 6))
        assertNull(decodePhotoExport(data(), 7, 9))
        assertNull(decodePhotoExport(data(), 1, 5))
        assertNull(decodePhotoExport(data(jpeg.copyOf(10)), 1, 9))
        assertNull(decodePhotoExport("data:image/jpeg;base64,AA=A", 1, 6))
        assertNull(decodePhotoExport(data().replace("jpeg", "jpeg-inexact"), 1, 6))
        assertNull(decodePhotoExport(data(byteArrayOf(-1, -40, 0)), 1, 6))
        assertNull(decodePhotoExport(null))
    }

    @Test fun displayNameKeepsReadableUnicodeAndOneSuffix() {
        assertEquals("猫咪_开心.jpg", photoExportName("猫咪/开心.jpg.JPG"))
        assertEquals("猫咪.jpg", photoExportName(" ... "))
        assertEquals("猫咪.jpg", photoExportName("\u0000\u202E.JPG"))
        val title = photoExportName("正在看猫😺".repeat(160))
        assertTrue(title.toByteArray(Charsets.UTF_8).size <= 220)
        assertTrue(title.endsWith(".jpg"))
        assertFalse('\uFFFD' in title)
    }

    private class Handle(
        private val failure: String = "",
        private val afterClose: () -> Unit = {},
    ) : PendingPhotoExport {
        val calls = mutableListOf<String>()
        val bytes = ByteArrayOutputStream()

        override fun output(): OutputStream? {
            calls += "open"
            if (failure == "null") return null
            return object : OutputStream() {
                override fun write(value: Int) {
                    if (failure == "write") throw IOException("synthetic write")
                    bytes.write(value)
                }

                override fun close() {
                    calls += "close"
                    afterClose()
                    if (failure == "close") throw IOException("synthetic close")
                }
            }
        }

        override fun publish(): Boolean {
            calls += "publish"
            if (failure == "throw") throw IOException("synthetic commit")
            return failure != "commit"
        }
        override fun discard() { calls += "discard" }
    }

    private fun save(handle: Handle): Boolean = writePhotoExport(jpeg, { true }, { it() }) { handle }

    @Test fun successPublishesAfterCloseAndNeverDiscards() {
        val handle = Handle()
        assertTrue(save(handle))
        assertEquals(listOf("open", "close", "publish"), handle.calls)
        assertArrayEquals(jpeg, handle.bytes.toByteArray())
    }

    @Test fun streamFailureDiscardsWithoutPublishing() {
        for (error in listOf("null", "write", "close")) {
            val handle = Handle(error)
            assertFalse(save(handle))
            assertFalse("publish" in handle.calls)
            assertEquals(1, handle.calls.count { it == "discard" })
        }
    }

    @Test fun refusedOrExceptionalPublicationRollsBackOnce() {
        for (error in listOf("commit", "throw")) {
            val handle = Handle(error)
            assertFalse(save(handle))
            assertEquals(listOf("open", "close", "publish", "discard"), handle.calls)
        }
    }

    @Test fun invalidatedLeaseCannotPublishAndRollsBackOwnPendingHandle() {
        var active = true
        val handle = Handle(afterClose = { active = false })
        assertFalse(writePhotoExport(jpeg, { active }, { active && it() }) { handle })
        assertEquals(listOf("open", "close", "discard"), handle.calls)
    }

    @Test fun cancellationDoesNotPublishAndPendingIsCleaned() {
        val handle = Handle()
        assertThrows(CancellationException::class.java) {
            writePhotoExport(jpeg, { true }, { throw CancellationException("synthetic teardown") }) { handle }
        }
        assertEquals(listOf("open", "close", "discard"), handle.calls)
    }

    @Test fun unavailableLeaseOrStorageNeverStartsPublication() {
        var opened = false
        assertFalse(writePhotoExport(jpeg, { false }, { error("must not publish") }) { opened = true; null })
        assertFalse(opened)
        assertFalse(writePhotoExport(jpeg, { true }, { error("must not publish") }) { null })
    }
}
