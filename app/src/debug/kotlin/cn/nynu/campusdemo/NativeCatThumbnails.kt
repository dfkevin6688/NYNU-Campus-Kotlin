package cn.nynu.campusdemo

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/** Only the configured unauthenticated public media origin and the existing thumbnail layout. */
internal class CatThumbnailPolicy(base: String) {
    private val origin = runCatching { URI(base.trimEnd('/') + "/media/") }.getOrNull()?.takeIf {
        it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
            it.rawQuery == null && it.rawFragment == null
    }
    private val allowed = Regex("""(?:view|covers)/[\w.-]+\.webp""")

    fun urls(json: String): List<String> {
        if (json.length > 512_000 || origin == null) return emptyList()
        val rows = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val keys = LinkedHashSet<String>()
        for (i in 0 until minOf(rows.length(), 400)) {
            val value = rows.opt(i) as? String ?: continue
            if (value.length > 1024) continue
            val uri = runCatching { URI(value) }.getOrNull() ?: continue
            val path = uri.rawPath.orEmpty()
            if (uri.scheme != origin.scheme || uri.rawAuthority != origin.rawAuthority ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                !path.startsWith(origin.rawPath) || !allowed.matches(path.removePrefix(origin.rawPath))) continue
            keys.add(value)
        }
        return keys.toList()
    }
}

internal fun catThumbnailDigest(url: String): String = MessageDigest.getInstance("SHA-256")
    .digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal class CatThumbnailFiles(private val directory: File) {
    suspend fun store(publicUrl: String, load: suspend ((InputStream) -> Unit) -> Boolean): Boolean {
        val key = catThumbnailDigest(publicUrl)
        return locks[(key.take(2).toInt(16) % locks.size)].withLock {
            val destination = File(directory, "$key.webp")
            if (available(destination)) return@withLock true
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return@withLock false
            val temp = File.createTempFile("thumb-", ".part", directory)
            try {
                val context = currentCoroutineContext()
                val complete = load { source ->
                    FileOutputStream(temp).use { target ->
                        val buffer = ByteArray(16_384)
                        var total = 0L
                        while (true) {
                            context.ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_BYTES) throw IOException("Thumbnail is too large")
                            target.write(buffer, 0, count)
                        }
                    }
                }
                context.ensureActive()
                if (!complete || !available(temp)) return@withLock false
                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            } finally {
                // Temporary files always belong to this writer.
                temp.delete()
            }
        }
    }

    private fun available(file: File): Boolean {
        val length = file.length()
        if (length !in 12..MAX_BYTES) return false
        val header = try {
            file.inputStream().buffered().use { stream -> ByteArray(12).also { bytes ->
                java.io.DataInputStream(stream).readFully(bytes)
            } }
        } catch (_: IOException) { return false }
        val size = (0..3).sumOf { i -> ((header[4 + i].toInt() and 0xff).toLong() shl (8 * i)) }
        return String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(header, 8, 4, Charsets.US_ASCII) == "WEBP" && size + 8 == length
    }

    companion object {
        const val MAX_BYTES = 4_000_000L
        private val locks = Array(32) { Mutex() }
    }
}

/** A pending key is visible to other callers only after its bounded offer succeeded. */
internal class ThumbnailAdmission {
    private val pending = HashSet<String>()

    @Synchronized fun admit(urls: List<String>, offer: (String) -> Boolean): List<String> =
        urls.distinct().filter { url ->
            if (url in pending) true
            else if (!pending.add(url)) false
            else if (offer(url)) true
            else { pending.remove(url); false }
        }

    @Synchronized fun complete(url: String) { pending.remove(url) }
}

/** Bounded background queue; uses no authentication headers or WebView CookieManager. */
internal class NativeCatThumbnails(scope: CoroutineScope, base: String, directory: File) {
    private val policy = CatThumbnailPolicy(base)
    private val files = CatThumbnailFiles(directory)
    private val admission = ThumbnailAdmission()
    private val owner = scope.coroutineContext[Job]
    private val queue = Channel<String>(400, onUndeliveredElement = admission::complete)

    init {
        owner?.invokeOnCompletion { queue.cancel() }
        repeat(3) {
            scope.launch(Dispatchers.IO) {
                for (url in queue) {
                    try {
                        val cached = files.store(url) { consume ->
                            val request = Http.openPlain("GET", url, 8000, 15000, mapOf("Accept" to "image/webp,image/*"))
                            try {
                                if (request.responseCode != 200) false else {
                                    request.inputStream.use(consume)
                                    true
                                }
                            } finally { request.disconnect() }
                        }
                        if (cached) thumbnailSignals.published(catThumbnailDigest(url))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* A missing thumbnail is retried by later views. */ }
                    finally { admission.complete(url) }
                }
            }
        }
    }

    fun queue(json: String): List<String> {
        if (owner?.isActive == false) return emptyList()
        return admission.admit(policy.urls(json)) { queue.trySend(it).isSuccess }
    }
}
