package cn.nynu.campusdemo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Native equivalent of the existing picker -> canvas JPEG transformation. No upload, local file
 * copy or EXIF-bearing original leaves this helper; only the user's selected content URI is read.
 */
internal suspend fun readMimiUploadImage(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
    maxEdge: Int = 1_707,
    maxBytes: Int = 500 * 1024,
    qualities: List<Int> = listOf(85, 79, 73, 67, 61, 55),
): String? = withContext(Dispatchers.IO) {
    if (!active() || uri.scheme != "content") return@withContext null
    val resolver = context.contentResolver
    var bitmap: Bitmap? = null
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (!active() || minOf(bounds.outWidth, bounds.outHeight) < 120 || edge > 12_000) return@withContext null
        val exif = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: java.io.IOException) { ExifInterface.ORIENTATION_NORMAL }
        currentCoroutineContext().ensureActive()
        if (!active()) return@withContext null
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = 1
            while (edge / inSampleSize > maxEdge * 2) inSampleSize *= 2
        }
        bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        val decoded = bitmap ?: return@withContext null
        if (!active()) return@withContext null
        val rotation = when (exif) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(-90f) }
            else -> null
        }
        if (rotation != null) {
            val corrected = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, rotation, true)
            bitmap = corrected
            if (corrected !== decoded) decoded.recycle()
        }
        fun shrink(source: Bitmap, scale: Double): Bitmap? {
            if (scale >= 1) return source
            val width = (source.width * scale).roundToInt()
            val height = (source.height * scale).roundToInt()
            return if (minOf(width, height) < 120) null
                else Bitmap.createScaledBitmap(source, width, height, true)
        }
        val oriented = checkNotNull(bitmap)
        val scaled = shrink(oriented, maxEdge.toDouble() / maxOf(oriented.width, oriented.height)) ?: return@withContext null
        bitmap = scaled
        if (scaled !== oriented) oriented.recycle()
        val jpeg = ByteArrayOutputStream()
        repeat(4) { pass ->
            for (quality in qualities) {
                currentCoroutineContext().ensureActive()
                if (!active()) return@withContext null
                jpeg.reset()
                if (!checkNotNull(bitmap).compress(Bitmap.CompressFormat.JPEG, quality, jpeg))
                    return@withContext null
                if (jpeg.size() <= maxBytes || pass == 3 && quality == qualities.last()) {
                    if (jpeg.size() !in 200..(5 * 1024 * 1024) || !active()) return@withContext null
                    return@withContext "data:image/jpeg;base64," +
                        Base64.getEncoder().encodeToString(jpeg.toByteArray())
                }
            }
            if (pass < 3) {
                val previous = checkNotNull(bitmap)
                val reduced = shrink(previous, .85) ?: return@withContext if (jpeg.size() in 200..(5 * 1024 * 1024) && active())
                    "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg.toByteArray()) else null
                bitmap = reduced
                if (reduced !== previous) previous.recycle()
            }
        }
        null
    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        bitmap?.recycle()
    }
}

/** Feedback images reuse the Mimi picker pipeline but shrink harder: 1280px, ~240KB target. */
internal suspend fun readFeedbackUploadImage(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
): String? = readMimiUploadImage(
    context, uri, active,
    maxEdge = 1_280,
    maxBytes = 240 * 1024,
    qualities = listOf(70, 64, 58, 52, 46, 40, 34),
)
