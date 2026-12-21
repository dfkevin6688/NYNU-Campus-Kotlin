package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test

class HostPageAssemblyTest {
    private data class MockPage(val generation: Int)

    private class Host {
        private val thread = Thread.currentThread()
        var current: MockPage? = null
        var factories = 0
        val events = mutableListOf<String>()
        val attached = mutableListOf<MockPage>()
        val loaded = mutableListOf<MockPage>()
        var failAt: String? = null
        val failure = IllegalStateException("synthetic assembly failure")

        private fun record(step: String) {
            assertSame(thread, Thread.currentThread())
            events += step
            if (step == failAt) throw failure
        }

        fun assemble() = HostPageAssembly.assemble(
            Supplier {
                record("create")
                MockPage(++factories)
            },
            Consumer { next -> current = next; record("publish") },
            Runnable { assertNotNull(current); record("settings") },
            Runnable { record("attach"); attached += requireNotNull(current) },
            Runnable { record("bridge") },
            Runnable { record("subclass") },
            Runnable { record("load"); loaded += requireNotNull(current) },
        )

        fun afterPostedRecovery(stillEligible: Boolean) = HostPageRecovery().afterPostedExit(
            BooleanSupplier { stillEligible },
            Runnable { events += "release"; current = null },
            LongSupplier { 10_000L },
            Runnable { assemble() },
            Consumer { error("first recovery must not prompt") },
        )
    }

    private val order = listOf("create", "publish", "settings", "attach", "bridge", "subclass", "load")

    @Test fun initialViewIsPublishedAndAttachedBeforeBridgeAndLocalLoadOnOriginalThread() {
        val host = Host()
        host.assemble()
        assertEquals(order,host.events)
        assertSame(host.current,host.attached.single())
        assertSame(host.attached.single(),host.loaded.single())
    }

    @Test fun eachAcceptedRebuildCreatesOneReplacementRatherThanReusingTheDisposedPage() {
        val host = Host()
        host.assemble()
        val old = host.current
        host.afterPostedRecovery(true)
        host.afterPostedRecovery(true)
        assertEquals(order + "release" + order + "release" + order,host.events)
        assertEquals(listOf(MockPage(1),MockPage(2),MockPage(3)),host.loaded)
        assertNotSame(old,host.current)
        assertSame(host.loaded.last(),host.current)
        assertEquals(3,host.factories)
    }

    @Test fun aLateRejectedRecoveryDoesNotTouchTheAlreadyInstalledReplacement() {
        val host = Host()
        host.assemble()
        val replacement = host.current
        host.events.clear()
        host.afterPostedRecovery(false)
        assertTrue(host.events.isEmpty())
        assertEquals(1,host.factories)
        assertSame(replacement,host.current)
    }

    @Test fun factoryOrSettingsFailurePropagatesWithoutAttachingOrInstallingTheBridge() {
        for (stage in listOf("create","settings")) {
            val host = Host().apply { failAt = stage }
            assertFailure(host)
            assertEquals(order.take(order.indexOf(stage)+1),host.events)
            assertTrue(host.attached.isEmpty())
            assertTrue(host.loaded.isEmpty())
        }
    }

    @Test fun subclassFailureAfterExistingBridgeStillPreventsLoadingTheApprovedPage() {
        val host = Host().apply { failAt = "subclass" }
        assertFailure(host)
        assertEquals(order.dropLast(1),host.events)
        assertEquals(1,host.attached.size)
        assertTrue(host.loaded.isEmpty())
    }

    private fun assertFailure(host: Host) {
        try {
            host.assemble()
            fail("assembly must not add a fallback after failure")
        } catch (got: IllegalStateException) {
            assertSame(host.failure,got)
        }
    }
}
