package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.common.ExitFence
import org.junit.Assert.assertEquals
import org.junit.Test

class WaterSummaryFenceTest {
    @Test fun delayedReadCannotOverwriteOrClearTheNextAccount() {
        val fence = ExitFence()
        var summary = ""
        val original = fence.revision
        fun write(revision: Long, value: String, scope: String? = "a", current: String? = "a", pending: Boolean = false) =
            fence.writeWaterSummary(revision, scope, { pending }, { current }) { summary = value }
        write(original, "first")
        write(original, "mismatch", current = "b")
        write(original, "missing", null, null)
        write(original, "pending", pending = true)
        assertEquals("first", summary)
        val ticket = checkNotNull(fence.begin())
        write(fence.revision, "frozen")
        assertEquals("first", summary)
        fence.finish(ticket, true)
        write(fence.revision, "second")
        write(original, "late")
        assertEquals("second", summary)
        write(original, "")
        assertEquals("second", summary)
    }
}
