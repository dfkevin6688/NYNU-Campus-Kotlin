package cn.nynu.campusdemo

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import cn.nynu.campusdemo.feature.cats.CatCacheLimits
import cn.nynu.campusdemo.feature.cats.CatCachePruner
import cn.nynu.campusdemo.feature.cats.CatThumbnailFiles
import cn.nynu.campusdemo.feature.cats.catThumbnailDigest

class CatThumbnailCachePolicyTest {
    @get:Rule val temporary = TemporaryFolder()
    private val base = "https://media.invalid/campus"
    private fun photo(n: Int) = base + "/media/view/photo-" + n + ".webp"

    private fun webp(length: Int = 64): ByteArray = ByteArray(length).apply {
        "RIFF".toByteArray().copyInto(this)
        for (i in 0..3) this[4 + i] = ((length - 8) ushr (8 * i)).toByte()
        "WEBP".toByteArray().copyInto(this, 8)
    }

    private fun writeWebp(directory: File, name: String, length: Int, time: Long): File =
        File(directory, name).also { it.writeBytes(webp(length)); it.setLastModified(time) }

    private fun key(url: String) = catThumbnailDigest(url)

    @Test fun planEvictsCorruptFirstThenLeastRecentlyUsedUntilTargetsMet() {
        val entries = listOf(
            CatCachePruner.Entry("corrupt.webp", 40, 999, valid = false),
            CatCachePruner.Entry("zero.webp", 0, 5, valid = true),
            CatCachePruner.Entry("a.webp", 100, 10, valid = true),
            CatCachePruner.Entry("b.webp", 100, 20, valid = true),
            CatCachePruner.Entry("c.webp", 100, 30, valid = true),
            CatCachePruner.Entry("d.webp", 100, 40, valid = true),
            CatCachePruner.Entry("e.webp", 100, 50, valid = true),
        )
        val limits = CatCacheLimits(maxBytes = 350, targetBytes = 200, maxFiles = 10, targetFiles = 8)
        assertEquals(setOf("corrupt.webp", "zero.webp", "a.webp", "b.webp", "c.webp"),
            CatCachePruner.plan(entries, limits).toSet())
        val wide = CatCacheLimits(maxBytes = 10_000, targetBytes = 8_000, maxFiles = 100, targetFiles = 80)
        assertEquals(setOf("corrupt.webp", "zero.webp"), CatCachePruner.plan(entries, wide).toSet())
    }

    @Test fun planHonoursFileCountLimitAndNeverSelectsInUseEntries() {
        val entries = (0 until 6).map { i ->
            CatCachePruner.Entry("f$i.webp", 10, i.toLong(), valid = true, inUse = i == 0)
        } + CatCachePruner.Entry("locked.webp", 10, 0, valid = false, inUse = true)
        val limits = CatCacheLimits(maxBytes = 10_000, targetBytes = 8_000, maxFiles = 4, targetFiles = 3)
        val removed = CatCachePruner.plan(entries, limits)
        assertFalse("f0.webp" in removed)
        assertFalse("locked.webp" in removed)
        assertTrue(removed.isNotEmpty())
        val kept = entries.filter { it.valid && !it.inUse && it.name !in removed }
        assertTrue(kept.size <= limits.evictTargetFiles)
        val allLocked = entries.map { it.copy(inUse = true) }
        assertEquals(emptyList<String>(), CatCachePruner.plan(allLocked, limits))
    }

    @Test fun inUseEntriesStillCountTowardsCapacityLimits() {
        val entries = listOf(
            CatCachePruner.Entry("locked1.webp", 100, 1, valid = true, inUse = true),
            CatCachePruner.Entry("locked2.webp", 100, 2, valid = true, inUse = true),
            CatCachePruner.Entry("free.webp", 100, 3, valid = true),
        )
        val byteLimits = CatCacheLimits(maxBytes = 250, targetBytes = 150, maxFiles = 10, targetFiles = 8)
        // Total is 300 > 250: the only evictable entry must go, even though the locked ones
        // remain over the target until they finish being used.
        assertEquals(listOf("free.webp"), CatCachePruner.plan(entries, byteLimits))
        val countLimits = CatCacheLimits(maxBytes = 10_000, targetBytes = 8_000, maxFiles = 2, targetFiles = 2)
        assertEquals(listOf("free.webp"), CatCachePruner.plan(entries, countLimits))
        val roomy = CatCacheLimits(maxBytes = 300, targetBytes = 200, maxFiles = 3, targetFiles = 2)
        assertEquals(emptyList<String>(), CatCachePruner.plan(entries, roomy))
    }

