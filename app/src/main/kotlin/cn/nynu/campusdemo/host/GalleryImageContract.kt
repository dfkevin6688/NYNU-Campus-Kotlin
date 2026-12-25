package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Picks images from the system gallery.
 *
 * On devices with the Android photo picker (Android 13+ or a backported picker) the official
 * PICK_IMAGES sheet is used. Older devices without it (for example EMUI 12 / API 31) otherwise
 * fall back to ACTION_OPEN_DOCUMENT, which opens the document/file manager instead of the
 * gallery. There, ACTION_PICK with an image URI opens the vendor gallery's own picker (with
 * multi-select support) so photo submission never leaves the gallery for a file browser.
 */
internal object GalleryImageIntents {
    private const val ACTION_PICK_IMAGES = "android.provider.action.PICK_IMAGES"
    private const val EXTRA_PICK_IMAGES_MAX = "android.provider.extra.PICK_IMAGES_MAX"

    fun create(context: Context, maxItems: Int): Intent {
        val limit = maxItems.coerceAtLeast(1)
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context)) {
            return Intent(ACTION_PICK_IMAGES)
                .setType("image/*")
                .putExtra(EXTRA_PICK_IMAGES_MAX, limit)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val gallery = Intent(Intent.ACTION_PICK)
            .setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, limit > 1)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (gallery.resolveActivity(context.packageManager) != null) return gallery
        // Last resort for devices with no gallery picker at all.
        return Intent(Intent.ACTION_GET_CONTENT)
            .setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, limit > 1)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun parse(resultCode: Int, intent: Intent?, maxItems: Int): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        val uris = LinkedHashSet<Uri>()
        val clip = intent.clipData
        if (clip != null) {
            for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let { uris.add(it) }
        }
        if (uris.isEmpty()) intent.data?.let { uris.add(it) }
        return uris.take(maxItems.coerceAtLeast(1))
    }
}

/** Multi-image gallery picker (max [maxItems]); returns an empty list on cancel. */
internal class PickGalleryImages(private val maxItems: Int) : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        GalleryImageIntents.create(context, maxItems)

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> =
        GalleryImageIntents.parse(resultCode, intent, maxItems)
}

/** Single-image gallery picker; returns null on cancel. */
internal class PickGalleryImage : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        GalleryImageIntents.create(context, 1)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        GalleryImageIntents.parse(resultCode, intent, 1).firstOrNull()
}
