package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HostGalleryLibraryReplyTest {
    @Test fun galleryInputDecodesOnlyTheOriginalJpegPrefixAndBoundedImageBytes() {
        for (raw in listOf(null, "data:image/png;base64,fixture", "data:image/jpeg")) {
            assertFalse(HostLegacyGallery.saveWith(raw, "fixture", { error("unexpected decode") },
                { error("unexpected save") }, { error("unexpected Toast") }, { error("unexpected report") }))
        }
        assertFalse(HostLegacyGallery.saveWith("data:image/jpeg;base64,fixture", null,
            { error("unexpected decode") }, { error("unexpected save") }, { error("unexpected Toast") }, { error("report") }))
        for (size in listOf(1023, 12 * 1024 * 1024 + 1)) {
            assertFalse(HostLegacyGallery.saveWith("data:image/jpeg;base64,fixture", "fixture",
                { ByteArray(size) }, { error("out of bounds") }, { error("out of bounds") }, { error("report") }))
        }
    }

    @Test fun galleryFilenameAndBytesReachOnlyExistingAppLocalSinkAndSuccessNotifies() {
        val scratch = ByteArray(1024)
        val events = mutableListOf<String>()
        val ok = HostLegacyGallery.saveWith("data:image/jpeg;base64,fixture", "fi/el\\d ?.JPG",
            { raw -> assertEquals("fixture", raw); scratch },
            { image ->
                assertEquals("fi_el_d_.JPG", image.displayName)
                assertSame(scratch, image.contents)
                events += "stored"
                true
            }, { events += "notified" }, { error("unexpected failure") })
        assertTrue(ok)
        assertEquals(listOf("stored", "notified"), events)
        assertTrue(HostLegacyGallery.saveWith("data:image/jpeg,small-fixture", "A".repeat(75),
            { scratch }, { assertEquals("A".repeat(72) + ".jpg", it.displayName); true }, {}, {}))
    }

    @Test fun invalidEncodingOrStoreFailureCannotReportSuccess() {
        val obj = "data:image/jpeg;base64,fixture"
        assertFalse(HostLegacyGallery.saveWith(obj, "fixture", { throw IllegalArgumentException("synthetic") },
            { error("invalid input") }, { error("invalid input") }, { error("invalid input wasn't logged") }))
        assertFalse(HostLegacyGallery.saveWith(obj, "fixture", { ByteArray(1024) },
            { false }, { error("store declined") }, { error("decline is not exception") }))
        val expected = IOException("synthetic write error")
        var actual: Exception? = null
        assertFalse(HostLegacyGallery.saveWith(obj, "fixture", { ByteArray(1024) },
            { throw expected }, { error("failure must not notify success") }, { actual = it }))
        assertSame(expected, actual)
    }

    @Test fun passiveReadOnlyLibraryReplyShowsExistingStatusButDoesNotReadIssueOnSuccess() {
        val data = JSONObject().put("count", 4)
        assertEquals("""window.libraryPersonalResult?.("r",{"count":4},null)""",
            HostLibraryReadReply.silentRead("r", data, "timeout"))
        assertEquals("""window.libraryPersonalResult?.("r",null,"图书馆响应超时，请稍后重试")""",
            HostLibraryReadReply.silentRead("r", null, "timeout"))
        assertEquals("""window.libraryPersonalResult?.("r",null,"未能读取馆藏数据，请稍后重试")""",
            HostLibraryReadReply.silentRead("r", null, "synthetic unknown"))
    }
}
