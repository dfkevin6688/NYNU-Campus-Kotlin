package cn.nynu.campusdemo.feature.cats

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Temporary authorized image; never enters the shared public derivative/file caches. */
internal suspend fun decodeMimiPrivatePhoto(
    media: MimiNativeReply.Media,
    active: () -> Boolean,
): ImageBitmap? = withContext(Dispatchers.Default) {
    if (!active()) return@withContext null
    val bytes = media.bytes
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val edge = maxOf(options.outWidth, options.outHeight)
    if (minOf(options.outWidth, options.outHeight) <= 0 || edge > 12_000) return@withContext null
    options.inJustDecodeBounds = false
    while (edge / options.inSampleSize > 2_400) options.inSampleSize *= 2
    currentCoroutineContext().ensureActive()
    if (!active()) return@withContext null
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@withContext null
    if (!active()) {
        bitmap.recycle()
        return@withContext null
    }
    bitmap.asImageBitmap()
}
