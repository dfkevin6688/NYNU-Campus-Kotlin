package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.AccountSyncTimers

import org.junit.Assert.*
import org.junit.Test

class AccountSyncTimersTest {
    private class Fixture : AccountSyncTimers.Queue {
        val queued = LinkedHashMap<Runnable, Long>()
        var time = 100L
        var trueExpired = false
        var polls = 0
        var ticks = 0
        val poll = Runnable { polls++ }
        val timers = AccountSyncTimers(this, 100L, { time }, poll, { trueExpired }, { ticks++ })
        override fun remove(callback: Runnable) { queued.remove(callback) }
        override fun post(callback: Runnable, delay: Long) { queued[callback] = delay }
        fun runFirst() { val next = queued.keys.first(); queued.remove(next); next.run() }
    }

    @Test fun repeatedPollingKeepsOneRunnableAndOriginalStartupCadence() {
        val f = Fixture()
        assertEquals(100L, f.timers.pollDelay())
        f.time = 2_600L
        assertEquals(400L, f.timers.pollDelay())
        f.timers.schedule(200L)
        f.timers.schedule(300L)
        assertEquals(mapOf(f.poll to 300L), f.queued)
        f.runFirst()
        assertEquals(1, f.polls)
    }

    @Test fun watchdogChoosesTheEarliestDeadlineAndClampsDelays() {
        val f = Fixture()
        f.timers.arm()
        val watchdog = f.queued.keys.single()
        assertEquals(1_000L, f.queued[watchdog])
        f.timers.deadline = 2_000
        f.timers.learningStepDeadline = 500
        f.timers.arm()
        assertEquals(500L, f.timers.nextDeadline())
        assertEquals(mapOf(watchdog to 400L), f.queued)
        f.time = 600L
        f.timers.arm()
        assertEquals(mapOf(watchdog to 0L), f.queued)
    }

    @Test fun expiryDoesNotRescheduleAndActiveWatchdogKeepsItsIdentity() {
        val f = Fixture()
        f.timers.arm()
        val watchdog = f.queued.keys.single()
        f.runFirst()
        assertEquals(1, f.ticks)
        assertSame(watchdog, f.queued.keys.single())
        f.trueExpired = true
        f.runFirst()
        assertEquals(1, f.ticks)
        assertTrue(f.queued.isEmpty())
    }

    @Test fun navigationCancelRemovesPollWithoutCancelingTheWatchdog() {
        val f = Fixture()
        f.timers.arm()
        val watchdog = f.queued.keys.single()
        f.timers.schedule(100L)
        f.timers.stopPolling()
        assertEquals(mapOf(watchdog to 1_000L), f.queued)
    }
}
