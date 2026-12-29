package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Result routing identity only. It cannot authorize, change or assemble a service request. */
internal class MimiFirstGalleryReply<Page : Any>(private val origin: Page, private val revision: Long) {
    fun owns(current: Page?, currentRevision: Long, allowed: Boolean): Boolean =
        allowed && origin === current && revision == currentRevision

    companion object {
        private fun packet(body: String): JSONObject? =
            if (body.length in 1..4096) runCatching { JSONObject(body) }.getOrNull() else null

        fun existingAlbum(body: String): String? =
            (packet(body)?.opt("cat_id") as? String)?.takeIf(::validPublicAlbumId)

        fun existingContinuation(body: String): MimiOrdinaryContinuation.Wire? {
            val args = packet(body) ?: return null
            val album = (args.opt("cat_id") as? String)?.takeIf(::validPublicAlbumId) ?: return null
            if (args.opt("limit") != 12) return null
            val before = (args.opt("before") as? String)?.takeIf { opaque(it,1024) } ?: return null
            val revision = (args.opt("revision") as? String)?.takeIf { opaque(it,256) } ?: return null
            return MimiOrdinaryContinuation.Wire(album,before,revision)
        }

        private fun opaque(value: String, maximum: Int): Boolean =
            value.length <= maximum && value.isNotBlank() && value.none { it.code < 32 || it.code == 127 }

        fun isExistingFirstPage(body: String): Boolean {
            val args = packet(body) ?: return false
            val cat = args.opt("cat_id") as? String ?: return false
            return validPublicAlbumId(cat) && !args.has("before") && !args.has("revision") && args.opt("limit") == 6
        }
    }
}
