package cn.nynu.campusdemo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.NativeServiceReadBacklog
import cn.nynu.campusdemo.common.ownsLibraryReadPrincipal

class NativeReadOwnershipTest {
    @Test fun libraryReadRejectsForeignOrMissingSavedPrincipalWithoutChangingEither() {
        assertTrue(ownsLibraryReadPrincipal("A1234", "a1234"))
        assertFalse(ownsLibraryReadPrincipal("A1234", "B1234"))
        assertFalse(ownsLibraryReadPrincipal("A1234", null))
        assertFalse(ownsLibraryReadPrincipal("A1234", " A1234 "))
        assertFalse(ownsLibraryReadPrincipal("", "A1234"))
    }

    @Test fun sameAccountCannotKeepOldRendererQueueAlive() {
        val old = Any()
        val new = Any()
        val renderer = AtomicReference(old)
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val stale = AtomicInteger()
        val unexpected = Runnable { stale.incrementAndGet() }
        NativeServiceReadBacklog(1, 2).use { queue ->
            try {
                queue.submit({ true }, Runnable { running.countDown(); release.await(3, TimeUnit.SECONDS) }, unexpected)
                assertTrue(running.await(3, TimeUnit.SECONDS))
                queue.submit({ renderer.get() === old }, unexpected, unexpected)
                renderer.set(new)
                queue.submit({ renderer.get() === new }, Runnable { done.countDown() }, unexpected)
            } finally {
                release.countDown()
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertEquals(0, stale.get())
        }
    }
}
