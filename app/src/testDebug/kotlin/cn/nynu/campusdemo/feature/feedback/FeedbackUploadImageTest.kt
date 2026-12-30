package cn.nynu.campusdemo.feature.feedback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 以合成 ContentProvider 驱动真实的系统 URI 读取路径：空流、缺图、过小、超尺寸图片均返回 null，
 * 合法图片按反馈 1280px / 240 KiB 四轮策略压缩为 data URL。不访问真实相册或用户文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeedbackUploadImageTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun registerProvider() {
        SyntheticImageProvider.payload.clear()
        Robolectric.buildContentProvider(SyntheticImageProvider::class.java).create(AUTHORITY)
    }

    @After
    fun clearPayload() {
        SyntheticImageProvider.payload.clear()
    }

    private fun uri(path: String): Uri = Uri.parse("content://$AUTHORITY/$path")

    private fun read(path: String, active: () -> Boolean = { true }): String? = runBlocking {
        readFeedbackUploadImage(context, uri(path), active)
    }

    private fun jpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            if (width.toLong() * height <= 700_000L) {
                // 给常规尺寸图片填充渐变噪声，确保压缩后是真实 JPEG 内容而不是空白极小图。
                for (y in 0 until height) for (x in 0 until width) {
                    bitmap.setPixel(x, y, Color.rgb((x * 3 + y) % 256, (x + y * 5) % 256, (x * 7 + y * 13) % 256))
                }
            } else {
                bitmap.setPixel(0, 0, Color.BLACK)
                bitmap.setPixel(width - 1, height - 1, Color.WHITE)
            }
            val out = ByteArrayOutputStream()
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun emptyStreamReturnsNull() {
        SyntheticImageProvider.payload["empty"] = ByteArray(0)
        assertNull(read("empty"))
    }

    @Test
    fun missingImageOrInactiveReadReturnsNull() {
        assertNull(read("absent"))
        SyntheticImageProvider.payload["valid"] = jpeg(320, 240)
        assertNull(read("valid") { false })
    }

    @Test
    fun tooSmallImageReturnsNull() {
        SyntheticImageProvider.payload["tiny"] = jpeg(80, 60)
        assertNull(read("tiny"))
    }

    @Test
    fun oversizedImageEdgeReturnsNull() {
        SyntheticImageProvider.payload["huge"] = jpeg(12_001, 121)
        assertNull(read("huge"))
    }

    @Test
    fun validImageBecomesPolicyCompressedJpegDataUrl() {
        SyntheticImageProvider.payload["photo"] = jpeg(640, 480)
        val data = read("photo")
        assertNotNull(data)
        data!!
        assertTrue(data.startsWith("data:image/jpeg;base64,"))
        assertTrue("feedback data URL must stay within FeedbackFlow image limit", data.length <= 700_000)
        val jpegBytes = android.util.Base64.decode(data.substringAfter("base64,"), android.util.Base64.DEFAULT)
        assertTrue(jpegBytes.size >= 2 && jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte())
        assertTrue(jpegBytes.size <= 5 * 1024 * 1024)
    }

    private companion object {
        const val AUTHORITY = "cn.nynu.campusdemo.feedback.test"
    }
}

/** 合成图片提供者：按 URI 末段返回预置字节，每次 openFile 提供新的只读文件描述符。 */
class SyntheticImageProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val bytes = payload[uri.lastPathSegment] ?: return null
        val file = File.createTempFile("feedback-upload-", ".img", context?.cacheDir)
        file.writeBytes(bytes)
        file.deleteOnExit()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        val payload = mutableMapOf<String, ByteArray>()
    }
}
