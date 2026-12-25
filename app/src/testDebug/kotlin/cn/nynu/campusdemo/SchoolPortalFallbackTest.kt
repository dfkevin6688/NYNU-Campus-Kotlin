package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class SchoolPortalFallbackTest {
    private class Queue {
        val posted = mutableListOf<Runnable>()
        val timers = mutableMapOf<Runnable, Long>()
        val fallback = SchoolPortalFallback(
            { posted.add(it) },
            { task, delay -> timers[task] = delay },
            { task -> posted.remove(task); timers.remove(task) },
        )
    }

    @Test fun homeAcceptedBeforeDeadlineRemovesTheTimer() {
        val queue = Queue()
        var timeouts = 0
        queue.fallback.arm { timeouts++ }
        val staleTimer = queue.timers.keys.single()
        assertEquals(8_000L, queue.timers.values.single())
        queue.fallback.cancel()
        assertFalse(queue.fallback.directEntryPending)
        assertTrue(queue.timers.isEmpty())
        staleTimer.run()
        assertEquals(0, timeouts)
    }

    @Test fun stalledDirectEntryKeepsTheEightSecondFallbackExactlyOnce() {
        val queue = Queue()
        var visits = 0
        queue.fallback.arm { assertTrue(queue.fallback.retry({ true }) { visits++ }) }
        val timer = queue.timers.keys.single()
        timer.run()
        timer.run()
        assertTrue(queue.timers.isEmpty())
        assertFalse(queue.fallback.retry({ true }) { visits++ })
        val retry = queue.posted.single()
        retry.run()
        retry.run()
        assertEquals(1, visits)
    }

    @Test fun homeAcceptedBetweenPostingAndExecutionCancelsThePortalVisit() {
        val queue = Queue()
        var visits = 0
        queue.fallback.arm { fail("expected the immediate fallback trigger to cancel the timer") }
        assertTrue(queue.fallback.retry({ true }) { visits++ })
        val stale = queue.posted.single()
        queue.fallback.cancel()
        assertTrue(queue.posted.isEmpty())
        stale.run()
        assertEquals(0, visits)
    }

    @Test fun deferredFallbackRechecksItsOwnerBeforeRunning() {
        val invalidations = listOf("new navigation", "view closed", "authentication started", "expired")
        for (reason in invalidations) {
            val queue = Queue()
            var current = true
            queue.fallback.arm { fail("unexpected timeout") }
            assertTrue(queue.fallback.retry({ current }) { fail("portal opened after $reason") })
            current = false
            queue.posted.single().run()
            assertFalse(queue.fallback.retry({ true }) { fail("reused the old attempt") })
        }
    }

    @Test fun rejectedTriggerDoesNotConsumeAndNewAttemptDisownsOldWork() {
        val queue = Queue()
        queue.fallback.arm { fail("old timer ran") }
        val oldTimer = queue.timers.keys.single()
        assertFalse(queue.fallback.retry({ false }) { fail("invalid trigger") })
        assertTrue(queue.fallback.directEntryPending)
        assertTrue(queue.fallback.retry({ true }) { fail("old portal callback ran") })
        val oldRetry = queue.posted.single()
        queue.fallback.arm {}
        oldTimer.run()
        oldRetry.run()
        assertTrue(queue.fallback.directEntryPending)
        assertTrue(queue.posted.isEmpty())
        assertEquals(1, queue.timers.size)
    }
}