    @Test fun pruneRemovesCorruptZeroByteAndStaleTempButKeepsUnknownFiles() {
        val directory = temporary.newFolder()
        val now = 10_000_000_000L
        val files = CatThumbnailFiles(directory, clock = { now })
        val good = writeWebp(directory, "a".repeat(64) + ".webp", 64, now - 1_000)
        val corrupt = File(directory, "b".repeat(64) + ".webp").also { it.writeBytes(ByteArray(20)) }
        val zero = File(directory, "c".repeat(64) + ".webp").also { it.writeBytes(ByteArray(0)) }
        val staleTemp = File(directory, "thumb-old.part").also {
            it.writeBytes(ByteArray(8)); it.setLastModified(now - 60 * 60 * 1000L)
        }
        val freshTemp = File(directory, "thumb-new.part").also {
            it.writeBytes(ByteArray(8)); it.setLastModified(now - 1_000)
        }
        val foreign = File(directory, "notes.txt").also { it.writeBytes("keep me".toByteArray()) }
        val userPhoto = File(directory, "user-photo.jpg").also { it.writeBytes(ByteArray(32)) }

        val result = files.prune()

        assertTrue(good.isFile)
        assertFalse(corrupt.exists())
        assertFalse(zero.exists())
        assertFalse(staleTemp.exists())
        assertTrue(freshTemp.isFile)
        assertTrue(foreign.isFile)
        assertTrue(userPhoto.isFile)
        assertEquals(2, result.deleted)
        assertEquals(1, result.tempDeleted)
        assertEquals(2, result.unknownFiles)
        assertEquals(64L, result.remainingBytes)
    }

    @Test fun pruneEnforcesByteAndFileCountLimitsAndKeepsMostRecent() {
        val directory = temporary.newFolder()
        val now = 10_000_000_000L
        val limits = CatCacheLimits(maxBytes = 300, targetBytes = 150, maxFiles = 4, targetFiles = 3)
        val files = CatThumbnailFiles(directory, limits, clock = { now })
        val names = (0 until 6).map { i ->
            val name = "%064x.webp".format(i + 1)
            writeWebp(directory, name, 50, now - 10_000 + i * 100)
            name
        }
        assertTrue(files.available(File(directory, names.last())))
        val result = files.prune()
        assertFalse(File(directory, names[0]).exists())
        assertFalse(File(directory, names[1]).exists())
        assertFalse(File(directory, names[2]).exists())
        assertTrue(File(directory, names[3]).exists())
        assertTrue(File(directory, names[4]).exists())
        assertTrue(File(directory, names[5]).exists())
        assertEquals(3, result.deleted)
        assertEquals(150L, result.remainingBytes)
        assertEquals(0, files.prune().deleted)
    }

    @Test fun cacheHitRefreshesAccessTimeAndChangesEvictionOrder() = runTest {
        val directory = temporary.newFolder()
        var now = 10_000_000_000L
        val limits = CatCacheLimits(maxBytes = 250, targetBytes = 200, maxFiles = 10, targetFiles = 8)
        val files = CatThumbnailFiles(directory, limits, clock = { now })
        val oldest = key(photo(1))
        val middle = key(photo(2))
        writeWebp(directory, "$oldest.webp", 100, now - 1_000_000)
        writeWebp(directory, "$middle.webp", 100, now - 500_000)
        assertTrue(files.store(photo(1)) { error("must not download on cache hit") })
        assertTrue(File(directory, "$oldest.webp").lastModified() > File(directory, "$middle.webp").lastModified())
        now += 1_000_000
        val newest = writeWebp(directory, key(photo(3)) + ".webp", 90, now)
        val result = files.prune()
        assertEquals(1, result.deleted)
        assertTrue(File(directory, "$oldest.webp").isFile)
        assertFalse(File(directory, "$middle.webp").exists())
        assertTrue(newest.isFile)
    }

