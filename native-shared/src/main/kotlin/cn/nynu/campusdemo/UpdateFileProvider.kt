package cn.nynu.campusdemo

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Local camera/verified-file contract. Manifest visibility and grants remain unchanged. */
class UpdateFileProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File {
        val path = uri.path
        if (path != null && path.matches(Regex("/verified-[0-9]{1,12}\\.apk"))) {
            return File(context!!.cacheDir, "update$path")
        }
        if (path == "/verified.apk") return File(context!!.cacheDir, "update/verified.apk")
        if (path == "/shot.jpg") return File(context!!.cacheDir, "shot.jpg")
        throw IllegalArgumentException()
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val target = file(uri)
        if (uri.path == "/shot.jpg") {
            if (mode != "w" && mode != "r") throw FileNotFoundException()
            target.parentFile!!.mkdirs()
            return ParcelFileDescriptor.open(target, if (mode == "w")
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                else ParcelFileDescriptor.MODE_READ_ONLY)
        }
        if (mode != "r") throw FileNotFoundException()
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String =
        if (uri.path == "/shot.jpg") "image/jpeg" else "application/vnd.android.package-archive"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val target = file(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        val row = cursor.newRow()
        for (column in columns) row.add(when (column) {
            OpenableColumns.DISPLAY_NAME -> "verified.apk"
            OpenableColumns.SIZE -> target.length()
            else -> null
        })
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
