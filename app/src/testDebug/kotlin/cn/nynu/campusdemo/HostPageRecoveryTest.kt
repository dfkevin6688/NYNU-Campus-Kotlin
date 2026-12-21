package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test

class HostPageRecoveryTest {
    @Test fun invalidationComesBeforeReadingTheActiveHintAndDisposingTheOldPage() {
        val state = HostPageRecovery()
        val events = mutableListOf<String>()
        state.noteInterrupted("earlier")
        state.begin(Runnable {
            assertTrue(state.isRestoring())
            events += "invalidate"
        }, Supplier {
            assertEquals(listOf("invalidate"), events)
            events += "snapshot"
            "active"
        }, Runnable { events += "dispose" })
        assertEquals(listOf("invalidate", "snapshot", "dispose"), events)
        assertEquals("active", state.consumePageReady())
        assertFalse(state.isRestoring())
        assertNull(state.consumePageReady())
    }

    @Test fun aSharedRendererHintSurvivesNoActiveReaderAndEmptyHintIsStillARecovery() {
        val state = HostPageRecovery()
        state.noteInterrupted("prior")
        state.clearInterruptedIfMatching("unrelated")
        state.begin(Runnable {}, Supplier { null }, Runnable {})
        assertEquals("prior", state.consumePageReady())
        state.begin(Runnable {}, Supplier { null }, Runnable {})
        assertEquals("", state.consumePageReady())
        assertNull(state.consumePageReady())
        state.noteInterrupted("clear me")
        state.clearInterruptedIfMatching("clear me")
        state.begin(Runnable {}, Supplier { null }, Runnable {})
        assertEquals("", state.consumePageReady())
    }

    @Test fun delayedWorkForADestroyedOrReplacedHostHasNoSideEffects() {
        val state = HostPageRecovery()
        state.begin(Runnable {}, Supplier { null }, Runnable {})
        state.afterPostedExit(
            BooleanSupplier { false }, Runnable { fail("must not release other reads") },
            LongSupplier { error("must not read clock") }, Runnable { fail("must not reopen") },
            Consumer { fail("must not display retry") },
        )
        assertTrue(state.isRestoring())
    }

    @Test fun postedRecoveryReleasesBeforeOpeningAndUsesExistingCooldownBoundary() {
        val state = HostPageRecovery()
        val events = mutableListOf<String>()
        fun recovery(now: Long) = state.afterPostedExit(
            BooleanSupplier { events += "guard"; true }, Runnable { events += "release" },
            LongSupplier { events += "clock"; now }, Runnable { events += "open" }, Consumer { events += "manual" },
        )
        recovery(20_000)
        assertEquals(listOf("guard","release","clock","open"),events)
        events.clear()
        recovery(29_999)
        assertEquals(listOf("guard","release","clock","manual"),events)
        events.clear()
        recovery(30_000)
        assertEquals(listOf("guard","release","clock","open"),events)
    }

    @Test fun manualReopenSamplesClockAtClickAndBeginsAFullNewCooldown() {
        val state = HostPageRecovery()
        var now = 50_000L
        var reopen = 0
        var button: Runnable? = null
        fun recovery() = state.afterPostedExit(
            BooleanSupplier { true }, Runnable {}, LongSupplier { now }, Runnable { reopen++ }, Consumer { button = it },
        )
        recovery()
        assertEquals(1,reopen)
        now = 50_200
        recovery()
        assertEquals(1,reopen)
        now = 75_000
        button!!.run()
        assertEquals(2,reopen)
        button = null
        now = 84_999
        recovery()
        assertNotNull(button)
        assertEquals(2,reopen)
        now = 85_000
        recovery()
        assertEquals(3,reopen)
    }
}
