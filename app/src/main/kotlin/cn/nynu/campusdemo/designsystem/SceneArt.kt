package cn.nynu.campusdemo.designsystem

import android.content.Context
import cn.nynu.campusdemo.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt
import cn.nynu.campusdemo.common.ImageCacheRegistry
import cn.nynu.campusdemo.common.ImageMemoryCache
import cn.nynu.campusdemo.feature.home.Scene

/**
 * Shared cache for the raster campus-scene illustrations (1260×1170 source PNGs).
 * The old `painterResource` path decoded the full-size bitmap at every call site; here each
 * displayed size gets one sampled/decoded bitmap that is reused by home, editor, academic
 * covers, profile and reading/trace headers. Bounded LRU (~18 MB) keeps memory in check.
 */
internal object SceneArt : ImageMemoryCache {
    private const val CACHE_BYTES = 18 * 1024 * 1024
    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    // At most two decodes at once: keeps the 12-thumbnail skin picker from spiking memory/GC.
    private val limit = Semaphore(2)
    init { ImageCacheRegistry.register(this) }

    fun cached(resId: Int, targetWidth: Int, targetHeight: Int): ImageBitmap? {
        if (targetWidth <= 0 || targetHeight <= 0) return null
        return cache.get(key(resId, targetWidth, targetHeight))
    }

    /** Release cached scene bitmaps when the app is hidden / under memory pressure. */
    override fun trimMemory() {
        cache.evictAll()
    }

    /** Background decode with in-flight coalescing; callers read the result from a Compose state. */
    suspend fun load(context: Context, resId: Int, targetWidth: Int, targetHeight: Int): ImageBitmap? {
        if (targetWidth <= 0 || targetHeight <= 0) return null
        val key = key(resId, targetWidth, targetHeight)
        cache.get(key)?.let { return it }
        val app = context.applicationContext
        val job = inFlight.computeIfAbsent(key) {
            scope.async {
                limit.withPermit {
                    cache.get(key) ?: decode(app, resId, targetWidth, targetHeight, key)
                }
            }.also { created -> created.invokeOnCompletion { inFlight.remove(key, created) } }
        }
        return try {
            job.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun decode(context: Context, resId: Int, targetWidth: Int, targetHeight: Int, key: String): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, resId, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth && bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
        var bitmap = BitmapFactory.decodeResource(context.resources, resId,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        // Power-of-two sampling can leave up to 2x overshoot; trim to the shown size before caching.
        val scale = maxOf(targetWidth.toFloat() / bitmap.width, targetHeight.toFloat() / bitmap.height)
        if (scale < 0.8f) {
            val scaled = Bitmap.createScaledBitmap(bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        val image = bitmap.asImageBitmap()
        cache.put(key, image)
        return image
    }

    private fun key(resId: Int, width: Int, height: Int): String =
        "$resId:${bucket(width)}x${bucket(height)}"

    private fun bucket(px: Int): Int = ((px + 63) / 64) * 64
}

/** Decode-at-display-size scene illustration shared across screens (see [SceneArt]). */
@Composable
internal fun SceneArtImage(
    scene: Scene, dark: Boolean, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop, contentDescription: String? = scene.label,
    alignment: Alignment = Alignment.Center,
) {
    val context = LocalContext.current
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx() }
        val height = with(density) { maxHeight.roundToPx() }
        // Cache hits show immediately; misses decode on Dispatchers.IO (not in composition) so the
        // skin picker's twelve thumbnails never block the main thread.
        val image by produceState<ImageBitmap?>(
            initialValue = SceneArt.cached(scene.art(dark), width, height), scene, dark, width, height,
        ) {
            if (value == null) value = SceneArt.load(context, scene.art(dark), width, height)
        }
        image?.let { bitmap ->
            Image(bitmap, contentDescription, Modifier.fillMaxSize(), contentScale = contentScale, alignment = alignment)
        }
    }
}

internal fun Scene.art(dark: Boolean): Int = when (this) {
    Scene.Lake -> if (dark) R.drawable.xizi_lake_night else R.drawable.xizi_lake
    Scene.Hall -> if (dark) R.drawable.yifu_hall_night else R.drawable.yifu_hall
    Scene.Library -> if (dark) R.drawable.west_library_night else R.drawable.west_library
    Scene.Gate -> if (dark) R.drawable.south_gate_night else R.drawable.south_gate
    Scene.Yangzi -> if (dark) R.drawable.yangzi_night else R.drawable.yangzi
    Scene.Sakura -> if (dark) R.drawable.sakura_night else R.drawable.sakura
    Scene.Motto -> if (dark) R.drawable.motto_stone_night else R.drawable.motto_stone
    Scene.Arts -> if (dark) R.drawable.arts_hall_night else R.drawable.arts_hall
    Scene.ZhangHeng -> if (dark) R.drawable.zhang_heng_night else R.drawable.zhang_heng
    Scene.Dining -> if (dark) R.drawable.west_dining_night else R.drawable.west_dining
    Scene.Snow -> if (dark) R.drawable.lake_snow_night else R.drawable.lake_snow
    Scene.Sunset -> if (dark) R.drawable.library_sunset_night else R.drawable.library_sunset
}
