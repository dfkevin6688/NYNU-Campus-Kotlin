package cn.nynu.campusdemo.feature.cats

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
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
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.common.thumbnailSignals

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

/**
 * Disk cache for public thumbnails. Bounded by [CatCacheLimits]; eviction runs in the background,
 * takes a directory listing at most once per [PRUNE_INTERVAL_MS] per process, never touches files
 * whose names do not belong to this cache, and skips files that are currently being written.
 */
internal class CatThumbnailFiles(
    private val directory: File,
    val limits: CatCacheLimits = CatCacheLimits(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope? = null,
) {
    data class PruneResult(
        val deleted: Int,
        val bytesFreed: Long,
        val remainingBytes: Long,
        val tempDeleted: Int,
        val skippedInUse: Int,
        val unknownFiles: Int,
    )

    private val stateLock = Any()
    private val inFlight = HashSet<String>()
    private val activeTemps = HashSet<String>()
    private val pruneRunning = AtomicBoolean(false)
    @Volatile private var lastPruneAt = 0L
    /** Approximate live byte total; -1 until the first background scan completes. */
    @Volatile private var approxBytes = -1L

    suspend fun store(publicUrl: String, load: suspend ((InputStream) -> Unit) -> Boolean): Boolean {
        val key = catThumbnailDigest(publicUrl)
        return locks[(key.take(2).toInt(16) % locks.size)].withLock {
            val destination = File(directory, "$key.webp")
            // Registered before the hit check so a concurrent prune never deletes a file that
            // this call has just validated and is about to return as a cache hit.
            synchronized(stateLock) { inFlight.add(key) }
            var temp: File? = null
            try {
                if (available(destination)) {
                    touch(destination)
                    requestMaintenance()
                    return@withLock true
                }
                if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return@withLock false
                temp = try {
                    File.createTempFile("thumb-", ".part", directory)
                } catch (_: IOException) {
                    return@withLock false
                }
                synchronized(stateLock) { activeTemps.add(temp.name) }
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
                publish(temp, destination)
                runCatching { destination.setLastModified(clock()) }
                synchronized(stateLock) { if (approxBytes >= 0) approxBytes += destination.length() }
                requestMaintenance()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Disk full, broken stream or oversized payload: the previous good file is untouched
                // and the temporary file is removed in `finally`. Maintenance may reclaim old files.
                requestMaintenance(force = true)
                throw e
            } finally {
                temp?.let { file ->
                    file.delete()
                    synchronized(stateLock) { activeTemps.remove(file.name) }
                }
                synchronized(stateLock) { inFlight.remove(key) }
            }
        }
    }

    /** Cheap, throttled maintenance trigger; the directory scan itself happens on Dispatchers.IO. */
    fun requestMaintenance(force: Boolean = false) {
        val owner = scope ?: return
        val now = clock()
        if (!force && now - lastPruneAt in 0 until PRUNE_INTERVAL_MS) return
        if (!pruneRunning.compareAndSet(false, true)) return
        lastPruneAt = now
        try {
            owner.launch(Dispatchers.IO) {
                try { pruneInternal() } finally { pruneRunning.set(false) }
            }
        } catch (_: CancellationException) {
            pruneRunning.set(false)
        } catch (_: RuntimeException) {
            pruneRunning.set(false)
        }
    }

    /** Blocking scan + eviction. Safe to call from tests or from an IO dispatcher. */
    fun prune(): PruneResult {
        if (!pruneRunning.compareAndSet(false, true)) return PruneResult(0, 0, 0, 0, 0, 0)
        lastPruneAt = clock()
        return try { pruneInternal() } finally { pruneRunning.set(false) }
    }

    private fun pruneInternal(): PruneResult {
        val now = clock()
        if (!directory.isDirectory) {
            lastPruneAt = now
            approxBytes = 0L
            return PruneResult(0, 0, 0, 0, 0, 0)
        }
        val entries = ArrayList<CatCachePruner.Entry>()
        var tempDeleted = 0
        var tempBytes = 0L
        var unknown = 0
        for (file in directory.listFiles().orEmpty()) {
            if (!file.isFile) continue
            val name = file.name
            if (name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX)) {
                val active = synchronized(stateLock) { name in activeTemps }
                if (!active && now - file.lastModified() > TEMP_GRACE_MS) {
                    val size = file.length()
                    if (file.delete()) { tempDeleted++; tempBytes += size }
                }
                continue
            }
            if (!WEBP_NAME.matches(name)) { unknown++; continue }
            val key = name.removeSuffix(".webp")
            val valid = available(file)
            val inUse = valid && synchronized(stateLock) { key in inFlight }
            entries.add(CatCachePruner.Entry(name, file.length(), file.lastModified(), valid, inUse))
        }
        val plan = CatCachePruner.plan(entries, limits)
        val planned = plan.toHashSet()
        val deletedNames = HashSet<String>()
        var deleted = 0
        var freed = 0L
        var skippedInUse = 0
        for (name in planned) {
            val key = name.removeSuffix(".webp")
            val outcome = synchronized(stateLock) {
                if (key in inFlight) 0 else {
                    val file = File(directory, name)
                    val size = file.length()
                    if (file.delete()) { freed += size; deletedNames.add(name); 1 } else 2
                }
            }
            if (outcome == 1) deleted++ else if (outcome == 0) skippedInUse++
        }
        val remaining = entries.asSequence()
            .filter { it.valid && it.name !in deletedNames && it.size > 0 }
            .sumOf { it.size }
        approxBytes = remaining
        lastPruneAt = clock()
        return PruneResult(deleted, freed + tempBytes, remaining, tempDeleted, skippedInUse, unknown)
    }

    private fun touch(file: File) {
        val now = clock()
        val last = file.lastModified()
        if (now - last >= TOUCH_INTERVAL_MS) runCatching { file.setLastModified(now) }
    }

    private fun publish(temp: File, destination: File) {
        try {
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Reads the RIFF/WEBP header and verifies the declared container length. */
    fun available(file: File): Boolean {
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
        const val PRUNE_INTERVAL_MS = 10 * 60 * 1000L
        const val TOUCH_INTERVAL_MS = 60 * 1000L
        const val TEMP_GRACE_MS = 10 * 60 * 1000L
        private const val TEMP_PREFIX = "thumb-"
        private const val TEMP_SUFFIX = ".part"
        private val WEBP_NAME = Regex("[0-9a-f]{64}\\.webp")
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
internal class NativeCatThumbnails(
    scope: CoroutineScope,
    base: String,
    directory: File,
    limits: CatCacheLimits = CatCacheLimits(),
) {
    private val policy = CatThumbnailPolicy(base)
    private val files = CatThumbnailFiles(directory, limits, scope = scope)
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
        files.requestMaintenance()
        return admission.admit(policy.urls(json)) { queue.trySend(it).isSuccess }
    }
}
