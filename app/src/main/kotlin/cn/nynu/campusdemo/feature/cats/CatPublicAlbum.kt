package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Existing public browse derivatives only. Never accept an original or private file route. */
internal class CatBrowseUrl(base: String) {
    private val origin = runCatching { URI(base.trimEnd('/') + "/media/") }.getOrNull()
        ?.takeIf { it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
            it.rawQuery == null && it.rawFragment == null }
    private val path = Regex("""browse/[A-Za-z0-9_.-]+\.webp""")

    fun publicUrl(value: String): String? {
        val root = origin ?: return null
        if (value.length !in 1..1024) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val rawPath = uri.rawPath.orEmpty()
        if (uri.scheme != root.scheme || uri.rawAuthority != root.rawAuthority || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null || !rawPath.startsWith(root.rawPath) ||
            !path.matches(rawPath.removePrefix(root.rawPath))) return null
        return value
    }
}

internal data class PublicAlbumPhoto(val id: String, val thumbnail: String, val browse: String, val caption: String,
    val oldViewerAction: String, val tileBadge: String = "", val tileLabel: String = "",
    val liked: Boolean? = null, val likes: Int? = null)

internal data class PublicAlbumSelection(val album: String, val photoId: String, val visit: String? = null)

// An already-rendered native gesture, not a JavaScript command or proof of a later WebView swipe.
internal data class NativePhotoGesture(
    val selection: PublicAlbumSelection,
    val thumbnail: String,
    val derivative: String,
)
internal data class AlbumPageInfo(val hasMore: Boolean, val busy: Boolean, val retryable: Boolean)

internal data class PublicAlbum(
    val id: String, val photos: List<PublicAlbumPhoto>, val info: AlbumPageInfo, val visit: String? = null,
    private val completeTiles: Boolean = false,
    // A confirmed old-viewer continuation can also carry these; catPage has no such fields yet.
    val total: Long? = null,
    val revision: String? = null,
) {
    // A partially understood compatibility frame must display the existing path, not a shortened grid.
    fun tiles(): List<PublicAlbumPhoto>? = photos.takeIf { completeTiles }
}

private val albumVisit = Regex("[0-9a-z]{6,48}:[1-9][0-9]{0,15}")
internal fun validPublicAlbumVisit(visit: String) = albumVisit.matches(visit)
private val publicId = Regex("[A-Za-z0-9_.-]{1,96}")
private val publicViewerAction = Regex("cat-ui-\\d+")
internal fun validPublicAlbumId(id: String) = publicId.matches(id) && id !in setOf(".", "..")

internal fun readPublicAlbum(page: JSONObject, browsePolicy: CatBrowseUrl): PublicAlbum? {
    if (page.optString("kind") != "detail") return null
    val id = page.optString("album").takeIf(::validPublicAlbumId) ?: return null
    val source = page.optJSONArray("photos") ?: return null
    if (source.length() > 4096) return null
    val photos = ArrayList<PublicAlbumPhoto>()
    val ids = HashSet<String>()
    for (index in 0 until source.length()) {
        val row = source.optJSONObject(index) ?: continue
        val media = (row.opt("key") as? String)?.takeIf { it.length <= 1200 }.orEmpty()
        val browse = (row.opt("browse") as? String)?.let(browsePolicy::publicUrl).orEmpty()
        val photo = (row.opt("photoId") as? String)?.takeIf(::validPublicAlbumId) ?: continue
        if (!ids.add(photo)) return null
        if (media.isBlank() && browse.isBlank()) continue
        val button = row.optJSONObject("button")
        val oldViewer = button?.optString("action")?.takeIf(publicViewerAction::matches).orEmpty()
        // A valid public derivative with a displayed thumbnail can open natively without a DOM button.
        // The original action remains a separate capability, never inferred or rebuilt.
        if (oldViewer.isEmpty() && (browse.isEmpty() || media.isBlank())) continue
        photos.add(PublicAlbumPhoto(photo,media,browse,row.optString("caption").take(160),oldViewer,
            row.optString("text"),button?.optString("text").orEmpty()))
    }
    val completeTiles = photos.size == source.length() && photos.indices.all { i ->
        val row = source.optJSONObject(i) ?: return@all false
        val display = photos[i]
        val button = row.optJSONObject("button")
        // Do not silently remove an old button or original tile affordance on a partially typed frame.
        display.thumbnail == row.optString("key") && (button == null || display.oldViewerAction.isNotEmpty()) &&
            display.tileBadge.length <= 160 && display.tileLabel.length <= 160
    }
    return PublicAlbum(id, photos, AlbumPageInfo(page.optBoolean("hasMore"), page.optBoolean("galleryBusy"),
        page.optBoolean("galleryRetry")), page.optString("visit").takeIf(::validPublicAlbumVisit),completeTiles)
}

