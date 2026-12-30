package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import cn.nynu.campusdemo.LegacyCatCache

class HostLegacyCatFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cacheHitUsesExistingNameAndDoesNotDownloadOrCreateADirectoryForMiss() {
        val dir = File(tmp.root, "images")
        val worker = QueuedWorker()
        val cache = HostLegacyCatFiles({ dir }, { worker })
        assertEquals("", cache.cachedPath("missing", "cache:"))
        assertFalse(dir.exists())
        assertTrue(dir.mkdir())
        val name = LegacyCatCache.fileName("cover-A")
        File(dir, name).writeBytes(byteArrayOf(3, 4))
        cache.prefetch(listOf("cover-A")) { _, _ -> error("already present") }
        worker.runNext()
        assertEquals("cache:$name", cache.cachedPath("cover-A", "cache:"))
        assertArrayEquals(byteArrayOf(3, 4), cache.openCached(name)!!.use { it.readBytes() })
        assertNull(cache.openCached("missing.webp"))
    }

    @Test fun oversizedAndEmptyResponsesLeaveNoPartialFileAndDoNotBlockLaterItems() {
        val dir = tmp.newFolder("images")
        val worker = QueuedWorker()
        val cache = HostLegacyCatFiles({ dir }, { worker })
        val items = mutableListOf<String>()
        cache.prefetch(listOf("big", "empty", "good")) { key, sink ->
            items += key
            val contents = when (key) {
                "big" -> ByteArray(4_000_001)
                "empty" -> ByteArray(0)
                else -> byteArrayOf(5)
            }
            sink.accept(ByteArrayInputStream(contents))
        }
        worker.runNext()
        assertEquals(listOf("big", "empty", "good"), items)
        assertEquals(listOf(LegacyCatCache.fileName("good")), dir.list()!!.toList())
    }

    @Test fun downloadOrInputFailureDoesNotSetCacheOrLeaveParts() {
        val dir = tmp.newFolder("images")
        val worker = QueuedWorker()
        val cache = HostLegacyCatFiles({ dir }, { worker })
        cache.prefetch(listOf("missing", "truncated")) { source, sink ->
            if (source == "missing") throw IOException("source unavailable")
            sink.accept(object : java.io.InputStream() {
                override fun read() = throw IOException("synthetic truncated body")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    b[off] = 5
                    return if (first) { first = false; 1 } else throw IOException("synthetic truncated body")
                }
                var first = true
            })
        }
        worker.runNext()
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test fun oneWorkerStartsLazilyAndShutdownPreventsLatePublicationOrNewScheduling() {
        val dir = tmp.newFolder("images")
        val worker = QueuedWorker()
        var created = 0
        val cache = HostLegacyCatFiles({ dir }, { created++; worker })
        cache.prefetch(emptyList()) { _, _ -> error("empty") }
        assertEquals(0, created)
        cache.prefetch(listOf("late")) { _, sink ->
            assertSame(worker, cache.workerForShutdown())
            sink.accept(ByteArrayInputStream(byteArrayOf(7)))
        }
        cache.prefetch(listOf("queued")) { _, _ -> error("not after shutdown") }
        worker.runNext()
        worker.runNext()
        cache.prefetch(listOf("new")) { _, _ -> error("can't reopen") }
        assertEquals(1, created)
        assertTrue(dir.list()!!.isEmpty())
        assertTrue(worker.queued.isEmpty())
    }

    @Test fun concurrentCompletesPublishOnlyOneWholeCoverAndRemoveBothParts() {
        val dir = tmp.newFolder("images")
        val pool = Executors.newFixedThreadPool(2)
        val cache = HostLegacyCatFiles({ dir }, { pool })
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val allDone = CountDownLatch(2)
        try {
            for (value in listOf(3, 6)) {
                cache.prefetch(listOf("same")) { _, sink ->
                    ready.countDown()
                    check(go.await(5, TimeUnit.SECONDS))
                    try {
                        sink.accept(ByteArrayInputStream(ByteArray(24_000) { value.toByte() }))
                    } finally {
                        allDone.countDown()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            assertEquals("", cache.cachedPath("same", "cache:"))
            go.countDown()
            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            val name = LegacyCatCache.fileName("same")
            assertEquals(listOf(name), dir.list()!!.toList())
            val result = cache.openCached(name)!!.use { it.readBytes() }
            assertEquals(24_000, result.size)
            assertTrue(result[0] in listOf(3.toByte(), 6.toByte()))
            assertTrue(result.all { it == result[0] })
        } finally {
            go.countDown()
            cache.workerForShutdown()?.shutdownNow()
            pool.shutdownNow()
        }
    }

    private class QueuedWorker : AbstractExecutorService() {
        val queued = ArrayDeque<Runnable>()
        private var closed = false
        fun runNext() = queued.removeFirst().run()
        override fun execute(command: Runnable) { queued.addLast(command) }
        override fun shutdown() { closed = true }
        override fun shutdownNow(): MutableList<Runnable> {
            closed = true
            return queued.toMutableList().also { queued.clear() }
        }
        override fun isShutdown() = closed
        override fun isTerminated() = closed && queued.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }
}
