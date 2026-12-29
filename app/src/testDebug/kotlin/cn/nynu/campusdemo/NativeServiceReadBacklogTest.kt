package cn.nynu.campusdemo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.NativeServiceReadBacklog
import cn.nynu.campusdemo.common.scheduledCampusRead

class NativeServiceReadBacklogTest {
    private fun await(latch: CountDownLatch) = latch.await(3, TimeUnit.SECONDS)
    private fun runnable(action: () -> Unit) = Runnable(action)

    @Test fun onlyExistingReadsAreRoutedNeverAuthorizationOrPayments() {
        assertTrue(scheduledCampusRead("water", "status"))
        assertTrue(scheduledCampusRead("water", "scoreBalance"))
        assertTrue(scheduledCampusRead("ujing", "washerStatus"))
        assertTrue(scheduledCampusRead("ujing", "storeAvailability"))
        for (action in listOf("start", "end", "login", "logout", "sendCode", "openUrl", "points"))
            assertFalse(scheduledCampusRead("water", action))
        for (action in listOf("scan", "createOrder", "alipay", "payStatus", "login", "logout", "sendCode"))
            assertFalse(scheduledCampusRead("ujing", action))
        assertFalse(scheduledCampusRead("power", "status"))
    }

    @Test fun backlogIsBoundedAndBusyCompletesOnlyRejectedRequest() {
        NativeServiceReadBacklog(1, 1).use { queue ->
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val accepted = CountDownLatch(1)
            val unexpected = AtomicInteger()
            val busy = AtomicInteger()
            val noBusy = runnable { unexpected.incrementAndGet() }
            try {
                queue.submit({ true }, runnable { started.countDown(); release.await(3, TimeUnit.SECONDS) }, noBusy)
                assertTrue(await(started))
                queue.submit({ true }, runnable { accepted.countDown() }, noBusy)
                queue.submit({ true }, runnable { unexpected.incrementAndGet() }, runnable { busy.incrementAndGet() })
                assertEquals(1, busy.get())
                assertEquals(0, unexpected.get())
                assertEquals(1L, accepted.count)
            } finally {
                release.countDown()
            }
            assertTrue(await(accepted))
            assertEquals(0, unexpected.get())
        }
    }

    @Test fun queuedOldScopeIsDroppedBeforeAnyWork() {
        NativeServiceReadBacklog(1, 2).use { queue ->
            val active = AtomicBoolean(true)
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val drained = CountDownLatch(1)
            val unexpected = AtomicInteger()
            val rejected = runnable { unexpected.incrementAndGet() }
            try {
                queue.submit({ true }, runnable { started.countDown(); release.await(3, TimeUnit.SECONDS) }, rejected)
                assertTrue(await(started))
                queue.submit(active::get, runnable { unexpected.incrementAndGet() }, rejected)
                active.set(false)
                queue.submit(active::get, runnable { unexpected.incrementAndGet() }, rejected)
                queue.submit({ true }, runnable { drained.countDown() }, rejected)
            } finally {
                release.countDown()
            }
            assertTrue(await(drained))
            assertEquals(0, unexpected.get())
        }
    }


    @Test fun expiredQueueEntryCompletesBusyWithoutStartingItsRead() {
        val now = AtomicLong()
        NativeServiceReadBacklog(1, 1, 10, now::get).use { queue ->
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val busy = CountDownLatch(1)
            val unexpected = AtomicInteger()
            try {
                queue.submit({ true }, runnable { started.countDown(); release.await(3, TimeUnit.SECONDS) },
                    runnable { unexpected.incrementAndGet() })
                assertTrue(await(started))
                queue.submit({ true }, runnable { unexpected.incrementAndGet() }, runnable { busy.countDown() })
                now.set(10)
            } finally {
                release.countDown()
            }
            assertTrue(await(busy))
            assertEquals(0, unexpected.get())
        }
    }

    @Test fun closedViewNeverRunsQueuedOrLateTasks() {
        val queue = NativeServiceReadBacklog(1, 1)
        val running = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val unexpected = AtomicInteger()
        val rejected = runnable { unexpected.incrementAndGet() }
        try {
            queue.submit({ true }, runnable {
                try { running.countDown(); CountDownLatch(1).await(3, TimeUnit.SECONDS) }
                catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                finally { finish.countDown() }
            }, rejected)
            assertTrue(await(running))
            queue.submit({ true }, runnable { unexpected.incrementAndGet() }, rejected)
        } finally {
            queue.close()
        }
        assertTrue(await(finish))
        queue.submit({ true }, runnable { unexpected.incrementAndGet() }, rejected)
        assertEquals(0, unexpected.get())
    }
}
