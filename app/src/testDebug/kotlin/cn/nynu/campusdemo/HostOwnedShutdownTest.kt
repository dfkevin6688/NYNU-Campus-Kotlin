package cn.nynu.campusdemo

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test

class HostOwnedShutdownTest {
    private class Fixture {
        val calls = mutableListOf<String>()
        var page: String? = "old"
        var bridgeActive = true
        var ownersFail: RuntimeException? = null
        var disposeFails: RuntimeException? = null
        var finishing = false
        var destroyed = false
        private val dispatcher = Thread.currentThread()

        private fun record(event: String) {
            assertSame(dispatcher, Thread.currentThread())
            calls += event
        }
        private fun worker(name: String) = object : AbstractExecutorService() {
            override fun shutdownNow(): MutableList<Runnable> {
                assertFalse("report worker shuts down after bridge invalidation", bridgeActive)
                record(name)
                return mutableListOf()
            }
            override fun shutdown(): Unit = error("legacy uses shutdownNow")
            override fun execute(task: Runnable): Unit = error("teardown cannot queue work")
            override fun isShutdown() = name in calls
            override fun isTerminated() = isShutdown
            override fun awaitTermination(time: Long, unit: TimeUnit) = isShutdown
        }

        fun destroy() = HostOwnedShutdown.run(
            Runnable { record("inbox") },
            Runnable { record("invalidate"); bridgeActive = false },
            worker("report"),
            Runnable {
                record("existing owners")
                ownersFail?.let { throw it }
            },
            Supplier { record("take page"); page.also { page = null } },
            Consumer {
                assertNull(page)
                record("dispose $it")
                disposeFails?.let { error -> throw error }
            },
        )

        fun lateRecovery(recovery: HostPageRecovery) = recovery.afterPostedExit(
            BooleanSupplier { !finishing && !destroyed && page == null },
            Runnable { fail("must not close unrelated owners") },
            LongSupplier { error("must not clock invalid host") },
            Runnable { fail("must not reopen invalid host") },
            Consumer { fail("must not add a retry button to an invalid host") },
        )
    }

    private val cleanup = listOf("inbox","invalidate","report","existing owners","take page")

    @Test fun closesExistingOwnersInTheSameThreadAfterTheOriginalWorkerOrder() {
        val fixture = Fixture()
        fixture.destroy()
        assertEquals(cleanup + "dispose old", fixture.calls)
    }

    @Test fun repeatReplaysOwnerCleanupButOnlyDisposesATakenPageOnce() {
        val fixture = Fixture()
        fixture.destroy()
        fixture.destroy()
        assertEquals(cleanup + "dispose old" + cleanup, fixture.calls)
        assertNull(fixture.page)
    }

    @Test fun noPageDoesNotSkipOtherResources() {
        val fixture = Fixture().apply { page = null }
        fixture.destroy()
        assertEquals(cleanup,fixture.calls)
    }

    @Test fun cleanupFailuresPropagateWithoutRunningLegacyLaterSteps() {
        val failure = IllegalStateException("synthetic close failure")
        val owners = Fixture().apply { ownersFail = failure }
        try {
            owners.destroy()
            fail("old close exception must propagate")
        } catch (got: IllegalStateException) {
            assertSame(failure, got)
        }
        assertEquals(cleanup.dropLast(1),owners.calls)
        assertEquals("old",owners.page)

        val page = Fixture().apply { disposeFails = failure }
        try {
            page.destroy()
            fail("old dispose exception must propagate")
        } catch (got: IllegalStateException) {
            assertSame(failure, got)
        }
        assertEquals(cleanup + "dispose old",page.calls)
        assertNull(page.page)
    }

    @Test fun alreadyPostedRecoveryCannotReopenFinishingDestroyedOrReplacedHosts() {
        val pending = HostPageRecovery()
        val finishing = Fixture().apply { finishing = true; page = null }
        val destroyed = Fixture().apply { destroy(); destroyed = true; calls.clear() }
        val replaced = Fixture().apply { page = "replacement" }
        for (host in listOf(finishing, destroyed, replaced)) {
            host.lateRecovery(pending)
            assertTrue(host.calls.isEmpty())
        }
        assertEquals("replacement",replaced.page)
    }
}
