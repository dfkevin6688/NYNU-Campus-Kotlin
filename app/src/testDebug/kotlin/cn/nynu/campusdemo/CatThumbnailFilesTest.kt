package cn.nynu.campusdemo

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import cn.nynu.campusdemo.feature.cats.CatThumbnailFiles
import cn.nynu.campusdemo.feature.cats.CatThumbnailPolicy
import cn.nynu.campusdemo.feature.cats.ThumbnailAdmission

class CatThumbnailFilesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val base = "https://media.invalid/campus"
    private val photo = "$base/media/view/photo-01.webp"

    // A synthetic container header, not a real animal photo or decoder fixture.
    private fun webp(length: Int = 20): ByteArray = ByteArray(length).apply {
        "RIFF".toByteArray().copyInto(this)
        for (i in 0..3) this[4 + i] = ((length - 8) ushr (8 * i)).toByte()
        "WEBP".toByteArray().copyInto(this, 8)
    }

    @Test fun queueAcknowledgesOnlyPendingAndActuallyOfferedKeys() {
        val buffer = kotlinx.coroutines.channels.Channel<String>(1)
        val cache = ThumbnailAdmission()
        fun admit(vararg urls: String) = cache.admit(urls.toList()) { buffer.trySend(it).isSuccess }
        assertEquals(listOf("a"), admit("a", "a", "b"))
        assertEquals(listOf("a"), admit("a", "b"))
        assertEquals("a", buffer.tryReceive().getOrNull())
        cache.complete("a")
        assertEquals(listOf("b"), admit("b", "a"))
        assertEquals("b", buffer.tryReceive().getOrNull())
        cache.complete("b")
        assertEquals(listOf("a"), admit("a"))
        buffer.cancel()
        cache.complete("a")
        assertEquals(emptyList<String>(), admit("a", "b"))
    }

    @Test fun policyOnlyAcceptsConfiguredPublicLayoutsAndDeduplicates() {
        val cover = "$base/media/covers/cover.webp"
        val list = JSONArray(listOf(photo, cover, photo, "$base/media/original/photo.webp",
            "https://other.invalid/campus/media/view/photo-01.webp", "$photo?token=opaque", "$photo#view",
            "http://media.invalid/campus/media/view/photo-01.webp", "$base/media/view/nesting/photo.webp",
            "$base/media/view/photo%2Ewebp", "$base/mediaevil/view/photo.webp", objectRow()))
        assertEquals(listOf(photo, cover), CatThumbnailPolicy(base).urls(list.toString()))
        assertTrue(CatThumbnailPolicy("http://media.invalid/campus").urls(list.toString()).isEmpty())
        assertTrue(CatThumbnailPolicy(base).urls("invalid").isEmpty())
    }

    @Test fun canonicalDigestMatchesJavaFileKeyAndExistingCacheAvoidsDuplicateDownloads() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        val body = webp()
        assertTrue(files.store(photo) { read -> body.inputStream().use(read); true })
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(photo.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        assertArrayEquals(body, directory.listFiles()!!.single { it.name == "$digest.webp" }.readBytes())
        assertTrue(files.store(photo) { error("network not needed") })
    }

    @Test fun concurrentRequestsForOneFileShareOneCompleteWrite() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val body = webp()
        val first = async { files.store(photo) { read ->
            started.complete(Unit)
            release.await()
            body.inputStream().use(read)
            true
        } }
        started.await()
        val second = async { files.store(photo) { error("duplicate fetch") } }
        release.complete(Unit)
        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test fun cancellationWhileWaitingForBytesCannotPublish() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        val downloaded = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val work = launch {
            files.store(photo) { read ->
                withContext(NonCancellable) {
                    webp().inputStream().use(read)
                    downloaded.complete(Unit)
                    release.await()
                    true
                }
            }
        }
        downloaded.await()
        work.cancel()
        release.complete(Unit)
        work.join()
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun invalidOrOversizedWritesAreNeverInstalledAndLeaveNoTemp() = runTest {
        val directory = temporary.newFolder()
        val files = CatThumbnailFiles(directory)
        for (bytes in listOf(ByteArray(20), webp().copyOf(19))) {
            assertFalse(files.store(photo) { read -> bytes.inputStream().use(read); true })
        }
        val over = ByteArray(CatThumbnailFiles.MAX_BYTES.toInt() + 1)
        var failed = false
        try { files.store(photo) { read -> over.inputStream().use(read); true } }
        catch (_: IOException) { failed = true }
        assertTrue(failed)
        assertTrue(directory.listFiles()!!.isEmpty())
        val body = webp()
        assertTrue(files.store(photo) { read -> body.inputStream().use(read); true })
    }

    private fun objectRow() = org.json.JSONObject().put("not", "a URL")
}