    @Test fun corruptDestinationIsReplacedOnlyAfterCompleteValidWrite() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        val destination = File(directory, key(photo(1)) + ".webp")
        destination.writeBytes(ByteArray(20))
        val body = webp(80)
        assertTrue(files.store(photo(1)) { read -> body.inputStream().use(read); true })
        assertTrue(destination.readBytes().contentEquals(body))
        assertEquals(listOf("${key(photo(1))}.webp"), directory.list()!!.toList())
        // A truncated reply must never replace the good file nor leave temporary files behind.
        val good = destination.readBytes()
        assertTrue(files.store(photo(2)) { read -> webp(20).copyOf(19).inputStream().use(read); true }.not())
        assertEquals(listOf("${key(photo(1))}.webp"), directory.list()!!.toList())
        assertTrue(destination.readBytes().contentEquals(good))
    }

    @Test fun inFlightWriteIsSkippedByConcurrentPruneAndStillCompletes() = runTest {
        val directory = temporary.newFolder()
        val now = 10_000_000_000L
        val limits = CatCacheLimits(maxBytes = 170, targetBytes = 100, maxFiles = 10, targetFiles = 8)
        val files = CatThumbnailFiles(directory, limits, clock = { now })
        val target = key(photo(1))
        val corrupt = File(directory, "$target.webp").also { it.writeBytes(ByteArray(20)); it.setLastModified(now - 9_000) }
        val oldA = writeWebp(directory, key(photo(2)) + ".webp", 100, now - 5_000)
        val oldB = writeWebp(directory, key(photo(3)) + ".webp", 100, now - 4_000)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val body = webp(64)
        val job = async {
            files.store(photo(1)) { read ->
                started.complete(Unit)
                release.await()
                body.inputStream().use(read)
                true
            }
        }
        started.await()
        val prune = files.prune()
        assertEquals(1, prune.skippedInUse)
        assertTrue("in-flight destination must survive prune", corrupt.isFile)
        assertEquals(1, prune.deleted)
        assertFalse(oldA.exists())
        assertTrue(oldB.isFile)
        release.complete(Unit)
        assertTrue(job.await())
        assertTrue(corrupt.readBytes().contentEquals(body))
        assertEquals(0, files.prune().deleted)
    }

    @Test fun failedDownloadRemovesTempAndKeepsExistingFilesUntouched() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        val existing = key(photo(1))
        val other = key(photo(2))
        val corrupt = File(directory, "$existing.webp").also { it.writeBytes(ByteArray(20)) }
        val good = writeWebp(directory, "$other.webp", 64, 10_000_000_000L)
        var failed = false
        try {
            files.store(photo(1)) { read ->
                read(webp(32).inputStream())
                throw IOException("connection reset")
            }
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(setOf("$existing.webp", "$other.webp"), directory.list()!!.toSet())
        assertTrue(corrupt.isFile)
        assertTrue(good.isFile)
        val body = webp(72)
        assertTrue(files.store(photo(1)) { read -> body.inputStream().use(read); true })
        assertTrue(corrupt.readBytes().contentEquals(body))
        assertEquals(setOf("$existing.webp", "$other.webp"), directory.list()!!.toSet())
    }

    @Test fun zeroByteAndTruncatedFilesAreRejectedByValidation() {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        assertFalse(files.available(File(directory, "missing.webp")))
        assertFalse(files.available(File(directory, "zero.webp").also { it.writeBytes(ByteArray(0)) }))
        assertFalse(files.available(File(directory, "truncated.webp").also { it.writeBytes(webp(40).copyOf(20)) }))
        assertTrue(files.available(File(directory, "ok.webp").also { it.writeBytes(webp(40)) }))
    }
}
