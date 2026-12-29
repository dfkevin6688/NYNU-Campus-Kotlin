package cn.nynu.campusdemo.feature.cats

import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/** A one-shot witness of the already-dispatched result, not a command, session, or gallery owner. */
internal class MimiOrdinaryLikeCompletion<Source : Any>(
    val serial: Long,
    private val source: Source,
    private val revision: Long,
    private val generation: Long,
    private val viewer: MimiOldViewerPaging.Visit,
    val target: String,
    private val thumbnail: String,
    private val derivative: String,
) {
    private val consumed = AtomicBoolean()

    data class Observation<S : Any>(
        val request: MimiOrdinaryLikeCompletion<S>,
        val liked: Boolean,
        val likes: Long,
    )

    /** Only immutable public result scalars cross from the transport callback to the UI turn. */
    fun receive(data: JSONObject?, error: String): Observation<Source>? {
        if (!consumed.compareAndSet(false,true) || error.isNotEmpty() || data == null) return null
        val liked = data.opt("liked") as? Boolean ?: return null
        val count = (data.opt("likes") as? Number)?.toDouble() ?: return null
        if (count < 0 || count >= 9_007_199_254_740_992.0 || count % 1.0 != 0.0) return null
        return Observation(this,liked,count.toLong())
    }

    fun belongsTo(
        source: Source, revision: Long, generation: Long?, viewer: MimiOldViewerPaging.Visit?,
        album: PublicAlbum?,
    ): Boolean {
        if (this.source !== source || this.revision != revision || this.generation != generation ||
            this.viewer !== viewer || album == null || !album.matchesPage(this.viewer.album,this.viewer.visit))
            return false
        val visible = album.photos.singleOrNull { it.id == target } ?: return false
        return visible.thumbnail == thumbnail && visible.browse == derivative
    }

    companion object {
        fun targetPhoto(operation: String, body: String): String? {
            if (operation != "catLike" || body.length !in 1..4096) return null
            // The original body goes to its original transport unmodified. No credential is retained here.
            return runCatching { (JSONObject(body).opt("photo_id") as? String)?.takeIf(::validPublicAlbumId) }.getOrNull()
        }
    }
}
