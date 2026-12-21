package cn.nynu.campusdemo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class LegacyHomeworkForegroundWindowTest {
    @Test fun firstOpenCanBeClaimedOnceAndStoppingHidesTheHeldOpening() {
        val gate = LegacyHomeworkForegroundWindow(Any())
        assertEquals(0L, gate.opened())
        assertFalse(gate.claim(0))
        gate.mark(200)
        assertFalse(gate.claim(199))
        assertEquals(200L, gate.opened())
        assertTrue(gate.claim(200))
        assertFalse(gate.claim(200))
        assertEquals(0L, gate.opened())
        gate.mark(0)
        assertEquals(0L, gate.opened())
        assertFalse(gate.claim(200))
        gate.mark(201)
        assertFalse(gate.claim(200))
        assertTrue(gate.claim(201))
    }

    @Test fun reopeningAtTheSameLegacyTimestampStillResetsTheClaim() {
        val gate = LegacyHomeworkForegroundWindow(Any())
        gate.mark(350)
        assertTrue(gate.claim(350))
        gate.mark(350)
        assertEquals(350L, gate.opened())
        assertTrue(gate.claim(350))
    }

    @Test fun simultaneousCallbacksOnlyClaimOnce() {
        val gate = LegacyHomeworkForegroundWindow(Any())
        gate.mark(700)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val contenders = List(8) {
                executor.submit<Boolean> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    gate.claim(700)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertEquals(1, contenders.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(0L, gate.opened())
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun aHostHoldingItsOriginalMonitorAlsoBlocksThisKotlinGate() {
        val hostMonitor = Any()
        val gate = LegacyHomeworkForegroundWindow(hostMonitor)
        gate.mark(900)
        val attempting = CountDownLatch(1)
        val result = FutureTask { attempting.countDown(); gate.claim(900) }
        val worker = Thread(result, "legacy-foreground-gate-test").apply { isDaemon = true }
        synchronized(hostMonitor) {
            worker.start()
            assertTrue(attempting.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (worker.state != Thread.State.BLOCKED && !result.isDone && System.nanoTime() < deadline)
                Thread.yield()
            assertEquals(Thread.State.BLOCKED, worker.state)
            assertFalse(result.isDone)
        }
        assertTrue(result.get(5, TimeUnit.SECONDS))
    }
}
