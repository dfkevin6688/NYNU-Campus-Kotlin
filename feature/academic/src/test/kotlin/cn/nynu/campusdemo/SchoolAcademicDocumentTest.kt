package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class SchoolAcademicDocumentTest {
    private val portal = "https://vpn.nynu.edu.cn/"
    private val home = "${portal}http/fixture/nysfjw/frame/homes.action"
    private val campus = "http://nysyjw.nynu.edu.cn/nysfjw/frame/homes.action"

    @Test fun matchingCommitStartsBeforeFinishAndFinishCannotInjectAgain() {
        for (url in listOf(home, campus)) {
            val state = SchoolAcademicDocument()
            state.onStarted(1, url)
            val document = SchoolDocument(1, url)
            assertTrue(state.begin(document, committed = true))
            assertFalse(state.begin(document, committed = false))
            assertTrue(state.isCurrent(document, 1, "$url#tab"))
            assertFalse(state.isCurrent(document, 1, "$url?different=true"))
        }
    }

    @Test fun redirectedOrMissingCommitUsesTheFinalDocumentAtFinish() {
        val state = SchoolAcademicDocument()
        state.onStarted(1, portal)
        val document = SchoolDocument(1, home)
        assertFalse(state.begin(document, committed = true))
        assertTrue(state.begin(document, committed = false))
        assertFalse(state.isCurrent(document, 1, portal))
        assertTrue(state.isCurrent(document, 1, home))
    }

    @Test fun reloadAndCloseRejectOldCallbacksEvenAtTheSameUrl() {
        val state = SchoolAcademicDocument()
        val previous = SchoolDocument(1, home)
        state.onStarted(1, home)
        assertTrue(state.begin(previous, committed = true))
        state.onStarted(2, home)
        assertFalse(state.isCurrent(previous, 2, home))
        assertFalse(state.begin(previous, committed = true))
        val reloaded = SchoolDocument(2, home)
        assertTrue(state.begin(reloaded, committed = true))
        assertFalse(state.isCurrent(previous, 2, home))
        state.clear()
        assertFalse(state.isCurrent(reloaded, 2, home))
    }

    @Test fun quickResultAndSlowResultUseTheBoundedPollSequence() {
        fun observeAt(ready: Long): Pair<Long, Int> {
            val poll = SchoolResultPoll()
            var now = 0L
            do {
                now += poll.nextDelay()
                poll.checked()
            } while (now < ready)
            return now to poll.checks
        }
        assertEquals(50L to 1, observeAt(30))
        assertEquals(300L to 3, observeAt(220))
        assertEquals(10_550L to 21, observeAt(10_000))
        val poll = SchoolResultPoll()
        repeat(20) { poll.nextDelay() }
        assertEquals(600L, poll.nextDelay())
        assertEquals(50L, poll.nextDelay(madeProgress = true))
        assertEquals(100L, poll.nextDelay())
    }
}
