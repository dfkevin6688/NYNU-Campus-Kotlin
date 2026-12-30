package cn.nynu.campusdemo.feature.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrPixelsTest {
    private val ujing = "http://app.littleswan.com/u_download.html?type=Ujing&uuid=0000000000000A0007604202108260005334"
    private val water = "https://i.hnkzy.com/q/1/861089059523416"

    private fun qr(text: String, size: Int = 300): Triple<IntArray, Int, Int> {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            pixels[y * size + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return Triple(pixels, size, size)
    }

    @Test fun decodesUjingMachineQrAndWaterTerminalQr() {
        qr(ujing).let { (p, w, h) -> assertEquals(ujing, QrPixels.decode(p, w, h)) }
        qr(water).let { (p, w, h) -> assertEquals(water, QrPixels.decode(p, w, h)) }
    }

    @Test fun decodesLowContrastGreenTintedTerminalPhoto() {
        // Simulates the blue-LCD terminal: QR sits small in the centre of a big photo and the
        // luminance is dominated by the green channel; centre crop + green strategy should recover it.
        val (small, sw, sh) = qr(water, 220)
        val w = 900
        val h = 900
        val left = (w - sw) / 2
        val top = (h - sh) / 2
        val pixels = IntArray(w * h) { 0xFF3A5A7A.toInt() }
        for (y in 0 until sh) for (x in 0 until sw) {
            val v = if (small[y * sw + x] == 0xFF000000.toInt()) 20 else 160
            pixels[(top + y) * w + left + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or (v / 2)
        }
        assertEquals(water, QrPixels.decode(pixels, w, h))
    }

    @Test fun returnsNullForBlankOrInvalidInput() {
        assertNull(QrPixels.decode(IntArray(0), 0, 0))
        assertNull(QrPixels.decode(IntArray(10), 4, 4))
        assertNull(QrPixels.decode(IntArray(100 * 100) { 0xFFFFFFFF.toInt() }, 100, 100))
    }
}
