package cn.nynu.campusdemo

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.LibraryRenewAttempt

class LibraryRenewAttemptTest {
    @Test fun completionOrUncertaintyCannotRearmAnAttempt() {
        val old = LibraryRenewAttempt()
        assertTrue(old.asBoolean)
        repeat(5) { assertFalse(old.asBoolean) }
        assertTrue(LibraryRenewAttempt().asBoolean)
        assertFalse(old.asBoolean)
    }

    @Test fun concurrentOldCallbacksCanOnlyStartOneAttempt() {
        val gate = LibraryRenewAttempt()
        val start = CountDownLatch(1)
        val threads = Executors.newFixedThreadPool(4)
        try {
            val calls = List(20) { threads.submit<Boolean> { start.await(); gate.asBoolean } }
            start.countDown()
            assertEquals(1, calls.count { it.get(5, TimeUnit.SECONDS) })
        } finally { threads.shutdownNow() }
    }
}
