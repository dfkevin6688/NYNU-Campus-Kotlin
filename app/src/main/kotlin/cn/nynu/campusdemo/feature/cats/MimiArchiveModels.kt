package cn.nynu.campusdemo.feature.cats

/** Mimi archive data model and ticket types (extracted from MimiArchiveOwner; single state owner remains there). */
enum class ReadKind { OPEN, REFRESH, CONTINUATION }

/** Public-safe identity mark, mirroring `NativeCatAlbumCache.publicSnapshot`/`albumDto`. */
data class ArchiveIdentity(
    val catId: String,
    val name: String,
    val x: Double? = null,
    val y: Double? = null,
)

/**
 * One photo row of the live archive. `thumbnail` is the raw wire `thumb` (the JS row field `url`),
 * never a `url|local` display key: projections compose the existing public key form (`url + "|"`,
 * gallery rows have no local portrait fallback; the `url|local` form only appears on catalogue
 * cover keys, which are not archive-owned). `liked == null` together with `likeUnconfirmed == true`
 * is the unknown state; a confirmed row always has a boolean `liked`.
 */
data class ArchiveRow(
    val id: String,
    val thumbnail: String,
    val browse: String,
    val caption: String,
    val likes: Long,
    val liked: Boolean?,
    val likeUnconfirmed: Boolean,
    val identities: List<ArchiveIdentity> = emptyList(),
    val unknownCats: Boolean = false,
)

/**
 * Host-owned display facts for one row, supplied at projection time from the old page's current
 * DOM/`catPage` snapshot. The owner never invents or stores these:
 *  - `oldViewerAction`: the old page's `cat-ui-N` action, or empty when no old button was observed.
 *  - `tileBadge`: the row `text` (e.g. `新增 · ♥ 3`) shown on native tiles.
 *  - `tileLabel`: the button `text` (e.g. `第 2 张`) used as the tile accessibility label.
 */
data class ArchiveOverlay(
    val oldViewerAction: String = "",
    val tileBadge: String = "",
    val tileLabel: String = "",
)

/** One in-flight read of the active archive; single-use and only valid while it is the active read. */
class ReadTicket internal constructor(
    val kind: ReadKind,
    val album: String,
    val visit: String,
    val generation: Long,
    internal var startRevision: String?,
    internal var startCursor: String?,
    internal var startTotal: Long?,
    internal val startLikes: Long,
) {
    /** Value the old ledger stores in `galleryError` when this read fails/timeouts ("open"/"refresh"/"more"). */
    val mode: String get() = when (kind) {
        ReadKind.OPEN -> "open"
        ReadKind.REFRESH -> "refresh"
        ReadKind.CONTINUATION -> "more"
    }
}

/** One-shot witness for an old-viewer like request on a specific, confirmed row instance. */
class ViewerLikeTicket internal constructor(
    val album: String,
    val visit: String,
    val generation: Long,
    internal val revision: String?,
    internal val row: ArchiveRow,
) {
    val photoId: String get() = row.id
}
