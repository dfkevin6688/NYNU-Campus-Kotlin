package cn.nynu.campusdemo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.ThumbnailSignals

@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailSignalsTest {
    @Test fun concurrentPublishDuringInitialReadIsNotLost() = runTest {
        val signals = ThumbnailSignals()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val view = async {
            signals.await("a") {
                if (++reads == 1) {
                    entered.complete(Unit)
                    release.await()
                    null
                } else "image"
            }
        }
        entered.await()
        signals.published("a")
        release.complete(Unit)
        assertEquals("image", view.await())
        assertEquals(2, reads)
        assertEquals(0, signals.observing("a"))
    }

    @Test fun onlyMatchingViewsRefreshAndCancellationReleasesListener() = runTest {
        val signals = ThumbnailSignals()
        var ready = false
        var total = 0
        var other = 0
        val a1 = async { signals.await("a") { total++; if (ready) "bitmap" else null } }
        val a2 = async { signals.await("a") { total++; if (ready) "bitmap" else null } }
        val b = async { signals.await<String>("b") { other++; null } }
        runCurrent()
        assertEquals(2, total)
        assertEquals(1, other)
        assertEquals(2, signals.observing("a"))
        a2.cancelAndJoin()
        assertEquals(1, signals.observing("a"))
        ready = true
        signals.published("a")
        assertEquals("bitmap", a1.await())
        assertEquals(3, total)
        assertEquals(1, other)
        assertEquals(0, signals.observing("a"))
        b.cancelAndJoin()
        assertEquals(0, signals.observing("b"))
    }
}
