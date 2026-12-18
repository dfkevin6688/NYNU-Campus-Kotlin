package cn.nynu.campusdemo.feature.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap

/**
 * Pure ARGB-pixel QR decode (ZXing core). Reused by U净 machine QR and 慧生活 water-terminal QR.
 * The old page's `device-qr.js` needed several retries because machine stickers and the blue LCD
 * terminal are low contrast; keep the useful ones: full, centre crop, green channel, enlarged.
 */
internal object QrPixels {
    const val MAX_TEXT = 2048

    fun decode(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return null
        val base = scaleDown(pixels, width, height, 1400) ?: return null
        val (p, w, h) = base
        attempt(p, w, h)?.let { return it }
        val crop = crop(p, w, h, 0.30)
        attempt(crop.first, crop.second, crop.third)?.let { return it }
        val green = green(p)
        attempt(green, w, h)?.let { return it }
        val greenCrop = crop(green, w, h, 0.30)
        attempt(greenCrop.first, greenCrop.second, greenCrop.third)?.let { return it }
        return null
    }

    /** Returns the raw QR text trimmed; callers validate length/content for their own flow. */
    private fun attempt(pixels: IntArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || pixels.size != width * height) return null
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.TRY_HARDER, true)
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
        }
        return runCatching {
            MultiFormatReader().decode(
                BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels))), hints
            ).text
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun scaleDown(pixels: IntArray, width: Int, height: Int, maxEdge: Int): Triple<IntArray, Int, Int>? {
        val edge = maxOf(width, height)
        if (edge <= maxEdge) return Triple(pixels, width, height)
        val ratio = maxEdge.toDouble() / edge
        val nw = maxOf(1, (width * ratio).toInt())
        val nh = maxOf(1, (height * ratio).toInt())
        val out = IntArray(nw * nh)
        for (y in 0 until nh) {
            val sy = (y * height / nh).coerceIn(0, height - 1)
            for (x in 0 until nw) {
                val sx = (x * width / nw).coerceIn(0, width - 1)
                out[y * nw + x] = pixels[sy * width + sx]
            }
        }
        return Triple(out, nw, nh)
    }

    private fun crop(pixels: IntArray, width: Int, height: Int, inset: Double): Triple<IntArray, Int, Int> {
        val left = (width * inset).toInt().coerceIn(0, width - 1)
        val top = (height * inset).toInt().coerceIn(0, height - 1)
        val nw = (width - 2 * left).coerceAtLeast(1)
        val nh = (height - 2 * top).coerceAtLeast(1)
        val out = IntArray(nw * nh)
        for (y in 0 until nh) System.arraycopy(pixels, (top + y) * width + left, out, y * nw, nw)
        return Triple(out, nw, nh)
    }

    private fun green(pixels: IntArray): IntArray {
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val g = (pixels[i] shr 8) and 0xFF
            out[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return out
    }
}
