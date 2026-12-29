package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** App-local display observation, not a reader or an access permit. */
internal data class MimiOldViewerFrame(
    val album: String, val visit: String, val viewer: String, val openedPhoto: String,
    val info: AlbumPageInfo,
)

internal fun readMimiOldViewerFrame(value: JSONObject?): MimiOldViewerFrame? {
    val row = value ?: return null
    val album = (row.opt("album") as? String)?.takeIf(::validPublicAlbumId) ?: return null
    val visit = (row.opt("visit") as? String)?.takeIf(::validPublicAlbumVisit) ?: return null
    val viewer = (row.opt("viewer") as? String)?.takeIf(::validPublicAlbumVisit) ?: return null
    val photo = (row.opt("openedPhoto") as? String)?.takeIf(::validPublicAlbumId) ?: return null
    val more = row.opt("hasMore") as? Boolean ?: return null
    val busy = row.opt("busy") as? Boolean ?: return null
    val retry = row.opt("retry") as? Boolean ?: return null
    return MimiOldViewerFrame(album,visit,viewer,photo,AlbumPageInfo(more,busy,retry))
}

/** The old renderer can confirm only a photo that the current native archive actually opened. */
internal class MimiOldViewerPaging<Source : Any> {
    data class Visit(val album: String, val visit: String, val viewer: String)
    private data class Opening<S>(
        val source: S, val revision: Long, val album: String, val visit: String, val photo: String,
    )
    private var opening: Opening<Source>? = null
    private var active: Visit? = null
    private var likeSerial = 0L
    // One local proof watermark for this viewer only. Neither a liked map nor a second cache write.
    private var lastLike: MimiOrdinaryLikeCompletion.Observation<Source>? = null

    @Synchronized fun offer(source: Source, revision: Long, album: PublicAlbum, action: String) {
        clear()
        val visit = album.visit ?: return
        val photo = album.photos.singleOrNull { it.oldViewerAction.isNotEmpty() && it.oldViewerAction == action } ?: return
        opening = Opening(source,revision,album.id,visit,photo.id)
    }

    private fun matches(source: Source, revision: Long, album: String?, visit: String?): Boolean {
        val entered = opening ?: return false
        return entered.source === source && entered.revision == revision &&
            entered.album == album && entered.visit == visit
    }

    @Synchronized fun showArchive(source: Source, revision: Long, album: PublicAlbum?) {
        // A duplicate detail snapshot may arrive before the promised viewer opens.
        if (active != null || !matches(source,revision,album?.id,album?.visit)) clear()
    }

    @Synchronized fun showViewer(source: Source, revision: Long, frame: MimiOldViewerFrame?): Boolean {
        val entered = opening
        if (frame == null || entered == null || !matches(source,revision,frame.album,frame.visit) ||
            entered.photo != frame.openedPhoto || active?.viewer?.let { it != frame.viewer } == true) {
            clear()
            return false
        }
        if (active == null) active = Visit(frame.album,frame.visit,frame.viewer)
        return true
    }

    @Synchronized fun current(source: Source, revision: Long, album: String): Visit? =
        active?.takeIf { matches(source,revision,album,it.visit) }

    @Synchronized fun prepareLikeWitness(
        source: Source, revision: Long, album: PublicAlbum?, generation: Long?, operation: String, body: String,
    ): MimiOrdinaryLikeCompletion<Source>? {
        if (album == null || generation == null) return null
        val viewer = current(source,revision,album.id) ?: return null
        if (viewer.visit != album.visit) return null
        // This is the target of the existing request, not the current position of a WebView swipe.
        val target = MimiOrdinaryLikeCompletion.targetPhoto(operation,body) ?: return null
        val photo = album.photos.singleOrNull { it.id == target } ?: return null
        return MimiOrdinaryLikeCompletion(++likeSerial,source,revision,generation,viewer,target,photo.thumbnail,photo.browse)
    }

    @Synchronized fun recordLike(
        observation: MimiOrdinaryLikeCompletion.Observation<Source>,
        source: Source, revision: Long, album: PublicAlbum?, generation: Long?,
    ): Boolean {
        val viewer = album?.let { current(source,revision,it.id) } ?: return false
        if (observation.request.serial <= (lastLike?.request?.serial ?: 0) ||
            !observation.request.belongsTo(source,revision,generation,viewer,album)) return false
        lastLike = observation
        return true
    }

    @Synchronized fun clear() {
        opening = null
        active = null
        lastLike = null
    }
}
