package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Prepared by the currently rendered ordinary archive; valid only with its host and persisted lease. */
internal data class MimiArchiveFollow(
    val album: String, val visit: String, val control: String, val lease: String, val followed: Boolean,
) {
    companion object {
        private val command = Regex("cat-local-follow-([0-9a-f]{32})-([1-9][0-9]{0,15})")
        private val notesLease = Regex("[1-9][0-9]{0,18}:[1-9][0-9]{0,18}")

        fun fromPage(page: JSONObject): MimiArchiveFollow? {
            if (page.opt("kind") != "detail") return null
            val album = (page.opt("album") as? String)?.takeIf(::validPublicAlbumId) ?: return null
            val visit = (page.opt("visit") as? String)?.takeIf(::validPublicAlbumVisit) ?: return null
            val data = page.optJSONObject("follow") ?: return null
            val control = (data.opt("action") as? String)?.takeIf(command::matches) ?: return null
            val lease = (data.opt("lease") as? String)?.takeIf(notesLease::matches) ?: return null
            val followed = data.opt("before") as? Boolean ?: return null
            return MimiArchiveFollow(album,visit,control,lease,followed)
        }

        fun serialFor(control: String): Pair<String,Long>? {
            val value = command.matchEntire(control) ?: return null
            return value.groupValues[1] to value.groupValues[2].toLong()
        }
    }
}

/** Per actual WebView document. Only existing explicit buttons get called; never auto-retry a lost CAS. */
internal class MimiArchiveFollowClaims {
    private val spent = LinkedHashMap<String,Long>()

    fun claim(offer: MimiArchiveFollow, current: PublicAlbum?): Boolean {
        if (current?.matchesPage(offer.album,offer.visit) != true) return false
        val (doc,serial) = MimiArchiveFollow.serialFor(offer.control) ?: return false
        val previous = spent[doc]
        if (previous != null && serial <= previous || previous == null && spent.size >= 32) return false
        spent[doc] = serial
        return true
    }
}
