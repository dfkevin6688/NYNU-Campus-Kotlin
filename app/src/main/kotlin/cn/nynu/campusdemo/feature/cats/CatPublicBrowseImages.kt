package cn.nynu.campusdemo.feature.cats

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.common.ImageCacheRegistry
import cn.nynu.campusdemo.common.ImageMemoryCache

/** Loads only the displayed public image, with a bounded in-memory cache; no private headers or redirects. */
internal class CatPublicBrowseImages(private val policy: CatBrowseUrl) : ImageMemoryCache {
    // Viewer images are only shown at phone width; cap at 1280px and keep a smaller LRU than the
    // old 12MB/1600px setting so long swipes in a big album don't leave a high native-heap watermark.
    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    init { ImageCacheRegistry.register(this) }

    fun clear() {
        cache.evictAll()
    }

    override fun trimMemory() = clear()

    /** Evict and unregister; called when the owning host/Activity is destroyed. */
    fun close() {
        clear()
        ImageCacheRegistry.unregister(this)
    }

    suspend fun load(raw: String, active: () -> Boolean): ImageBitmap? {
        val url = policy.publicUrl(raw) ?: return null
        if (!active()) return null
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            publicBrowseWorkers.withPermit {
                if (!active()) return@withPermit null
                cache.get(url)?.let { return@withPermit it }
                val connection = Http.openPlain("GET", url, 8000, 15000, mapOf("Accept" to "image/webp"))
                val bytes = try {
                    if (connection.responseCode != 200) return@withPermit null
                    connection.inputStream.use { readBoundedBrowse(it, MAX_BYTES) }
                } finally { connection.disconnect() }
                currentCoroutineContext().ensureActive()
                if (bytes == null || !active() || !isCompletePublicWebp(bytes)) return@withPermit null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                val size = maxOf(options.outWidth, options.outHeight)
                if (options.outWidth <= 0 || options.outHeight <= 0 || size > 12_000) return@withPermit null
                options.inJustDecodeBounds = false
                while (size / options.inSampleSize > MAX_DECODE_EDGE) options.inSampleSize *= 2
                val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                if (image != null && active()) cache.put(url, image)
                image.takeIf { active() }
            }
        }
    }

    companion object {
        private const val MAX_BYTES = 4_000_000
        private const val CACHE_BYTES = 8 * 1024 * 1024
        private const val MAX_DECODE_EDGE = 1280
        private val publicBrowseWorkers = Semaphore(2)
    }
}

internal fun isCompletePublicWebp(bytes: ByteArray): Boolean {
    if (bytes.size <= 12 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
        String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP") return false
    val declared = (0..3).sumOf { i -> ((bytes[4 + i].toInt() and 255).toLong() shl (8 * i)) }
    return declared + 8 == bytes.size.toLong()
}
