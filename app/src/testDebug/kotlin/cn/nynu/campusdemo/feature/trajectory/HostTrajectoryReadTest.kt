package cn.nynu.campusdemo.feature.trajectory

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.trajectory.HostTrajectoryRead

class HostTrajectoryReadTest {
    private data class Reply(val page: String, val id: String, val rows: String?, val error: String?)

    @Test fun singleOwnedReadRejectsNewWorkAndClosesBeforeDelivery() {
        val actions = mutableListOf<String>()
        val replies = mutableListOf<Reply>()
        val read = HostTrajectoryRead<String, String>({ actions += "start $it" }, { actions += "close $it" })
        var resume: HostTrajectoryRead.Complete? = null
        read.open("page-1", "a", { resume = it; "first" }, { p, id, rows, issue ->
            actions += "deliver"
            replies += Reply(p, id, rows, issue)
        })
        read.open("page-2", "b", { error("shouldn't start a competing read") },
            { p, id, rows, issue -> replies += Reply(p, id, rows, issue) })
        assertEquals(listOf("start first"), actions)
        assertEquals(listOf(Reply("page-2", "b", null, "正在读取，请稍后重试")), replies)
        resume!!.completed("fixture", null)
        assertEquals(listOf("start first", "close first", "deliver"), actions)
        assertEquals(Reply("page-1", "a", "fixture", null), replies.last())
    }

    @Test fun lateResultCannotOwnAReusedPublicRequestId() {
        val closed = mutableListOf<String>()
        val replies = mutableListOf<Reply>()
        val read = HostTrajectoryRead<String, String>({}, { closed += it })
        val collect = HostTrajectoryRead.Deliver<String> { p, id, rows, issue -> replies += Reply(p, id, rows, issue) }
        var old: HostTrajectoryRead.Complete? = null
        var fresh: HostTrajectoryRead.Complete? = null
        read.open("old", "same", { old = it; "old reader" }, collect)
        read.cancel("wrong")
        assertTrue(closed.isEmpty())
        read.cancel("same")
        read.open("new", "same", { fresh = it; "new reader" }, collect)
        old!!.completed("outdated fixture", null)
        assertTrue(replies.isEmpty())
        fresh!!.completed("current fixture", null)
        assertEquals(listOf("old reader", "new reader"), closed)
        assertEquals(listOf(Reply("new", "same", "current fixture", null)), replies)
    }

    @Test fun windowCleanupInvalidatesLeaseBeforeClosingAndDoesNotCloseTwice() {
        val actions = mutableListOf<String>()
        var resume: HostTrajectoryRead.Complete? = null
        val read = HostTrajectoryRead<String, String>({}, {
            actions += "close"
            resume!!.completed("late during shutdown", null)
        })
        read.open("page", "a", { resume = it; "fixture" }, { _, _, _, _ -> error("old window received data") })
        read.clear()
        read.clear()
        assertEquals(listOf("close"), actions)
    }

    @Test fun failedCreateOrStartReleasesSlotAndReportsOnlyActualLocalFailure() {
        val closed = mutableListOf<String>()
        val replies = mutableListOf<Reply>()
        val read = HostTrajectoryRead<String, String>({ throw IllegalStateException("fixture start") }, { closed += it })
        val collect = HostTrajectoryRead.Deliver<String> { p, id, rows, issue -> replies += Reply(p, id, rows, issue) }
        read.open("page", "first", { throw IOException("fixture open") }, collect)
        read.open("page", "second", { "started" }, collect)
        assertEquals(listOf("started"), closed)
        assertEquals(listOf(
            Reply("page", "first", null, "无法开始读取轨迹，请重试"),
            Reply("page", "second", null, "无法开始读取轨迹，请重试"),
        ), replies)
    }

    @Test fun completionDuringCreationDoesNotStartAnAlreadyClosedRead() {
        val calls = mutableListOf<String>()
        val read = HostTrajectoryRead<String, String>({ error("must not start after completion") }, { calls += "close" })
        read.open("page", "a", { it.completed("fixture", null); "resource" }, { _, _, rows, _ ->
            assertEquals("fixture", rows)
            calls += "deliver"
        })
        read.clear()
        assertEquals(listOf("deliver", "close"), calls)
    }

    @Test fun replyScriptQuotesUntrustedTextAndKeepsWireNulls() {
        val rows = "fixture \"body\""
        assertEquals("window.trajectoryResult?.(\"id\",${JSONObject.quote(rows)},null)",
            HostTrajectoryRead.script("id", rows, null))
        assertEquals("window.trajectoryResult?.(\"id\",null,null)", HostTrajectoryRead.script("id", null, null))
    }
}
