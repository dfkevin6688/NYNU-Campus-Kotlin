package cn.nynu.campusdemo.designsystem

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import cn.nynu.campusdemo.CampusAppearance
import cn.nynu.campusdemo.CampusServicePalette
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.common.ImageCacheRegistry
import cn.nynu.campusdemo.common.ImageMemoryCache
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.campusServiceDarkMode
import cn.nynu.campusdemo.serviceValue
import cn.nynu.campusdemo.common.thumbnailSignals
import cn.nynu.campusdemo.feature.cats.catThumbnailDigest

/** App-layer preference read: keeps [ServiceTheme] free of the raw appearance string mapping. */
@Composable
internal fun rememberServiceDarkMode(): Boolean =
    campusServiceDarkMode(serviceValue("appearance"), isSystemInDarkTheme())

@Composable
internal fun ServiceTheme(content: @Composable () -> Unit) {
    val dark = rememberServiceDarkMode()
    CampusAppearance(dark) {
        CampusServicePalette(content)
    }
}

private val portraitWorkers = kotlinx.coroutines.sync.Semaphore(3)

internal fun decodeCat(open: () -> java.io.InputStream) = runCatching {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    open().use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth <= 0 || options.outHeight <= 0) return@runCatching null
    options.inJustDecodeBounds = false
    while (maxOf(options.outHeight, options.outWidth) / options.inSampleSize > 720) options.inSampleSize *= 2
    open().use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
}.getOrNull()

internal class MimiThumbnails :
    android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(12 * 1024 * 1024), ImageMemoryCache {
    override fun sizeOf(key: String, value: androidx.compose.ui.graphics.ImageBitmap) = value.width * value.height * 4
    init { ImageCacheRegistry.register(this) }
    override fun trimMemory() { evictAll() }
    fun close() {
        evictAll()
        ImageCacheRegistry.unregister(this)
    }
}
internal val LocalMimiImages = staticCompositionLocalOf<MimiThumbnails?> { null }
internal val LocalMimiThumbnailRequest = staticCompositionLocalOf<(String) -> Unit> { {} }

@Composable
internal fun CatImage(photoKey: String, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current.applicationContext
    val requestThumb = LocalMimiThumbnailRequest.current
    val images = LocalMimiImages.current
    val bitmap by key(images, photoKey) {
        produceState<androidx.compose.ui.graphics.ImageBitmap?>(images?.get(photoKey), photoKey) {
        if (value != null) return@produceState
        val local = photoKey.substringAfter('|')
        val remote = photoKey.substringBefore('|', "")
        val cover = withContext(Dispatchers.IO) {
            if (!remote.startsWith("https://") || remote.length > 1024) null
            else {
                // The digest matches the compatible Java cache format.
                java.io.File(context.filesDir, "cat-cache/" + catThumbnailDigest(remote) + ".webp")
            }
        }
        suspend fun cached() = withContext(Dispatchers.IO) {
            portraitWorkers.withPermit {
                if (cover != null && cover.length() in 1..4_000_000L) decodeCat { cover.inputStream() } else null
            }
        }
        value = cached()
        if (value != null) { images?.put(photoKey, value!!); return@produceState }
        if (local.startsWith("cats/portraits/") && ".." !in local) {
            value = withContext(Dispatchers.IO) { portraitWorkers.withPermit { decodeCat { context.assets.open(local) } } }
        }
        if (cover != null) {
            // The matching public image, not a timer or another row, can trigger a new disk read.
            requestThumb(remote)
            value = thumbnailSignals.await(cover.nameWithoutExtension) { cached() }
        }
        value?.let { images?.put(photoKey, it) }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = contentScale) }
            ?: Mark(Glyph.cats, 32.dp)
    }
}
