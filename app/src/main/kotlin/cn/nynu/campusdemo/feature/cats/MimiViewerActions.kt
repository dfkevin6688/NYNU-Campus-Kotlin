package cn.nynu.campusdemo.feature.cats

import androidx.compose.ui.graphics.ImageBitmap

internal data class MimiViewerOriginal(val image: ImageBitmap, val bytes: ByteArray, val mimeType: String)
internal data class MimiViewerLike(val liked: Boolean, val likes: Int)
internal enum class MimiViewerFeature { Tag, Appeal, Admin }

internal data class MimiViewerActions(
    val loadOriginal: suspend (PublicAlbumSelection) -> MimiViewerOriginal?,
    val setLiked: suspend (PublicAlbumSelection, Boolean, Boolean) -> MimiViewerLike?,
    val openFeature: (PublicAlbumSelection, MimiViewerFeature) -> Boolean,
    val saveOriginal: (suspend (PublicAlbumSelection, MimiViewerOriginal) -> Boolean)? = null,
    val isAdmin: Boolean = false,
)
