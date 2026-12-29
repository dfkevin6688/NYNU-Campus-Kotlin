package cn.nynu.campusdemo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.core.request.CallScope
import cn.nynu.campusdemo.core.request.OnceClose
import cn.nynu.campusdemo.core.request.SingleFlight

@OptIn(ExperimentalCoroutinesApi::class)
class RequestLifetimeTest {
    @Test fun callScopeCancelsOnceAndIgnoresLateRegistrations() {
        val scope = CallScope()
        var closes = 0
        val unregister = scope.register { closes++ }
        scope.cancel()
        scope.cancel()
        assertEquals(1, closes)
        assertTrue(scope.isCancelled())
        // A request opened during teardown is closed immediately and never counted twice.
        val immediate = scope.register { closes++ }
        assertEquals(2, closes)
        immediate()
        unregister()
        assertEquals(2, closes)
    }

    @Test fun unregisteringFinishedRequestKeepsScopeBounded() {
        val scope = CallScope()
        var closes = 0
        repeat(500) {
            val off = scope.register { closes++ }
            off()
        }
        scope.cancel()
        assertEquals(0, closes)
        val keep = scope.register { closes++ }
        scope.cancel()
        assertEquals(1, closes)
        keep()
        keep()
        assertEquals(1, closes)
    }

    @Test fun onceCloseRunsOnlyOnceEvenWhenDisconnectThrows() {
        val target = Any()
        var calls = 0
        val close = OnceClose(target) { calls++; throw IllegalStateException("already closed") }
        close.close()
        close.close()
        assertEquals(1, calls)
        assertTrue(close.isClosed)
    }

