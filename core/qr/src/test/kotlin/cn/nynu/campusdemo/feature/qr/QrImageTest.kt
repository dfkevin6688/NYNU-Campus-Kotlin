package cn.nynu.campusdemo.feature.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 合成图片覆盖 QrImage 的 ContentResolver 取图路径：合法二维码解码、无效/不可读 URI 与空白图返回 null。
 * 不访问真实相册或网络。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrImageTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val ujing = "http://app.littleswan.com/u_download.html?type=Ujing&uuid=0000000000000A0007604202108260005334"
    private val water = "https://i.hnkzy.com/q/1/861089059523416"

    private fun png(pixels: IntArray, size: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } finally {
            bitmap.recycle()
        }
        return out.toByteArray()
    }

    private fun qrPng(text: String, size: Int = 420): ByteArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            pixels[y * size + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
        }
        return png(pixels, size)
    }

    private fun register(uri: Uri, bytes: ByteArray) {
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
    }

    @Test
    fun decodesPickedQrImageFromContentUri() {
        val ujingUri = Uri.parse("content://cn.nynu.qr.test/picked/ujing")
        val waterUri = Uri.parse("content://cn.nynu.qr.test/picked/water")
        register(ujingUri, qrPng(ujing))
        register(waterUri, qrPng(water))
        assertEquals(ujing, QrImage.decode(context, ujingUri))
        assertEquals(water, QrImage.decode(context, waterUri))
    }

    @Test
    fun returnsNullForInvalidOrMissingUri() {
        assertNull(QrImage.decode(context, Uri.parse("content://cn.nynu.qr.test/missing/absent")))
        assertNull(QrImage.decode(context, Uri.parse("")))
    }

    @Test
    fun returnsNullForEmptyOrNonImageStream() {
        val empty = Uri.parse("content://cn.nynu.qr.test/picked/empty")
        val garbage = Uri.parse("content://cn.nynu.qr.test/picked/garbage")
        register(empty, ByteArray(0))
        register(garbage, "not-an-image".toByteArray())
        assertNull(QrImage.decode(context, empty))
        assertNull(QrImage.decode(context, garbage))
    }

    @Test
    fun returnsNullForBlankImageWithoutQr() {
        val blank = Uri.parse("content://cn.nynu.qr.test/picked/blank")
        register(blank, png(IntArray(160 * 160) { Color.WHITE }, 160))
        assertNull(QrImage.decode(context, blank))
    }
}
