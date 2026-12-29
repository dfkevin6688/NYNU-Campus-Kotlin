package cn.nynu.campusdemo

import java.io.StringReader
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.WebViewSyncBase
import cn.nynu.campusdemo.feature.academic.readSyncAsset
import cn.nynu.campusdemo.feature.academic.standalonePageReader
import cn.nynu.campusdemo.feature.academic.disposeSyncView

class WebViewSyncBaseTest {
    @Test fun readsAssetsWithJavaBufferedReaderLineSemantics() {
        var didClose = false
        val source = object : StringReader("a\r\n\r\nb\rc") {
            override fun close() { didClose = true; super.close() }
        }
        assertEquals("a\n\nb\nc\n", readSyncAsset(source))
        assertEquals("", readSyncAsset(StringReader("")))
        assertEquals("a\n", readSyncAsset(StringReader("a\n")))
        assertTrue(didClose)
    }

    @Test fun preservesCommentsAndProtectsReturnFromAsi() {
        assertEquals("", WebViewSyncBase.body(null))
        assertEquals("\u00a0", WebViewSyncBase.body("\u00a0"))
        assertEquals("(/* reader */\n(() => 1)()\n)", standalonePageReader("\r\n/* reader */\n(() => 1)(); ;\r\n"))
        assertEquals("(function(args) { return args; }\n)", standalonePageReader("\r\nfunction(args) { return args; };\r\n"))
        assertEquals("((() => 1)() // final comment\n)", standalonePageReader("(() => 1)() // final comment"))
    }

    @Test fun stopFailureStillDetachesAndDestroysButDetachFailurePropagates() {
        val calls = mutableListOf<String>()
        disposeSyncView("view", { calls += "stop"; error("renderer gone") }, { calls += "detach" }, { calls += "destroy" })
        assertEquals(listOf("stop", "detach", "destroy"), calls)
        calls.clear()
        assertThrows(IllegalArgumentException::class.java) {
            disposeSyncView("view", { calls += "stop" }, { calls += "detach"; throw IllegalArgumentException() },
                { calls += "destroy" })
        }
        assertEquals(listOf("stop", "detach"), calls)
    }
}