internal fun PublicAlbum.selectCurrentPhoto(album: String, photoId: String, thumbnail: String): PublicAlbumSelection? {
    if (this.id != album) return null
    val row = photos.singleOrNull { it.id == photoId } ?: return null
    if (row.thumbnail != thumbnail) return null
    return PublicAlbumSelection(id, row.id, visit)
}

internal fun PublicAlbum.selectNativeCover(cover: String): PublicAlbumSelection? {
    val key = cover.substringBefore('|').takeIf { it.isNotBlank() } ?: return null
    val row = tiles()?.singleOrNull { it.thumbnail.substringBefore('|') == key } ?: return null
    return PublicAlbumSelection(id,row.id,visit)
}

internal fun PublicAlbum.selectCurrentCover(album: String, cover: String, visible: org.json.JSONArray?): PublicAlbumSelection? {
    val key = cover.substringBefore('|')
    if (this.id != album || key.isBlank() || visible == null || visible.length() > 4096) return null
    val matching = (0 until visible.length()).mapNotNull { index ->
        val current = visible.optJSONObject(index) ?: return@mapNotNull null
        val thumb = (current.opt("key") as? String).orEmpty()
        if (thumb.substringBefore('|') != key) return@mapNotNull null
        selectCurrentPhoto(album, current.optString("photoId"), thumb)
    }
    return matching.singleOrNull()
}

internal fun PublicAlbum.allowsCurrentDerivative(selection: PublicAlbumSelection, browse: String): Boolean =
    browse.isNotBlank() && findPhoto(selection)?.browse == browse

private fun PublicAlbum.findPhoto(selection: PublicAlbumSelection): PublicAlbumPhoto? =
    if (id != selection.album || visit != selection.visit) null
    else photos.singleOrNull { it.id == selection.photoId }

internal fun PublicAlbum.fullViewerAction(gesture: NativePhotoGesture): String? =
    findPhoto(gesture.selection)?.takeIf {
        it.thumbnail == gesture.thumbnail && it.browse == gesture.derivative
    }?.oldViewerAction?.takeIf { it.isNotBlank() &&
        photos.count { row -> row.oldViewerAction == it } == 1 }

internal fun PublicAlbum.matchesPage(album: String, shownVisit: String?): Boolean =
    id == album && visit == shownVisit

internal fun rebindPhoto(current: PublicAlbumSelection, album: PublicAlbum): Int? {
    if (!album.matchesPage(current.album,current.visit)) return null
    val seenIds = HashSet<String>(album.photos.size)
    for (row in album.photos) {
        if (!seenIds.add(row.id)) return null
    }
    val index = album.photos.indexOfFirst { it.id == current.photoId }
    return if (index >= 0) index else null
}

internal fun canRequestAnotherPage(viewerIndex: Int, loaded: Int, info: AlbumPageInfo): Boolean {
    if (loaded <= 0) return false
    if (viewerIndex != loaded - 1) return false
    return info.canRequestMore()
}

private fun AlbumPageInfo.canRequestMore(): Boolean = !busy && (hasMore || retryable)

internal fun PublicAlbum.canRequestPage(afterPhoto: String? = null): Boolean =
    if (afterPhoto == null) info.canRequestMore()
    else photos.lastOrNull()?.id == afterPhoto && canRequestAnotherPage(photos.lastIndex, photos.size, info)

private const val BROWSE_BUFFER_SIZE = 16 * 1024

internal suspend fun readBoundedBrowse(input: InputStream, maxBytes: Int): ByteArray? {
    require(maxBytes >= 0)
    val buffer = ByteArray(BROWSE_BUFFER_SIZE)
    val out = ByteArrayOutputStream(minOf(maxBytes, BROWSE_BUFFER_SIZE))
    var total = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val remaining = maxBytes - total
        val readLen = if (remaining >= BROWSE_BUFFER_SIZE) BROWSE_BUFFER_SIZE else remaining + 1
        val n = input.read(buffer, 0, readLen)
        if (n == -1) break
        if (n == 0) {
            val b = input.read()
            if (b == -1) break
            if (total >= maxBytes) return null
            out.write(b)
            total++
            continue
        }
        if (n > remaining) return null
        out.write(buffer, 0, n)
        total += n
    }
    return if (total == 0) null else out.toByteArray()
}
