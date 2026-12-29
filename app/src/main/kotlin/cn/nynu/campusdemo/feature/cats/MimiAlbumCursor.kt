package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Accepted only from the ordinary native gallery response, never from disk or a caller. */
internal class MimiAlbumCursor private constructor(
    val before: String, val serverRevision: String, val cacheGeneration: Long,
) {
    sealed interface Result {
        data class More(val cursor: MimiAlbumCursor) : Result
        data object End : Result
        data object InvalidContinuation : Result
        data object ContradictoryPage : Result
    }

    companion object {
        fun fromReply(data: JSONObject, prior: MimiAlbumCursor?, generation: Long): Result {
            val rawRevision = data.opt("photo_revision") as? String
            val rev = rawRevision?.takeIf { opaque(it, 256) }
            val terminal = data.has("next_cursor") && data.isNull("next_cursor")
            if (prior != null) {
                val append = data.opt("append") as? Boolean ?: return Result.ContradictoryPage
                if (rev == null) {
                    // The documented existing provider resets a removed album to an explicit, empty terminal page.
                    val emptyReset = !append && rawRevision == "" && terminal &&
                        data.optJSONArray("photos")?.length() == 0 && (data.opt("total") as? Number)?.toDouble() == 0.0
                    return if (emptyReset) Result.End else Result.ContradictoryPage
                }
                if (append && rev != prior.serverRevision) return Result.ContradictoryPage
            }
            if (terminal) return Result.End
            val before = (data.opt("next_cursor") as? String)?.takeIf { opaque(it, 1024) } ?: return Result.InvalidContinuation
            if (rev == null || prior != null && prior.before == before && prior.serverRevision == rev)
                return Result.InvalidContinuation
            return Result.More(MimiAlbumCursor(before, rev, generation))
        }

        private fun opaque(value: String, max: Int) =
            value.length in 1..max && value.isNotBlank() && value.none { it.code < 32 || it.code == 127 }
    }
}
