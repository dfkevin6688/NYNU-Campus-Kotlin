package cn.nynu.campusdemo

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.common.ExitFence

class WidgetPrivacyGateTest {
    @Test fun journaledRestartOrInabilityToReadMarkerMasksCachedSnapshot() {
        val restarted = ExitFence()
        assertEquals("hidden", restarted.publishWidgetView({ true }) { if (it) "cached" else "hidden" })
        assertEquals("hidden", restarted.publishWidgetView({ error("synthetic disk failure") }) { if (it) "cached" else "hidden" })
        assertEquals("cached", restarted.publishWidgetView({ false }) { if (it) "cached" else "hidden" })
    }

    @Test fun activeAndFailedExitKeepSnapshotMaskedUntilSuccessfulCleanup() {
        val fence = ExitFence()
        val first = fence.begin()!!
        assertFalse(fence.publishWidgetView({ error("already blocked") }) { it })
        fence.finish(first, false)
        assertFalse(fence.publishWidgetView({ false }) { it })
        val retry = fence.begin()!!
        fence.finish(retry, true)
        assertFalse(fence.publishWidgetView({ true }) { it })
        assertTrue(fence.publishWidgetView({ false }) { it })
    }

    @Test fun publicationCannotRaceThroughTheCloseBarrier() {
        val fence = ExitFence()
        val workers = Executors.newFixedThreadPool(2)
        val enteringRender = CountDownLatch(1)
        val canPublish = CountDownLatch(1)
        val attemptingClose = CountDownLatch(1)
        try {
            val existing = workers.submit(Callable {
                fence.publishWidgetView({ false }) { allowed ->
                    enteringRender.countDown()
                    check(canPublish.await(5, SECONDS))
                    if (allowed) "already publishing" else "hidden"
                }
            })
            assertTrue(enteringRender.await(5, SECONDS))
            val close = workers.submit(Callable {
                attemptingClose.countDown()
                checkNotNull(fence.begin())
                fence.publishWidgetView({ false }) { allowed -> if (allowed) "cached" else "hidden" }
            })
            assertTrue(attemptingClose.await(5, SECONDS))
            assertFalse(close.isDone)
            canPublish.countDown()
            assertEquals("already publishing", existing.get(5, SECONDS))
            assertEquals("hidden", close.get(5, SECONDS))
        } finally {
            canPublish.countDown()
            workers.shutdownNow()
        }
    }
}
