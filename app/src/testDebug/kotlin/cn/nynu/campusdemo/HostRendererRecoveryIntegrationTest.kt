package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class HostRendererRecoveryIntegrationTest {
    @Test fun rendererRefreshDoesNotActOnAnObsoleteScreen() {
        val recovery = HostPageRecovery()
        val unreachable = Runnable { error("unexpected action") }
        recovery.rendererExited({ false }, unreachable, { error("pending kind") }, unreachable, unreachable,
            { error("posted stale screen") }, { error("reopen") }, unreachable, { error("read clock") },
            unreachable, { error("retry") })
        assertFalse(recovery.isRestoring())
    }

    @Test fun recognizedRendererExitDisposesThenPostsAndOnlyTheTurnCanReopen() {
        val actions = mutableListOf<String>()
        var queued: Runnable? = null
        val recovery = HostPageRecovery()
        recovery.rendererExited({ true }, { actions += "invalidate" }, { actions += "inspect"; "test-read" },
            { actions += "dispose" }, { actions += "record" }, { actions += "post"; queued = it },
            { actions += "can reopen"; true }, { actions += "release old read" },
            { actions += "clock"; 100L }, { actions += "reopen" }, { error("first exit cannot retry") })
        assertEquals(listOf("invalidate", "inspect", "dispose", "record", "post"), actions)
        queued!!.run()
        assertEquals(listOf("can reopen", "release old read", "clock", "reopen"), actions.takeLast(4))
        assertEquals("test-read", recovery.consumePageReady())
        assertNull(recovery.consumePageReady())
    }

    @Test fun deferredWorkDoesNotReleaseOrReopenAfterHostLifecycleInvalidatesIt() {
        val recovery = HostPageRecovery()
        var active = true
        var queued: Runnable? = null
        recovery.rendererExited({ true }, {}, { null }, {}, {}, { queued = it }, { active },
            { error("release after host exit") }, { error("read date after host exit") },
            { error("reopen after host exit") }, { error("retry after host exit") })
        active = false
        queued!!.run()
    }

    @Test fun pageReadIsClearedBeforeReleaseYetTrajectoryAlwaysClosesFirst() {
        val recovery = HostPageRecovery()
        val calls = mutableListOf<String>()
        var source: String? = "active"
        fun release() {
            recovery.releasePageReads({ calls += "trajectory" }, { source }, {
                assertNull(it); source = it; calls += "clear"
            }, {
                assertNull(source)
                calls += "release $it"
                release()
            })
        }
        release()
        assertEquals(listOf("trajectory", "clear", "release active", "trajectory"), calls)
    }

    @Test fun olderSiblingEventCannotNotifyAfterTheActiveReadIsCleared() {
        val state = HostPageRecovery()
        var ownsRead = true
        val posted = mutableListOf<Pair<Runnable, Long>>()
        val calls = mutableListOf<String>()
        repeat(2) {
            state.siblingRendererExited({ ownsRead }, "fixture", false,
                { calls += "terminal"; ownsRead = false }, { ownsRead },
                { callback, delay -> calls += "posted"; posted += callback to delay })
        }
        assertEquals(listOf("terminal", "posted"), calls)
        assertEquals(600L, posted.single().second)
        posted.single().first.run()
        state.begin({}, { null }, {})
        assertEquals("", state.consumePageReady())
    }

    @Test fun sharedMainExitKeepsTheAuxiliaryHintEvenWhenItsDelayFires() {
        val state = HostPageRecovery()
        val posts = mutableListOf<Runnable>()
        state.siblingRendererExited({ true }, "reader", false, {}, { error("restoring host skips reader") },
            { callback, _ -> posts += callback })
        state.begin({}, { null }, {})
        posts.single().run()
        assertEquals("reader", state.consumePageReady())
        // A repeated finish cannot make this completion actionable again.
        assertNull(state.consumePageReady())
    }

    @Test fun delayedAuxiliaryExitDoesNotClearAReplacementReadsHint() {
        val state = HostPageRecovery()
        val posts = mutableListOf<Runnable>()
        var replacementActive = false
        state.siblingRendererExited({ true }, "old", false, {}, { replacementActive },
            { callback, _ -> posts += callback })
        replacementActive = true
        posts.single().run()
        state.begin({}, { null }, {})
        assertEquals("old", state.consumePageReady())

        state.siblingRendererExited({ true }, "old", false, {}, { false },
            { callback, _ -> posts += callback })
        state.noteInterrupted("replacement")
        posts.last().run()
        state.begin({}, { null }, {})
        assertEquals("replacement", state.consumePageReady())
    }

    @Test fun ownerThatPreservesItsHintReportsFailureWithoutSchedulingASecondDecision() {
        val state = HostPageRecovery()
        var failures = 0
        state.siblingRendererExited({ true }, "retained fixture", true,
            { failures++ }, { error("no deferred check") }, { _, _ -> error("no deferred cleanup") })
        assertEquals(1, failures)
        state.begin({}, { null }, {})
        assertEquals("retained fixture", state.consumePageReady())
    }

    @Test fun failureInDisposePreservesExceptionAndNeverQueuesAnOldScreen() {
        val recovery = HostPageRecovery()
        val failure = IllegalStateException("synthetic destroy failure")
        val thrown = assertThrows(IllegalStateException::class.java) {
            recovery.rendererExited({ true }, {}, { null }, { throw failure }, { error("logged after failure") },
                { error("queued after failure") }, { true }, {}, { 0L }, {}, {})
        }
        assertSame(failure, thrown)
    }
}
