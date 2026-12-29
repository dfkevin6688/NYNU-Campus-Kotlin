package cn.nynu.campusdemo.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import cn.nynu.campusdemo.feature.library.ClothCover
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.net.HttpURLConnection
import java.net.URL
import cn.nynu.campusdemo.common.ImageCacheRegistry
import cn.nynu.campusdemo.common.ImageMemoryCache

/**
 * Public catalogue cover (duxiu cover URL from the existing `covers` op).
 * The old page loaded this URL with `<img src>`; failures keep the placeholder.
 */
@Composable
internal fun BookCover(url: String, title: String, width: Dp = 62.dp, height: Dp = 88.dp) {
    val shape = RoundedCornerShape(4.dp)
    var bitmap by remember(url) { mutableStateOf(CatalogueCovers.cached(url)) }
    LaunchedEffect(url) {
        if (bitmap == null && url.isNotBlank()) bitmap = CatalogueCovers.load(url)
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = "封面",
            contentScale = ContentScale.Crop,
            modifier = Modifier.width(width).height(height).clip(shape),
        )
    } else {
        ClothCover(title, Modifier.width(width).height(height))
    }
}

internal object CatalogueCovers : ImageMemoryCache {
    private const val MAX_EDGE = 240
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_PARALLEL = 4
    private const val FAILED_TTL_MS = 20_000L
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private class InFlight {
        lateinit var deferred: Deferred<Bitmap?>
        val waiters = AtomicInteger(0)
        val connection = AtomicReference<HttpURLConnection?>(null)
        val cancelled = AtomicBoolean(false)

        fun abort() {
            cancelled.set(true)
            connection.getAndSet(null)?.let { runCatching { it.disconnect() } }
            if (::deferred.isInitialized) deferred.cancel()
        }
    }
    private val lock = Any()
    private val inFlight = ConcurrentHashMap<String, InFlight>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val limit = Semaphore(MAX_PARALLEL)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init { ImageCacheRegistry.register(this) }

    fun cached(url: String): Bitmap? = safeUrl(url)?.let { cache.get(it) }

    /** Release cached cover bitmaps when the app is hidden / under memory pressure. */
    override fun trimMemory() {
        cache.evictAll()
    }

    suspend fun load(rawUrl: String): Bitmap? {
        val url = safeUrl(rawUrl) ?: return null
        cache.get(url)?.let { return it }
        val now = System.currentTimeMillis()
        if (failed.size > 256) failed.entries.removeIf { now - it.value >= FAILED_TTL_MS }
        val failedAt = failed[url]
        if (failedAt != null) {
            if (now - failedAt < FAILED_TTL_MS) return null
            failed.remove(url, failedAt)
        }
        // Coalesce visible cards requesting the same cover and cap parallel downloads; the shared
        // 8 MB LRU already deduplicates completed covers. Waiters are counted so an off-screen card
        // whose LaunchedEffect is cancelled cancels its queued download when nobody else needs it.
        val job = synchronized(lock) {
            val existing = inFlight[url]
            if (existing != null && !existing.cancelled.get() && !existing.deferred.isCompleted) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                val created = InFlight()
                created.waiters.set(1)
                created.deferred = scope.async {
                    limit.withPermit {
                        cache.get(url) ?: fetch(url) { connection ->
                            created.connection.set(connection)
                            if (connection != null && created.cancelled.get()) runCatching { connection.disconnect() }
                        }.also { result ->
                            if (result != null) failed.remove(url) else failed[url] = System.currentTimeMillis()
                        }
                    }
                }
                inFlight[url] = created
                created.deferred.invokeOnCompletion {
                    synchronized(lock) { if (inFlight[url] === created) inFlight.remove(url) }
                }
                created
            }
        }
        try {
            return withContext(Dispatchers.IO) {
                try {
                    job.deferred.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        } finally {
            if (job.waiters.decrementAndGet() == 0) {
                // Cancelling the last waiter also tears down the in-flight socket so a queued or
                // blocked cover download frees its concurrency slot instead of finishing unseen.
                job.abort()
                synchronized(lock) { if (inFlight[url] === job) inFlight.remove(url) }
            }
        }
    }

    private fun fetch(url: String, register: (HttpURLConnection?) -> Unit): Bitmap? {
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "image/*")
            }
        } catch (_: Exception) {
            return null
        }
        register(connection)
        try {
            if (connection.responseCode !in 200..299) return null
            val bytes = connection.inputStream.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    buffer.write(chunk, 0, read)
                    if (buffer.size() > MAX_BYTES) return@use null
                }
                buffer.toByteArray()
            } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > MAX_EDGE || bounds.outHeight / sample > MAX_EDGE) sample *= 2
            val scaled = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            cache.put(url, scaled)
            return scaled
        } catch (_: Exception) {
            return null
        } finally {
            register(null)
            runCatching { connection.disconnect() }
        }
    }

    private fun safeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val normalized = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> trimmed
        }
        return normalized.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }
}
