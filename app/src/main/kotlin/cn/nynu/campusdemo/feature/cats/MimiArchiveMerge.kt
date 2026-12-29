package cn.nynu.campusdemo.feature.cats

/** Result of normalizing one wire row against the live row instance (same ID) at request start. */
internal class ArchiveNormalizedRow(val row: ArchiveRow, val keptLocalLike: Long?)

/** Result of applying one page to the previous ledger: rows plus the cursor to keep. */
internal class ArchiveMergeOutcome(val photos: List<ArchiveRow>, val nextCursor: String?)

/** Pure page-merge and row-normalization rules of the Mimi archive (no state, no side effects). */
internal object MimiArchiveMerge {

    /**
     * `normalizePhoto(wire, existing, startLikes)` for the Debug native line:
     *  - a local like confirmed after this read started is kept only for the same ID, thumbnail and
     *    browse image; the fresh caption/identities/unknownCats are still adopted;
     *  - otherwise wire `likes`/`liked` win, and a non-boolean `liked` is the unknown state
     *    (`likeUnconfirmed`), never a fabricated `false`;
     *  - an unchanged row keeps its instance (the identity the tickets and like markers rely on).
     */
    fun normalize(
        wire: ArchiveWirePhoto,
        existing: ArchiveRow?,
        startLikes: Long,
        localLikeSequence: Long?,
    ): ArchiveNormalizedRow {
        var keepLaterLike = false
        if (existing != null && localLikeSequence != null) {
            keepLaterLike = localLikeSequence > startLikes &&
                existing.thumbnail == wire.thumb && existing.browse == wire.browse
        }
        val likes = if (keepLaterLike) existing!!.likes else wire.likes
        val liked = if (keepLaterLike) existing!!.liked else wire.liked
        val likeUnconfirmed = !keepLaterLike && wire.liked == null
        val kept = if (keepLaterLike) localLikeSequence else null
        if (existing != null && existing.thumbnail == wire.thumb && existing.browse == wire.browse &&
            existing.caption == wire.caption && existing.likes == likes && existing.liked == liked &&
            existing.likeUnconfirmed == likeUnconfirmed &&
            existing.identities == wire.identities && existing.unknownCats == wire.unknownCats) {
            return ArchiveNormalizedRow(existing, kept)
        }
        val row = ArchiveRow(
            id = wire.id, thumbnail = wire.thumb, browse = wire.browse, caption = wire.caption,
            likes = likes, liked = liked, likeUnconfirmed = likeUnconfirmed,
            identities = wire.identities, unknownCats = wire.unknownCats,
        )
        return ArchiveNormalizedRow(row, kept)
    }

    /**
     * Applies one parsed page to [previous] rows. Returns `null` when the resulting ledger would
     * exceed [MimiArchiveLimits.MAX_PHOTOS] (caller settles the read as failed).
     */
    fun merge(
        previous: List<ArchiveRow>,
        incoming: List<ArchiveRow>,
        kind: ReadKind,
        append: Boolean,
        reset: Boolean,
        startTotal: Long?,
        startRevision: String?,
        hadNext: Boolean,
        currentNext: String?,
        serverTotal: Long,
        serverRevision: String?,
        serverNext: String?,
    ): ArchiveMergeOutcome? {
        val hasNext = serverNext != null
        val sameFirst = isSameFirstPage(
            previous, incoming, kind, reset, startTotal, startRevision, serverTotal, serverRevision,
        )
        val keepTail = if (!reset && !append && kind == ReadKind.OPEN) {
            cachedTail(previous, incoming, startRevision, serverRevision, serverNext)
        } else null
        val photos: List<ArchiveRow> = when {
            reset -> deduplicated(incoming)
            append -> appendRows(previous, incoming)
            keepTail != null -> keepTail
            sameFirst && hasNext -> previous
            else -> deduplicated(incoming)
        }
        if (photos.size > MimiArchiveLimits.MAX_PHOTOS) return null
        val updateCursor = append || !sameFirst || !hasNext || !hadNext
        val next = if (updateCursor) serverNext else currentNext
        return ArchiveMergeOutcome(photos, next)
    }

    /** `sameFirstPage` compares by row identity: only completely unchanged rows count as the same page. */
    fun isSameFirstPage(
        previous: List<ArchiveRow>,
        incoming: List<ArchiveRow>,
        kind: ReadKind,
        reset: Boolean,
        startTotal: Long?,
        startRevision: String?,
        serverTotal: Long,
        serverRevision: String?,
    ): Boolean {
        if (reset || kind == ReadKind.REFRESH) return false
        if (startTotal != serverTotal || incoming.isEmpty()) return false
        if (!startRevision.isNullOrEmpty() && startRevision != serverRevision) return false
        for (index in incoming.indices) {
            if (index >= previous.size || incoming[index] !== previous[index]) return false
        }
        return true
    }

    /**
     * Same-revision cached tail (`rehydratePublicTail` / `MimiArchiveReadPlan` keepTail): only an
     * open, non-append first page whose incoming rows are the exact id/thumb/browse prefix of the
     * live rows, with the same non-empty revision and a next cursor, keeps the old rows behind it.
     */
    fun cachedTail(
        previous: List<ArchiveRow>,
        incoming: List<ArchiveRow>,
        oldRevision: String?,
        serverRevision: String?,
        next: String?,
    ): List<ArchiveRow>? {
        if (oldRevision.isNullOrEmpty() || oldRevision != serverRevision || next == null) return null
        if (incoming.isEmpty() || previous.size <= incoming.size) return null
        for (index in incoming.indices) {
            val old = previous[index]
            val fresh = incoming[index]
            if (old.id != fresh.id || old.thumbnail != fresh.thumbnail || old.browse != fresh.browse) return null
        }
        return incoming + previous.subList(incoming.size, previous.size)
    }

    /** JS model path: a non-append replacement keeps the first occurrence of every incoming ID. */
    fun deduplicated(rows: List<ArchiveRow>): List<ArchiveRow> {
        val seen = HashSet<String>(rows.size * 2)
        val out = ArrayList<ArchiveRow>(rows.size)
        for (row in rows) if (seen.add(row.id)) out.add(row)
        return out
    }

    /** `append === true`: existing IDs are refreshed by the latest reply row; new IDs keep first occurrence. */
    fun appendRows(previous: List<ArchiveRow>, incoming: List<ArchiveRow>): List<ArchiveRow> {
        val previousIds = HashSet<String>(previous.size * 2)
        for (row in previous) previousIds.add(row.id)
        val latest = HashMap<String, ArchiveRow>(incoming.size * 2)
        for (row in incoming) latest[row.id] = row
        val added = ArrayList<ArchiveRow>()
        val seen = HashSet<String>()
        for (row in incoming) if (row.id !in previousIds && seen.add(row.id)) added.add(row)
        return previous.map { row -> latest[row.id] ?: row } + added
    }
}
