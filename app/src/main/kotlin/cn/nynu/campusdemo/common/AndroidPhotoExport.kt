package cn.nynu.campusdemo.common

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import cn.nynu.campusdemo.feature.cats.MimiNativeReply

internal fun saveGalleryPhoto(
    context: Context,
    dataUrl: String?,
    filename: String?,
    active: () -> Boolean,
    commit: (() -> Boolean) -> Boolean,
): Boolean {
    val jpeg = if (active()) decodePhotoExport(dataUrl) else null
    if (jpeg == null || filename == null) return false
    return saveValidatedGalleryPhoto(context, jpeg, filename, active, commit)
}

/** Same pending MediaStore/exit lease as the original exporter, with no data-URL conversion. */
internal fun saveGalleryPhotoBytes(
    context: Context,
    media: MimiNativeReply.Media,
    filename: String,
    active: () -> Boolean,
    commit: (() -> Boolean) -> Boolean,
): Boolean {
    if (!active() || media.mimeType != "image/jpeg") return false
    val jpeg = validatePhotoExportBytes(media.bytes) ?: return false
    return saveValidatedGalleryPhoto(context, jpeg, filename, active, commit)
}

private fun saveValidatedGalleryPhoto(
    context: Context,
    jpeg: ByteArray,
    filename: String,
    active: () -> Boolean,
    commit: (() -> Boolean) -> Boolean,
): Boolean {
    val name = photoExportName(filename)
    return writePhotoExport(jpeg, active, commit) {
        if (Build.VERSION.SDK_INT >= 29) mediaStorePhoto(context, name)
        else appPicturesPhoto(context, name)
    }
}

@RequiresApi(29)
private fun mediaStorePhoto(context: Context, name: String): PendingPhotoExport? {
    val media = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/南师一览")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = media.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    return object : PendingPhotoExport {
        override fun output(): OutputStream? = media.openOutputStream(uri)

        override fun publish(): Boolean = media.update(uri, ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }, null, null) == 1

        override fun discard() { media.delete(uri, null, null) }
    }
}

private fun appPicturesPhoto(context: Context, name: String): PendingPhotoExport? {
    val pictures = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return null
    val directory = File(pictures, "南师一览")
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
    val stage = File.createTempFile(".photo-", ".pending", directory).toPath()
    return object : PendingPhotoExport {
        private var destinationOwned: java.nio.file.Path? = null

        override fun output(): OutputStream = Files.newOutputStream(stage)

        override fun publish(): Boolean {
            val basename = name.removeSuffix(".jpg")
            for (n in 1..100) {
                val finalName = if (n == 1) name else "$basename ($n).jpg"
                val destination = directory.toPath().resolve(finalName)
                try {
                    Files.move(stage, destination)
                } catch (_: FileAlreadyExistsException) {
                    continue // Never replace someone's earlier local export.
                }
                destinationOwned = destination
                MediaScannerConnection.scanFile(context, arrayOf(destination.toString()), arrayOf("image/jpeg"), null)
                return true
            }
            return false
        }

        override fun discard() {
            try { Files.deleteIfExists(stage) }
            finally { destinationOwned?.let { Files.deleteIfExists(it) } }
        }
    }
}
