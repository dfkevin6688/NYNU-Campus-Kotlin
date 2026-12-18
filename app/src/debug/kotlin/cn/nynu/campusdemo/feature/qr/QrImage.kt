package cn.nynu.campusdemo.feature.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri

/** Android side of QR decode: reads a user-picked image and hands ARGB pixels to [QrPixels]. */
internal object QrImage {
    /** System picker result (no camera permission needed). Returns null on bad/absent image. */
    fun decode(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val edge = maxOf(bounds.outWidth, bounds.outHeight)
            while (edge / sample > 2000) sample *= 2
            val bitmap: Bitmap = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            try {
                val w = bitmap.width
                val h = bitmap.height
                if (w <= 0 || h <= 0) return null
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                QrPixels.decode(pixels, w, h)
            } finally {
                bitmap.recycle()
            }
        }.getOrNull()
    }
}
