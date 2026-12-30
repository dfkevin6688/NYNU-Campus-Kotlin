package cn.nynu.campusdemo.feature.cats

import android.annotation.TargetApi
import android.app.Activity
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate

/** Existing app-local JPEG save on the compatibility page, with no new grants or destinations. */
internal object HostLegacyGallery {
    internal data class Image(val displayName: String, val contents: ByteArray)

    private val reservedNameCharacters = Regex("""[\\/:*?"<>|\s]+""")
    private const val ALBUM = "南师一览"
    private const val JPEG = "image/jpeg"

    @JvmStatic
    fun save(host: Activity, dataUrl: String?, filename: String?): Boolean {
        val store: Predicate<Image> = if (Build.VERSION.SDK_INT >= 29) {
            Predicate { saveMediaStore(host, it) }
        } else {
            Predicate { saveAppPictures(host, it) }
        }
        return saveWith(dataUrl, filename, Function { Base64.decode(it, Base64.DEFAULT) }, store,
            Runnable {
                host.runOnUiThread {
                    Toast.makeText(host, "原图已保存到手机相册", Toast.LENGTH_SHORT).show()
                }
            }, Consumer { Log.w("NYNU", "savePhoto failed", it) })
    }

    internal fun saveWith(
        dataUrl: String?,
        filename: String?,
        decode: Function<String, ByteArray>,
        store: Predicate<Image>,
        saved: Runnable,
        failed: Consumer<Exception>,
    ): Boolean {
        if (dataUrl == null || filename == null) return false
        val comma = dataUrl.indexOf(',')
        if (comma < 0 || !dataUrl.substring(0, comma).startsWith("data:image/jpeg")) return false
        val bytes = try {
            decode.apply(dataUrl.substring(comma + 1))
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (bytes.size !in 1024..(12 * 1024 * 1024)) return false
        val name = reservedNameCharacters.replace(filename, "_").take(72)
        val displayName = if (name.lowercase(Locale.ROOT).endsWith(".jpg")) name else "$name.jpg"
        return try {
            if (!store.test(Image(displayName, bytes))) return false
            saved.run()
            true
        } catch (error: Exception) {
            failed.accept(error)
            false
        }
    }

    @TargetApi(29)
    private fun saveMediaStore(host: Activity, image: Image): Boolean {
        val resolver = host.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, image.displayName)
            put(MediaStore.Images.Media.MIME_TYPE, JPEG)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        val out = resolver.openOutputStream(uri) ?: return false
        out.use { it.write(image.contents) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return true
    }

    private fun saveAppPictures(host: Activity, image: Image): Boolean {
        val pictures = host.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return false
        val dir = File(pictures, ALBUM)
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val target = File(dir, image.displayName)
        FileOutputStream(target).use { it.write(image.contents) }
        MediaScannerConnection.scanFile(host, arrayOf(target.absolutePath), arrayOf(JPEG), null)
        return true
    }
}