    @Test fun identicalConcurrentReadsShareOneExecutionAndOneResult() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        var runs = 0
        val gate = CompletableDeferred<Int>()
        val first = async { flights.run("lib:search:a") { runs++; gate.await() } }
        runCurrent()
        val second = async { flights.run("lib:search:a") { runs++; gate.await() } }
        val other = async { flights.run("lib:search:b") { runs++; gate.await() } }
        runCurrent()
        assertEquals(2, runs)
        assertEquals(2, flights.activeCount())
        gate.complete(11)
        assertEquals(11, first.await().getOrThrow())
        assertEquals(11, second.await().getOrThrow())
        assertEquals(11, other.await().getOrThrow())
        assertEquals(2, runs)
        assertEquals(0, flights.activeCount())
    }

    @Test fun failedReadIsSharedButNeverBlocksTheNextAttempt() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        var runs = 0
        val gate = CompletableDeferred<Unit>()
        val first = async { flights.run("k") { runs++; gate.await(); error("boom") } }
        runCurrent()
        val second = async { flights.run("k") { runs++; gate.await(); error("boom") } }
        runCurrent()
        gate.complete(Unit)
        assertTrue(first.await().isFailure)
        assertTrue(second.await().isFailure)
        assertEquals(1, runs)
        assertEquals(0, flights.activeCount())
        val third = flights.run("k") { runs++; 5 }
        assertEquals(5, third.getOrThrow())
        assertEquals(2, runs)
        assertEquals(0, flights.activeCount())
    }

    @Test fun cancellingOneWaiterKeepsSharedRequestAliveForOtherSubscribers() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Int>()
        var runs = 0
        val first = launch { flights.run("k") { runs++; started.complete(Unit); gate.await() } }
        started.await()
        val second = async { flights.run("k") { runs++; started.complete(Unit); gate.await() } }
        runCurrent()
        first.cancelAndJoin()
        gate.complete(9)
        assertEquals(9, second.await().getOrThrow())
        assertEquals(1, runs)
        assertEquals(0, flights.activeCount())
    }

    @Test fun cancellingTheLastWaiterCancelsTheUnderlyingWorkAndRemovesEntry() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        val started = CompletableDeferred<Unit>()
        var finished = false
        val waiter = launch {
            flights.run("k") {
                started.complete(Unit)
                try { awaitCancellation() } finally { finished = true }
            }
        }
        started.await()
        assertEquals(1, flights.activeCount())
        waiter.cancelAndJoin()
        runCurrent()
        assertTrue(finished)
        assertEquals(0, flights.activeCount())
        // The same key works again afterwards; the cancelled entry did not poison it.
        assertEquals(4, flights.run("k") { 4 }.getOrThrow())
        assertEquals(0, flights.activeCount())
    }

    @Test fun differentParametersOrAccountsNeverShareWork() = runTest {
        val flights = SingleFlight<String, String>(backgroundScope)
        var runs = 0
        val a = async { flights.run("acctA|search|cats") { runs++; "A" } }
        val b = async { flights.run("acctB|search|cats") { runs++; "B" } }
        assertEquals("A", a.await().getOrThrow())
        assertEquals("B", b.await().getOrThrow())
        assertEquals(2, runs)
        assertFalse(flights.activeCount() > 0)
    }

    @Test fun failedSharedReadDoesNotCancelCallerScope() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        coroutineScope {
            val first = async { flights.run("k") { error("boom") } }
            val second = async { flights.run("k") { error("boom") } }
            assertTrue(first.await().isFailure)
            assertTrue(second.await().isFailure)
            assertTrue(isActive)
            // The caller's scope is still usable for unrelated work after the shared failure.
            assertEquals(3, flights.run("k2") { 3 }.getOrThrow())
        }
        assertEquals(0, flights.activeCount())
    }

    @Test fun restartedRequestWithSameKeySurvivesStaleCleanup() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        val firstStarted = CompletableDeferred<Unit>()
        val firstFinished = CompletableDeferred<Unit>()
        val waiter = launch {
            flights.run("k") {
                firstStarted.complete(Unit)
                try { awaitCancellation() } finally { firstFinished.complete(Unit) }
            }
        }
        firstStarted.await()
        val gate = CompletableDeferred<Int>()
        waiter.cancelAndJoin()
        // Restart before the cancelled shared job's finally block has necessarily run.
        val restarted = async { flights.run("k") { gate.await() } }
        runCurrent()
        firstFinished.await()
        assertEquals(1, flights.activeCount())
        gate.complete(7)
        assertEquals(7, restarted.await().getOrThrow())
        assertEquals(0, flights.activeCount())
    }

    @Test fun cancelAllWaitersThenSharedJobEnds() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        val started = CompletableDeferred<Unit>()
        var finished = false
        val waiters = List(3) {
            launch {
                flights.run("k") {
                    if (it == 0) started.complete(Unit)
                    try { awaitCancellation() } finally { finished = true }
                }
            }
        }
        started.await()
        runCurrent()
        waiters.take(2).forEach { it.cancelAndJoin() }
        assertFalse(finished)
        assertEquals(1, flights.activeCount())
        waiters[2].cancelAndJoin()
        runCurrent()
        assertTrue(finished)
        assertEquals(0, flights.activeCount())
    }

    @Test fun concurrentCancelAndLateRegistrationRunEachActionOnce() {
        repeat(30) {
            val scope = CallScope()
            val hits = java.util.concurrent.atomic.AtomicInteger()
            repeat(8) { scope.register { hits.incrementAndGet() } }
            val start = java.util.concurrent.CountDownLatch(1)
            val threads = (1..8).map {
                Thread {
                    start.await()
                    scope.cancel()
                    scope.register { hits.incrementAndGet() }
                }.apply { start() }
            }
            start.countDown()
            threads.forEach { it.join(5_000) }
            assertEquals(16, hits.get())
        }
    }

    @Test fun waiterCancelledAfterCompletionDoesNotCorruptSharedState() = runTest {
        val flights = SingleFlight<String, Int>(backgroundScope)
        val gate = CompletableDeferred<Int>()
        val waiter = launch { flights.run("k") { gate.await() } }
        runCurrent()
        val second = async { flights.run("k") { 0 } }
        gate.complete(8)
        assertEquals(8, second.await().getOrThrow())
        waiter.join()
        assertEquals(0, flights.activeCount())
        // Later, cancelling an unrelated caller must not affect the map or subsequent flights.
        val cancelled = async { flights.run("k3") { awaitCancellation() } }
        runCurrent()
        cancelled.cancelAndJoin()
        runCurrent()
        assertEquals(0, flights.activeCount())
        assertEquals(5, flights.run("k") { 5 }.getOrThrow())
    }
}
