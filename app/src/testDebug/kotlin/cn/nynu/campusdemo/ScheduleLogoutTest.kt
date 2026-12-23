package cn.nynu.campusdemo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleLogoutTest {
    @Test fun logoutJournalsAndDrainsBothKindsOfCommitBeforeClearing() = runTest {
        val events = mutableListOf<String>()
        val release = List(2) { CompletableDeferred<Unit>() }
        val writes = release.mapIndexed { i, wait -> launch {
            withContext(NonCancellable) {
                wait.await()
                events += "write$i"
            }
        } }
        runCurrent()
        val logout = launch {
            clearIdentity(writes, { events += "pending=$it"; true },
                { events += "room" }, { events += "widgets" }, { events += "local"; true }, { events += "cookies" })
        }
        runCurrent()
        assertTrue(writes.all { it.isCancelled })
        assertEquals(listOf("pending=true"), events)
        release[1].complete(Unit)
        runCurrent()
        assertEquals(listOf("pending=true", "write1"), events)
        release[0].complete(Unit)
        logout.join()
        assertEquals(listOf("pending=true", "write1", "write0", "room", "widgets", "local", "cookies", "pending=false"), events)
    }

    @Test fun olderOverlappingWritesRemainTrackedUntilCompletion() = runTest {
        val registry = ExitWrites()
        val finished = launch {}
        finished.join()
        registry.track(finished)
        assertTrue(registry.snapshot().isEmpty())
        val older = launch { CompletableDeferred<Unit>().await() }
        val newer = launch { CompletableDeferred<Unit>().await() }
        registry.track(older).start()
        registry.track(newer).start()
        assertEquals(setOf(older, newer), registry.snapshot().toSet())
        newer.cancel()
        newer.join()
        assertEquals(listOf(older), registry.snapshot())
        older.cancel()
        older.join()
        assertTrue(registry.snapshot().isEmpty())
    }

    @Test fun cleanupFailureDoesNotEraseDurableMarker() = runTest {
        for (broken in listOf("marker", "room", "widgets", "local", "cookies")) {
            val events = mutableListOf<String>()
            val result = runCatching {
                clearIdentity(emptyList(), { events += "$it"; !it || broken != "marker" },
                    { events += "room"; check(broken != "room") },
                    { events += "widgets"; check(broken != "widgets") },
                    { events += "local"; broken != "local" },
                    { events += "cookies"; check(broken != "cookies") })
            }
            assertTrue(result.isFailure)
            assertEquals("true", events.first())
            assertFalse("false" in events)
            if (broken == "local") assertTrue("cookies" in events)
            if (broken == "marker") assertEquals(listOf("true"), events)
        }
    }

    @Test fun noDuplicateExitOrStaleCompletionCanReopenCacheWrites() {
        val fence = ExitFence()
        val first = fence.begin()!!
        assertEquals(1L, fence.revision)
        assertNull(fence.begin())
        assertFalse(fence.write({ false }) { error("blocked") })
        fence.finish(first, false)
        assertTrue(fence.blocked { false })
        val second = fence.begin()!!
        assertEquals(2L, fence.revision)
        fence.finish(first, true)
        assertFalse(fence.write({ false }) { error("blocked") })
        fence.finish(second, true)
        assertFalse(fence.write({ true }) { error("persisted marker") })
        assertTrue(fence.write({ false }) { true })
        assertFalse(fence.use(0L, { false }, false) { error("stale service instance") })
        assertTrue(fence.use(2L, { false }, false) { true })
    }

    @Test fun timedOutPlatformClearIsAwaitedByRetryWithoutSecondDeletion() = runTest {
        val cleanup = CallbackCleanup()
        lateinit var complete: () -> Unit
        var calls = 0
        val failure = runCatching {
            withTimeout(50) { cleanup.await { calls++; complete = it } }
        }
        assertTrue(failure.exceptionOrNull() is TimeoutCancellationException)
        var finished = false
        val retry = launch {
            cleanup.await { calls++; error("double clear") }
            finished = true
        }
        runCurrent()
        assertFalse(finished)
        assertEquals(1, calls)
        complete()
        retry.join()
        assertTrue(finished)
        cleanup.await { calls++; it() }
        assertEquals(2, calls)
    }
}
