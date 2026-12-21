package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class HostLocalPresentationTest {
    @Test fun manualRetryDetachesFirstAndCanOnlyOpenOnce() {
        val calls = mutableListOf<String>()
        val retry = HostLocalPresentation.retryOnce({ calls += "detach" },
            { calls += "check"; true }, { calls += "open" })
        retry.run()
        retry.run()
        assertEquals(listOf("detach", "check", "open"), calls)
    }

    @Test fun retryCannotReopenAfterTheActivityOrPageWasReplaced() {
        var current = true
        var detached = 0
        var opened = 0
        val retry = HostLocalPresentation.retryOnce({ detached++ }, { current }, { opened++ })
        current = false
        retry.run()
        current = true
        retry.run()
        assertEquals(1, detached)
        assertEquals(0, opened)
    }

    @Test fun retryIsConsumedBeforeReentrantDetachCallsBack() {
        lateinit var retry: Runnable
        var opens = 0
        retry = HostLocalPresentation.retryOnce({ retry.run() }, { true }, { opens++ })
        retry.run()
        assertEquals(1, opens)
    }

    @Test fun failedDetachKeepsItsOriginalErrorAndConsumesTheLocalAction() {
        val failure = IllegalStateException("synthetic detach failure")
        var detaches = 0
        val retry = HostLocalPresentation.retryOnce({ detaches++; throw failure },
            { error("must not check after detach failed") }, { error("must not reopen") })
        assertSame(failure, assertThrows(IllegalStateException::class.java) { retry.run() })
        retry.run()
        assertEquals(1, detaches)
    }

    @Test fun blankAndOversizedCallNumbersDoNotEvenPostToUi() {
        for (input in listOf(null, "", " \t\n\r", "A".repeat(257), "😀".repeat(128) + "Z")) {
            HostLocalPresentation.enqueueCopy(input, { error("invalid") }, { error("invalid") },
                { error("invalid") }, { error("invalid") }, { error("invalid") })
        }
    }

    @Test fun currentPageCopiesExactlyTheOriginalContentsAndKeepsTheUtf16Boundary() {
        val copied = mutableListOf<String>()
        val posted = mutableListOf<Runnable>()
        val original = "  synthetic  "
        val boundary = "😀".repeat(128)
        val nonAsciiSpace = " \u00a0 \t"
        for (input in listOf(original, boundary, nonAsciiSpace)) {
            HostLocalPresentation.enqueueCopy(input, { posted += it }, { true },
                { copied += it; true }, { false }, { error("no extra feedback") })
        }
        assertTrue(copied.isEmpty())
        posted.forEach(Runnable::run)
        assertEquals(listOf(original, boundary, nonAsciiSpace), copied)
    }

    @Test fun delayedCopyDoesNotTouchClipboardIfPageIsStale() {
        var active = true
        val pending = mutableListOf<Runnable>()
        HostLocalPresentation.enqueueCopy("fixture", { pending += it }, { active },
            { error("stale clipboard write") }, { error("stale feedback") }, { error("stale toast") })
        active = false
        pending.single().run()
    }

    @Test fun onlyAnActualClipboardWriteWithLegacyFeedbackShowsTheMessage() {
        var feedback = 0
        HostLocalPresentation.enqueueCopy("one", { it.run() }, { true }, { false },
            { error("no clipboard available") }, { feedback++ })
        HostLocalPresentation.enqueueCopy("two", { it.run() }, { true }, { true }, { false }, { feedback++ })
        HostLocalPresentation.enqueueCopy("three", { it.run() }, { true }, { true }, { true }, { feedback++ })
        assertEquals(1, feedback)
    }
}
