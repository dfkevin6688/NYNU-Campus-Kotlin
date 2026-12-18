package cn.nynu.campusdemo

import java.util.IdentityHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-memory owner of the one currently visible Mimi archive ("完整档案").
 *
 * This is the pure-Kotlin translation of the ledger that Debug used to keep in
 * `cats-detail.js` (`state.gallery*` / `state.serverNotes` / `committedLikes` / `viewerLikeTickets`)
 * plus the local effects of `cats-viewer.js` (confirmed like, confirmed delete) and the note write of
 * `cats-edit.js` (`catAdmin` update). It owns archive facts only:
 *
 *  - no request, no SQLite/IndexedDB access, no permission or admin decision, no image decode, no
 *    DOM, no JS interface, no second gallery. Every mutation is a *confirmed* result handed in by the
 *    caller under the existing ownership rules; invalid, stale or unknown input returns `false`/`null`
 *    and leaves the state untouched (a malformed reply of the active read is a failed read, see below).
 *  - one session at a time: [enter] binds the album, the entry `visit` and the cache generation. A
 *    different album, a different generation, [retire] or [clear] ends the session, so in-flight tickets
 *    and late replies can neither write nor revive the old archive. Re-entering the same album and
 *    generation with a new visit keeps the visible rows/cursor (the old page reuses them) but expires
 *    every old ticket.
 *  - writes are serialized ([Synchronized]); read tickets and viewer-like tickets are single-use.
 *
 * Source correspondence (all in the Debug native line):
 *  - `seedFromPublicCache`            <- `readGalleryCache` + `fetchGallery` cache seed: old rows are
 *                                        read-only, `likeUnconfirmed = true`, no cursor is trusted.
 *  - `beginFirstPage`/`applyFirstPage` <- `fetchGallery` mode "open"/"refresh" + `commitGalleryCompletion`:
 *                                        same-revision first page keeps the cached public tail, append
 *                                        dedups and refreshes same IDs, refresh/reset never stitch old rows.
 *  - `beginContinuation`/`applyContinuation` <- `fetchGallery` mode "more": `append === true` merges,
 *                                        a non-append reply is reset-like (same first page may keep the
 *                                        ledger; otherwise replaces it).
 *  - `applyReset`                     <- explicit replacement (reset/refresh): never keeps the old tail.
 *  - `beginViewerLike`/`cancelViewerLike`/`applyViewerLikeConfirmed` <- `beginViewerLike` /
 *                                        `cancelViewerLike` / `commitViewerLike`: same row instance,
 *                                        media, revision and generation, explicit boolean `liked` and a
 *                                        non-negative safe-integer `likes`; the later local like is
 *                                        protected from earlier reads (`committedLikes`).
 *  - `applyDeleteConfirmed`           <- `deleteViewerPhoto` local effect: drop row, decrement total,
 *                                        clear cursor, retire the in-flight read (the host still runs
 *                                        the existing refresh, preview-cache cleanup and notice).
 *  - `applyNoteConfirmed`             <- `saveAdminNote` success (`catAdmin` update note): only the
 *                                        archive note; catalogue description and the call stay in JS.
 *  - `snapshot`/`toJson`              <- `archiveSnapshot` read shape (plus owner identity), consumed by
 *                                        the old viewer/paging (`readArchive`), `profile()` and `viewerPaging`.
 *  - `toProfilePhotos`                <- `profile()` `photos` rows (`key/photoId/browse/caption/text/button`).
 *  - `toPublicAlbum`                  <- `readPublicAlbum(profile())`: the same fields through the same
 *                                        reader, so `completeTiles`/`tiles()` and the compatibility
 *                                        fallback mean exactly what they mean today.
 *  - `toPublicCacheJson`              <- `writeGalleryCache`'s public row (`cat_id`, `total`, `revision`,
 *                                        `note`, public photos only), ready for one
 *                                        [NativeCatAlbumCache.publicSnapshot] CAS write.
 *
 * Not produced by the owner (host/JS display facts, never guessed):
 *  - the old page's per-render actions (`cat-ui-N` / `cat-view-N`), tile badge text (e.g. `新增 · ♥ 3`)
 *    and tile label (`第 N 张`). They are passed to [toProfilePhotos]/[toPublicAlbum] as
 *    [ArchiveOverlay] keyed by photo ID, read from the current DOM/`catPage` snapshot. With no overlay
 *    a row simply has no old button; a valid public thumbnail+browse still opens natively.
 *  - `detailNewCount` ("新增"), cover key, follow state, vote/upload/admin controls, `serverPhotoCount`
 *    on the catalogue row, pre-decode completion and preview/full image caches.
 *
 * Next-step host wiring (order only; the existing owner of each step stays as is):
 *  1. Opening an archive: `enter(album, visit, cacheGeneration)`.
 *  2. Open first page: `beginFirstPage()` -> (optional SQLite read -> `seedFromPublicCache(cache)`;
 *     allowed while this open read is still in flight and no data exists yet) -> send the original
 *     request -> (if the reply replaces changed thumbnails, wait for the existing pre-decode and only
 *     then) `applyFirstPage(ticket, reply)`. Prefetch merge is the same recipe: seed from the album's
 *     public cache, then apply the ordinary first-page reply (the server sends no cursor, so `append`
 *     is false); a prefetch that does not become visible may simply be cancelled with `cancelRead`.
 *     Failure: `failRead(ticket)`; a prefetch failure may use `cancelRead(ticket)` to avoid an error.
 *  3. Continuation: `beginContinuation()` (only when `snapshot().next != null`) -> request ->
 *     `applyContinuation(ticket, reply)`. A reset-like non-append reply is accepted there; a host that
 *     already knows the reply is a forced reset (e.g. retry/refresh) may call `applyReset` instead.
 *  4. Refresh: `beginRefresh()` -> request -> `applyFirstPage` (or `applyReset`). Refresh never keeps the
 *     old tail without wire `append: true`.
 *  5. Old viewer like: confirm the same photo/media/generation via `beginViewerLike` before the existing
 *     request; after the original promise resolves with a boolean `liked` and integer `likes` call
 *     `applyViewerLikeConfirmed(ticket, reply.opt("likes"), reply.opt("liked"))`; `true` means the row
 *     changed and one SQLite save is due. `cancelViewerLike` in the `finally` path is a no-op once
 *     committed and keeps the JS one-shot behaviour. Unknown rows (`likeUnconfirmed` or no boolean
 *     `liked`) cannot start a like.
 *  6. Admin delete/detach success: after the original confirmed success branch (and only when the
 *     captured cache generation still matches) call `applyDeleteConfirmed(album, visit, generation,
 *     photoId)`; `true` -> one SQLite save + the existing refresh. The host keeps catalog/preview/notice
 *     effects.
 *  7. Admin note success: `applyNoteConfirmed(album, visit, generation, note)`; the existing
 *     `catAdmin` call, validation and catalogue-row update stay in the old path for now.
 *  8. Rendering: `snapshot()` (old viewer/paging/profile), `toProfilePhotos(...)`, `toPublicAlbum(...)`;
 *     overlay the host's current `oldViewerAction`/`tileBadge`/`tileLabel` by photo ID. SQLite writer:
 *     `toPublicCacheJson()` -> `NativeCatAlbumCache.publicSnapshot(album, raw)` -> one CAS save.
 *  9. Cache clear: after the existing confirmed clear begins (old generation already incremented and
 *     old reads retired) call `cacheGenerationChanged(newGeneration)` and/or `clear()`; whichever is
 *     called, old tickets/replies are rejected. Leaving/switching: `retire()` (or `enter` the next
 *     archive). A new generation requires a new `enter(..., newGeneration)`.
 *
 * Deliberate boundaries vs. the JS ledger (kept small and test-pinned):
 *  - rows are held as typed immutable facts; `photo_id` must be a valid public album id and rows
 *    without a usable string `thumb` are ignored exactly like `reply.photos.filter(item => item.thumb)`.
 *    Any other row carrying a thumb but invalid/malformed fields makes the whole reply malformed
 *    (failed read) instead of silently shrinking the gallery; a truthy non-string cursor is malformed too.
 *  - `caption` is capped at 160 at the owner boundary (`readPublicAlbum`/`profile()` already cap at 160;
 *    SQLite `publicSnapshot` could retain up to 900, so a >160 caption persisted earlier is truncated on
 *    seed). `likes` and `total` are safe non-negative integers at the projection boundary; fractional or
 *    out-of-safe-range wire numbers fall back to 0 (JS would keep the raw number).
 *  - identity marks are kept public-safe (`cat_id`, `name`, optional 0..1 `x`/`y`, at most 32), the same
 *    filter `NativeCatAlbumCache.publicSnapshot` applies; old viewer display only needs name/cat_id.
 *  - `note` is `null` until a reply/edit sets it, so the old `serverNotes[cat.id] ?? cat.description`
 *    fallback survives in `snapshot()`; after any authoritative reply it is a string (possibly empty).
 *  - prefetching another (not yet visible) album and the join bookkeeping are not modelled: the owner
 *    holds the visible archive; the merge rule itself is the seed + first-page recipe above.
 */
internal class MimiArchiveOwner {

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

    private class Session(
        val album: String,
        var visit: String,
        val generation: Long,
    ) {
        var photos: List<ArchiveRow> = emptyList()
        var total: Long? = null
        var nextCursor: String? = null
        var revision: String? = null
        var note: String? = null
        var error: String = ""
        var busy: Boolean = false
        var loading: Boolean = false
        var initialized: Boolean = false
        var active: ReadTicket? = null
    }

    private var session: Session? = null
    private var generationFloor: Long = 0L
    private var ticketSerial: Long = 0L
    private var likeSerial: Long = 0L

    // JS `committedLikes`: row instance -> local like commit sequence. Identity keyed on purpose: a
    // refreshed/replaced row is a different instance, exactly like the JS WeakMap entries.
    private val committedLikes = IdentityHashMap<ArchiveRow, Long>()

    // JS `viewerLikeTickets`: row instance -> its current ticket. A new ticket for the same row
    // supersedes the old one; the retired row's offer cannot commit.
    private val likeTickets = IdentityHashMap<ArchiveRow, ViewerLikeTicket>()

    // ---------------------------------------------------------------------------------------------
    // Session / ownership
    // ---------------------------------------------------------------------------------------------

    /**
     * Binds the owner to one explicit archive entry (album + visit + cache generation).
     *
     * `true` means the owner is now on that entry:
     *  - same album + visit + generation: no-op (`true`);
     *  - same album + generation, new visit: rows, cursor, revision, note and like markers stay (the old
     *    page reuses them), read state/error reset and every ticket of the old visit expires;
     *  - another album or another generation: the previous archive is retired and a fresh empty one
     *    starts (old rows/tickets can neither write nor revive);
     *  - no session (first call, after `retire`/`clear`): a fresh session starts.
     *
     * `false` (no state change) for an invalid album/visit/generation or a generation older than the
     * already observed cache generation.
     */
    @Synchronized fun enter(album: String, visit: String, cacheGeneration: Long): Boolean {
        if (!validPublicAlbumId(album) || !validPublicAlbumVisit(visit)) return false
        if (cacheGeneration < 0 || cacheGeneration < generationFloor) return false
        generationFloor = maxOf(generationFloor, cacheGeneration)
        val current = session
        if (current != null && current.album == album && current.generation == cacheGeneration) {
            if (current.visit == visit) return true
            // A new entry visit for the same archive: old tickets (read and like) carry the old visit
            // and are rejected; the visible rows and cursor are kept until the new visit's read settles.
            current.visit = visit
            current.active = null
            current.busy = false
            current.loading = false
            current.error = ""
            return true
        }
        endSession()
        session = Session(album, visit, cacheGeneration)
        return true
    }

    /** Leaving/switching the visible archive. Old tickets/replies can no longer write or revive anything. */
    @Synchronized fun retire(): Boolean {
        val had = session != null
        endSession()
        return had
    }

    /**
     * Confirmed cache clear. Only the existing confirmed clear flow may call this; the owner does not
     * check `cacheClearing` and does not clear any store. `true` when an archive was dropped.
     */
    @Synchronized fun clear(): Boolean {
        val had = session != null
        endSession()
        return had
    }

    /**
     * Observes a confirmed cache-generation change. An active archive of another generation is retired
     * immediately (old replies carry the old generation and the old session, so they are rejected and
     * cannot revive anything); an older generation is ignored. Returns `true` when an archive was retired.
     */
    @Synchronized fun cacheGenerationChanged(generation: Long): Boolean {
        if (generation < 0 || generation < generationFloor) return false
        generationFloor = generation
        val current = session ?: return false
        if (current.generation == generation) return false
        endSession()
        return true
    }

    private fun endSession() {
        session = null
        committedLikes.clear()
        likeTickets.clear()
    }

    // ---------------------------------------------------------------------------------------------
    // Read tickets
    // ---------------------------------------------------------------------------------------------

    /** Starts an open first-page read. `null` when there is no active archive or a read is in flight. */
    @Synchronized fun beginFirstPage(): ReadTicket? = beginRead(ReadKind.OPEN)

    /** Starts an authoritative refresh read (replacement; never keeps an old tail without wire append). */
    @Synchronized fun beginRefresh(): ReadTicket? = beginRead(ReadKind.REFRESH)

    /** Starts a continuation. `null` unless the active archive currently has an opaque next cursor. */
    @Synchronized fun beginContinuation(): ReadTicket? = beginRead(ReadKind.CONTINUATION)

    /**
     * Starts the one in-flight read of the active archive (`galleryBusy`/`galleryLoading` become true,
     * the previous error is cleared). The ticket records the basis the completion gate checks:
     * revision, cursor, total and the local-like sequence at request start.
     */
    @Synchronized fun beginRead(kind: ReadKind): ReadTicket? {
        val current = session ?: return null
        if (current.active != null || current.busy || current.loading) return null
        if (kind == ReadKind.CONTINUATION && current.nextCursor == null) return null
        val ticket = ReadTicket(
            kind = kind, album = current.album, visit = current.visit, generation = current.generation,
            startRevision = current.revision, startCursor = current.nextCursor, startTotal = current.total,
            startLikes = likeSerial,
        )
        current.active = ticket
        current.busy = true
        current.loading = true
        current.error = ""
        return ticket
    }

    /**
     * Settles the active read as failed/timeout: rows stay as they are, `error` becomes the read's mode
     * (`open`/`refresh`/`more`, retryable) and `busy`/`loading` stop. Stale tickets return `false`.
     */
    @Synchronized fun failRead(ticket: ReadTicket?): Boolean {
        val current = session ?: return false
        if (ticket == null || current.active !== ticket) return false
        current.active = null
        current.busy = false
        current.loading = false
        current.error = ticket.mode
        return true
    }

    /** Settles the active read without recording an error (e.g. a prefetch that will not become visible). */
    @Synchronized fun cancelRead(ticket: ReadTicket?): Boolean {
        val current = session ?: return false
        if (ticket == null || current.active !== ticket) return false
        current.active = null
        current.busy = false
        current.loading = false
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Reply commits
    // ---------------------------------------------------------------------------------------------

    /**
     * Commits a first-page reply for an OPEN or REFRESH ticket (mirrors `fetchGallery` for mode
     * "open"/"refresh"). Wire `append === true` always merges as an append, like the JS code; a
     * non-append OPEN reply of the same revision whose rows are a prefix of the live rows keeps the
     * cached public tail when it carries a next cursor; a REFRESH reply never keeps the old tail.
     *
     * Returns `true` when the reply was applied. Invalid/stale tickets return `false` without touching
     * state. A current ticket with a malformed reply fails the read (`error = mode`, rows unchanged).
     */
    @Synchronized fun applyFirstPage(ticket: ReadTicket?, reply: JSONObject?): Boolean {
        val current = session ?: return false
        if (!isCurrentRead(current, ticket)) return false
        if (ticket!!.kind == ReadKind.CONTINUATION) return false
        return commitRead(current, ticket, reply, reset = false)
    }

    /**
     * Commits a continuation reply for a CONTINUATION ticket (mirrors `fetchGallery` mode "more"):
     * `append === true` refreshes existing IDs in place and appends new IDs once (first occurrence);
     * a non-append reply is reset-like and replaces the rows unless it exactly reproduces the current
     * first page together with a next cursor (the existing same-first-page rule).
     */
    @Synchronized fun applyContinuation(ticket: ReadTicket?, reply: JSONObject?): Boolean {
        val current = session ?: return false
        if (!isCurrentRead(current, ticket)) return false
        if (ticket!!.kind != ReadKind.CONTINUATION) return false
        return commitRead(current, ticket, reply, reset = false)
    }

    /**
     * Commits a reply as an explicit reset/replacement for the active read of any kind: rows become the
     * deduplicated incoming page (the old tail is never stitched), the cursor becomes the reply's next
     * cursor, and total/revision/note are adopted. A late confirmed local like of the same photo and
     * media still survives the merge (the existing `committedLikes` rule). An append reply is not a
     * reset: the call returns `false` and leaves the read active for `applyFirstPage`/`applyContinuation`.
     */
    @Synchronized fun applyReset(ticket: ReadTicket?, reply: JSONObject?): Boolean {
        val current = session ?: return false
        if (!isCurrentRead(current, ticket)) return false
        if (reply != null && reply.opt("append") == true) return false
        return commitRead(current, ticket!!, reply, reset = true)
    }

    private fun isCurrentRead(current: Session, ticket: ReadTicket?): Boolean =
        ticket != null && current.active === ticket && ticket.album == current.album &&
            ticket.visit == current.visit && ticket.generation == current.generation

    private fun failActive(current: Session, ticket: ReadTicket): Boolean {
        if (current.active !== ticket) return false
        current.active = null
        current.busy = false
        current.loading = false
        current.error = ticket.mode
        return false
    }

    private fun commitRead(current: Session, ticket: ReadTicket, reply: JSONObject?, reset: Boolean): Boolean {
        // The existing completion gate: a reply is only accepted against the revision and cursor the
        // request started from (the seed step may have rebased them for an open first page). A moved
        // basis settles this read without an error and drops the reply.
        if (current.revision != ticket.startRevision || current.nextCursor != ticket.startCursor) {
            current.active = null
            current.busy = false
            current.loading = false
            return false
        }
        val parsed = parseReply(reply) ?: return failActive(current, ticket)
        if (reset && parsed.append) return false
        val previous = current.photos
        val oldById = HashMap<String, ArchiveRow>(previous.size * 2)
        for (row in previous) oldById[row.id] = row
        // `normalizePhoto(row, oldById.get(row.photo_id), startLikes)`: the basis is the live ledger
        // (like a confirmed viewer like or a prior binding), never a stale array captured before await.
        val incoming = parsed.photos.map { wire -> normalize(wire, oldById[wire.id], ticket.startLikes) }
        val mode = ticket.kind
        val append = parsed.append
        val hasNext = parsed.next != null
        val hadNext = current.nextCursor != null
        // `sameFirstPage` compares by row identity, i.e. only rows the wire left completely unchanged
        // (including "unknown like" and no later local like) count as the same first page.
        val sameFirst = !reset && mode != ReadKind.REFRESH && parsed.total == ticket.startTotal &&
            incoming.isNotEmpty() &&
            (ticket.startRevision.isNullOrEmpty() || ticket.startRevision == parsed.revision) &&
            incoming.indices.all { it < previous.size && incoming[it] === previous[it] }
        val keepTail = if (!reset && !append && mode == ReadKind.OPEN)
            cachedTail(previous, incoming, ticket.startRevision, parsed.revision, parsed.next) else null
        val photos: List<ArchiveRow> = when {
            reset -> deduplicated(incoming)
            append -> {
                val previousIds = HashSet<String>(previous.size * 2)
                for (row in previous) previousIds.add(row.id)
                // Existing IDs are refreshed by the latest reply row; a new ID keeps its first occurrence.
                val latest = HashMap<String, ArchiveRow>(incoming.size * 2)
                for (row in incoming) latest[row.id] = row
                val added = ArrayList<ArchiveRow>()
                val seen = HashSet<String>()
                for (row in incoming) if (row.id !in previousIds && seen.add(row.id)) added.add(row)
                previous.map { row -> latest[row.id] ?: row } + added
            }
            keepTail != null -> keepTail
            sameFirst && hasNext -> previous
            else -> deduplicated(incoming)
        }
        if (photos.size > MAX_PHOTOS) return failActive(current, ticket)
        // `updateCursor = append || !sameFirst || !hasNext || !hadNext` (catGalleryMerge/MimiArchiveReadPlan).
        val updateCursor = append || !sameFirst || !hasNext || !hadNext
        val next = if (updateCursor) parsed.next else current.nextCursor
        current.photos = photos
        current.total = parsed.total
        current.nextCursor = next
        current.revision = parsed.revision
        current.note = parsed.note
        current.error = ""
        current.busy = false
        current.loading = false
        current.active = null
        current.initialized = true
        pruneCommittedLikes(current)
        return true
    }

    /**
     * Same-revision cached tail (`rehydratePublicTail` / `MimiArchiveReadPlan` keepTail): only an
     * open, non-append first page whose incoming rows are the exact id/thumb/browse prefix of the live
     * rows, with the same non-empty revision and a next cursor, keeps the old rows behind the prefix.
     */
    private fun cachedTail(
        previous: List<ArchiveRow>, incoming: List<ArchiveRow>,
        oldRevision: String?, serverRevision: String?, next: String?,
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
    private fun deduplicated(rows: List<ArchiveRow>): List<ArchiveRow> {
        val seen = HashSet<String>(rows.size * 2)
        val out = ArrayList<ArchiveRow>(rows.size)
        for (row in rows) if (seen.add(row.id)) out.add(row)
        return out
    }

    /**
     * `normalizePhoto(wire, existing, startLikes)` for the Debug native line:
     *  - a local like confirmed after this read started is kept only for the same ID, thumbnail and
     *    browse image; the fresh caption/identities/unknownCats are still adopted;
     *  - otherwise wire `likes`/`liked` win, and a non-boolean `liked` is the unknown state
     *    (`likeUnconfirmed`), never a fabricated `false`;
     *  - an unchanged row keeps its instance (the identity the tickets and like markers rely on).
     */
    private fun normalize(wire: WirePhoto, existing: ArchiveRow?, startLikes: Long): ArchiveRow {
        val localSequence = existing?.let { committedLikes[it] }
        val keepLaterLike = localSequence != null && localSequence > startLikes &&
            existing.thumbnail == wire.thumb && existing.browse == wire.browse
        val likes = if (keepLaterLike) existing.likes else wire.likes
        val likeUnconfirmed = !keepLaterLike && wire.liked == null
        val liked = if (keepLaterLike) existing.liked else wire.liked
        if (existing != null && existing.thumbnail == wire.thumb && existing.browse == wire.browse &&
            existing.caption == wire.caption && existing.likes == likes && existing.liked == liked &&
            existing.likeUnconfirmed == likeUnconfirmed && existing.unknownCats == wire.unknownCats &&
            existing.identities == wire.identities) return existing
        val row = ArchiveRow(
            id = wire.id, thumbnail = wire.thumb, browse = wire.browse, caption = wire.caption,
            likes = likes, liked = liked, likeUnconfirmed = likeUnconfirmed,
            identities = wire.identities, unknownCats = wire.unknownCats,
        )
        if (keepLaterLike) committedLikes[row] = localSequence!!
        return row
    }

    /** Drops markers of rows that left the ledger; markers of live row instances are kept. */
    private fun pruneCommittedLikes(current: Session) {
        if (committedLikes.isEmpty()) return
        val live = IdentityHashMap<ArchiveRow, Long>()
        for (row in current.photos) committedLikes[row]?.let { live[row] = it }
        committedLikes.clear()
        committedLikes.putAll(live)
    }

    // ---------------------------------------------------------------------------------------------
    // Public cache seed (read-only SQLite public projection)
    // ---------------------------------------------------------------------------------------------

    /**
     * Seeds the archive from the existing SQLite public snapshot (`NativeCatAlbumCache.publicSnapshot`
     * shape: `cat_id`, public photos, `total`, optional `note`/`revision`). Mirrors `readGalleryCache`
     * + the cache branch of `fetchGallery`:
     *  - only a not-yet-initialized archive may be seeded (the JS check is `!state.gallery[catId]`);
     *  - every seeded row is read-only/unknown: `liked` is ignored, `likeUnconfirmed = true`, stored
     *    `likes` are shown but prove nothing; a cursor is never seeded (`next` is not trusted/persisted);
     *  - `total = Number(cached.total) || photos.length`; `revision` is adopted; `note` only when non-empty;
     *  - while an OPEN first-page read is already in flight, the read's basis is rebased to the seeded
     *    snapshot (in JS the cache is read after `loading = true` and before the request's basis is taken);
     *    any other in-flight read refuses the seed.
     *
     * Returns `false` (no state change) for a missing/mismatched/malformed snapshot or a second seed.
     */
    @Synchronized fun seedFromPublicCache(snapshot: JSONObject?): Boolean {
        val current = session ?: return false
        if (current.initialized) return false
        val active = current.active
        if (active != null && active.kind != ReadKind.OPEN) return false
        if (snapshot == null || snapshot.opt("cat_id") != current.album) return false
        val source = snapshot.optJSONArray("photos") ?: return false
        if (source.length() > MAX_PHOTOS) return false
        val rows = ArrayList<ArchiveRow>(source.length())
        val ids = HashSet<String>()
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: return false
            val id = (row.opt("id") as? String)?.takeIf(::validPublicAlbumId) ?: return false
            if (!ids.add(id)) return false
            val url = (row.opt("url") as? String)?.takeIf { it.isNotEmpty() } ?: return false
            val browse = row.opt("browse") as? String ?: ""
            val caption = ((row.opt("caption") as? String) ?: "").take(MAX_CAPTION)
            val likes = safeIntegral(row.opt("likes")) ?: 0L
            val identities = when (val raw = row.opt("identities")) {
                null, JSONObject.NULL -> emptyList()
                is JSONArray -> parseIdentities(raw)
                else -> emptyList()
            }
            val unknownCats = truthy(row.opt("unknownCats"))
            rows.add(ArchiveRow(id, url, browse, caption, likes, null, true, identities, unknownCats))
        }
        val storedTotal = safeIntegral(snapshot.opt("total"))
        val total = if (storedTotal != null && storedTotal > 0) storedTotal else rows.size.toLong()
        val revision = snapshot.opt("revision") as? String
        val note = (snapshot.opt("note") as? String)?.takeIf { it.isNotEmpty() }
        current.photos = rows
        current.total = total
        current.nextCursor = null
        current.revision = revision
        if (note != null) current.note = note
        current.initialized = true
        active?.let { ticket ->
            ticket.startRevision = current.revision
            ticket.startCursor = null
            ticket.startTotal = total
        }
        pruneCommittedLikes(current)
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Old-viewer like (begin / cancel / confirmed commit)
    // ---------------------------------------------------------------------------------------------

    /**
     * Prepares the one-shot witness for an existing old-viewer like request (`beginViewerLike`):
     * only the single live row with this ID, the same thumbnail and browse image, a confirmed boolean
     * `liked` (`!likeUnconfirmed`) can start a like. A new ticket for the same row supersedes the old
     * one. `null` (no state change) otherwise.
     */
    @Synchronized fun beginViewerLike(album: String, photoId: String, thumbnail: String, browse: String): ViewerLikeTicket? {
        val current = session ?: return null
        if (current.album != album || !validPublicAlbumId(photoId)) return null
        val matches = current.photos.filter { it.id == photoId }
        val row = matches.singleOrNull() ?: return null
        if (row.thumbnail != thumbnail || row.browse != browse) return null
        if (row.likeUnconfirmed || row.liked == null) return null
        val ticket = ViewerLikeTicket(current.album, current.visit, current.generation, current.revision, row)
        likeTickets[row] = ticket
        return ticket
    }

    /** Cancels the ticket if it is still the current offer for its row (`cancelViewerLike`). */
    @Synchronized fun cancelViewerLike(ticket: ViewerLikeTicket?): Boolean {
        if (ticket == null || likeTickets[ticket.row] !== ticket) return false
        likeTickets.remove(ticket.row)
        return true
    }

    /**
     * Applies an already-confirmed old-viewer like (`commitViewerLike`). The ticket is single-use even
     * when the reply is rejected (JS cancels it first); it must still be the current offer for its row,
     * and the current row must be the very same instance (same photo, thumbnail and browse image), in
     * the same album/visit/generation and the same revision. `liked` must be an explicit JSON boolean
     * and `likes` a non-negative safe integer (a JSON number: `0` and `false` are valid values, missing
     * or non-boolean/non-integer values are not).
     *
     * Returns `true` when the row was accepted and replaced, which is the caller's single-SQLite-save
     * signal (`env.writeGalleryCache`). Like the JS commit it also returns `true` when the accepted
     * scalars already equal the row: the row is re-confirmed, the local-like marker advances and the
     * cache save is expected. Invalid, stale, duplicate and superseded replies return `false`.
     */
    @Synchronized fun applyViewerLikeConfirmed(ticket: ViewerLikeTicket?, likes: Any?, liked: Any?): Boolean {
        if (ticket == null || likeTickets[ticket.row] !== ticket) return false
        likeTickets.remove(ticket.row)
        val count = validLikeCount(likes) ?: return false
        if (liked !is Boolean) return false
        val current = session ?: return false
        if (current.album != ticket.album || current.visit != ticket.visit ||
            current.generation != ticket.generation) return false
        if (current.revision != ticket.revision) return false
        val matches = current.photos.filter { it.id == ticket.row.id }
        val row = matches.singleOrNull() ?: return false
        // A refreshed/replaced row (including the same ID with different media) is another instance.
        if (row !== ticket.row) return false
        val applied = row.copy(likes = count, liked = liked, likeUnconfirmed = false)
        committedLikes[applied] = ++likeSerial
        current.photos = current.photos.map { if (it === row) applied else it }
        pruneCommittedLikes(current)
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Confirmed admin effects (delete/detach, note)
    // ---------------------------------------------------------------------------------------------

    /**
     * Applies a confirmed whole-photo delete or detach-from-album success (`deleteViewerPhoto` local
     * effect): removes the row, decrements `total` as `max(0, (total || 1) - 1)`, clears the next cursor,
     * and retires the in-flight read (the existing delete deletes `galleryBusy`, so an older reply can
     * never commit after it). It does not refresh, notify, touch preview/full caches or the catalogue.
     *
     * The confirmed result must belong to the current album, entry visit and cache generation and the
     * photo must still be present exactly once; otherwise nothing changes and `false` is returned (so a
     * duplicate or late confirmation cannot decrement `total` twice). The host then runs the existing
     * confirmed refresh (`beginRefresh`).
     */
    @Synchronized fun applyDeleteConfirmed(album: String, visit: String, cacheGeneration: Long, photoId: String): Boolean {
        val current = session ?: return false
        if (current.album != album || current.visit != visit || current.generation != cacheGeneration) return false
        if (!validPublicAlbumId(photoId)) return false
        val target = current.photos.singleOrNull { it.id == photoId } ?: return false
        current.photos = current.photos.filter { it !== target }
        current.total = maxOf(0L, (current.total ?: 1L) - 1L)
        current.nextCursor = null
        current.active = null
        current.busy = false
        current.loading = false
        pruneCommittedLikes(current)
        return true
    }

    /**
     * Applies an already-confirmed `catAdmin` note update (`saveAdminNote` success: `reply.note ?? text`).
     * Only the archive note is owned here; the call, admin/role check, form, activity record, catalogue
     * `description` and notice stay in the existing path. The result must be bound to the current album,
     * entry visit and cache generation; otherwise `false` and the note is untouched. `true` means the
     * note now equals [note] (also when it already did).
     */
    @Synchronized fun applyNoteConfirmed(album: String, visit: String, cacheGeneration: Long, note: String): Boolean {
        val current = session ?: return false
        if (current.album != album || current.visit != visit || current.generation != cacheGeneration) return false
        current.note = note
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Read-only projections
    // ---------------------------------------------------------------------------------------------

    /**
     * Read projection in the existing `archiveSnapshot(catId)` shape (`photos`, `total`, `note`,
     * `revision`, `next`, `busy`, `loading`, `error`) plus the owner identity (`album`, `visit`,
     * `cacheGeneration`) and the derived `retryable` (= `error` non-empty, like `profile()`'s
     * `galleryRetry`). `null` when no archive is active.
     *
     * Photo rows keep the JS ledger field names: `url` (raw thumb), `browse`, `id`, `caption`, `likes`,
     * `liked` (only when confirmed), `identities` (`cat_id`/`name`/optional `x`/`y`), `unknownCats`, and
     * `likeUnconfirmed: true` only while the like state is unknown. Overlay fields (`cat-ui-N`, tile
     * badge/label) are not part of this snapshot; see [toProfilePhotos]/[toPublicAlbum].
     *
     * `note` is `null` while no server note was set (or seeded), so `serverNotes[cat.id] ??
     * cat.description` keeps its fallback; after any applied reply it is a string, possibly empty.
     * `total` is `null` before the first seed/reply, `next` is `null` when there is no more page.
     */
    @Synchronized fun snapshot(): JSONObject? {
        val current = session ?: return null
        val photos = JSONArray()
        for (row in current.photos) photos.put(rowJson(row))
        return JSONObject()
            .put("album", current.album)
            .put("visit", current.visit)
            .put("cacheGeneration", current.generation)
            .put("photos", photos)
            .put("total", current.total ?: JSONObject.NULL)
            .put("note", current.note ?: JSONObject.NULL)
            .put("revision", current.revision ?: JSONObject.NULL)
            .put("next", current.nextCursor ?: JSONObject.NULL)
            .put("busy", current.busy)
            .put("loading", current.loading)
            .put("error", current.error)
            .put("retryable", current.error.isNotEmpty())
    }

    /** Serialized [snapshot]; `null` when no archive is active. */
    @Synchronized fun toJson(): String? = snapshot()?.toString()

    /**
     * SQLite public-cache input, exactly the shape `cats-cache.js` feeds to the existing writer
     * (`writeGalleryCache`/`albumDto`): `cat_id`, public `photos` (`id`, `url`, `browse`, `caption`,
     * `likes`, `identities`, `unknownCats`), `note` (string), and `total`/`revision` when known. Live
     * fields the persistent public projection must not carry (`liked`, `likeUnconfirmed`, `next`, DOM
     * overlay) are never emitted. Pass the result to
     * `NativeCatAlbumCache.publicSnapshot(album, raw)` for the single CAS save.
     */
    @Synchronized fun toPublicCacheJson(): String? {
        val current = session ?: return null
        val photos = JSONArray()
        for (row in current.photos) {
            photos.put(
                JSONObject()
                    .put("id", row.id)
                    .put("url", row.thumbnail)
                    .put("browse", row.browse)
                    .put("caption", row.caption)
                    .put("likes", row.likes)
                    .put("identities", identitiesJson(row.identities))
                    .put("unknownCats", row.unknownCats)
            )
        }
        val data = JSONObject()
            .put("cat_id", current.album)
            .put("photos", photos)
            .put("note", current.note ?: "")
        current.total?.let { data.put("total", it) }
        current.revision?.let { data.put("revision", it) }
        return data.toString()
    }

    /**
     * `profile()`'s `photos` rows: `key` (existing `publicKey(url)` = `url + "|"` for a valid public
     * thumbnail under `media`, empty otherwise), `photoId`, public `browse`, `caption` (already ≤160),
     * `text` (= overlay `tileBadge`) and `button` (`{action, text}` from overlay `oldViewerAction`/
     * `tileLabel`, or JSON `null` when the host observed no old button). Nothing here guesses a DOM
     * action or the `新增` marker. `null` when no archive is active.
     */
    @Synchronized fun toProfilePhotos(
        media: String,
        thumbPolicy: CatThumbnailPolicy,
        browsePolicy: CatBrowseUrl,
        overlays: Map<String, ArchiveOverlay> = emptyMap(),
    ): JSONArray? {
        val current = session ?: return null
        val photos = JSONArray()
        for (row in current.photos) {
            val overlay = overlays[row.id] ?: ArchiveOverlay()
            val item = JSONObject()
                .put("key", thumbnailKey(row.thumbnail, media, thumbPolicy))
                .put("photoId", row.id)
                .put("browse", browsePolicy.publicUrl(row.browse).orEmpty())
                .put("caption", row.caption)
                .put("text", overlay.tileBadge)
            if (overlay.oldViewerAction.isEmpty()) {
                item.put("button", JSONObject.NULL)
            } else {
                item.put("button", JSONObject().put("action", overlay.oldViewerAction).put("text", overlay.tileLabel))
            }
            photos.put(item)
        }
        return photos
    }

    /**
     * The Compose/pager/viewer projection, built through the existing `readPublicAlbum` reader: the
     * owner's rows are expressed as the `photos`/`hasMore`/`galleryBusy`/`galleryRetry`/`album`/`visit`
     * page fields and read back, so inclusion, caption/action validation and `completeTiles`/`tiles()`
     * mean exactly what they mean for the live `catPage` frame. `total`/`revision` (if known) are carried
     * on the returned album. Overlay is the only source of old actions/tile badge/label. `null` when no
     * archive is active or the frame cannot be read.
     *
     * An entered-but-empty archive projects as a complete empty album (same as `readPublicAlbum` on a
     * `profile()` with no photos); rows that cannot be represented (invalid public media without a valid
     * old button, an unparsable overlay action, a >160 badge/label) make `tiles()` `null`, which keeps
     * the existing compatibility display path.
     */
    @Synchronized fun toPublicAlbum(
        media: String,
        thumbPolicy: CatThumbnailPolicy,
        browsePolicy: CatBrowseUrl,
        overlays: Map<String, ArchiveOverlay> = emptyMap(),
    ): PublicAlbum? {
        val current = session ?: return null
        val photos = toProfilePhotos(media, thumbPolicy, browsePolicy, overlays) ?: return null
        val page = JSONObject()
            .put("kind", "detail")
            .put("album", current.album)
            .put("visit", current.visit)
            .put("photos", photos)
            .put("hasMore", current.nextCursor != null)
            .put("galleryBusy", current.loading)
            .put("galleryRetry", current.error.isNotEmpty())
        val album = readPublicAlbum(page, browsePolicy) ?: return null
        return album.copy(total = current.total, revision = current.revision)
    }

    private fun rowJson(row: ArchiveRow): JSONObject = JSONObject().apply {
        put("url", row.thumbnail)
        put("browse", row.browse)
        put("id", row.id)
        put("caption", row.caption)
        put("likes", row.likes)
        row.liked?.let { put("liked", it) }
        put("identities", identitiesJson(row.identities))
        put("unknownCats", row.unknownCats)
        if (row.likeUnconfirmed) put("likeUnconfirmed", true)
    }

    private fun identitiesJson(marks: List<ArchiveIdentity>): JSONArray {
        val array = JSONArray()
        for (mark in marks) {
            val item = JSONObject().put("cat_id", mark.catId).put("name", mark.name)
            if (mark.x != null && mark.y != null) item.put("x", mark.x).put("y", mark.y)
            array.put(item)
        }
        return array
    }

    // ---------------------------------------------------------------------------------------------
    // Wire parsing (mirrors normalizePhoto / profile / readPublicAlbum / NativeCatAlbumCache rules)
    // ---------------------------------------------------------------------------------------------

    private class WirePhoto(
        val id: String,
        val thumb: String,
        val browse: String,
        val caption: String,
        val likes: Long,
        /** `null` means the wire did not prove a boolean (`typeof wire.liked !== "boolean"`). */
        val liked: Boolean?,
        val identities: List<ArchiveIdentity>,
        val unknownCats: Boolean,
    )

    private class WireReply(
        val append: Boolean,
        val photos: List<WirePhoto>,
        val total: Long,
        val next: String?,
        val revision: String?,
        val note: String,
    )

    /**
     * Parses one gallery reply as `fetchGallery` does: `photos` must be an array; rows without a truthy
     * `thumb` are filtered out (`reply.photos.filter(item => item.thumb)`); each remaining row must be
     * usable (`photo_id` valid public id, string `thumb`, string/absent `browse`/`view`/`caption`,
     * array/absent `identities`) or the whole reply is malformed. `liked` is a boolean or unknown,
     * `likes`/`total` follow `Number(x) || 0` with a safe-integer boundary, `next_cursor` follows
     * `x || null` with an opaque string cursor, `photo_revision` is an opaque string, `note` follows
     * `x || ""`, and only the strict boolean `append === true` appends.
     */
    private fun parseReply(reply: JSONObject?): WireReply? {
        if (reply == null) return null
        val source = reply.optJSONArray("photos") ?: return null
        if (source.length() > MAX_PHOTOS) return null
        val photos = ArrayList<WirePhoto>(source.length())
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: return null
            val thumb = row.opt("thumb")
            if (!truthy(thumb)) continue
            if (thumb !is String) return null
            val id = (row.opt("photo_id") as? String)?.takeIf(::validPublicAlbumId) ?: return null
            val browse = when {
                truthy(row.opt("browse")) -> (row.opt("browse") as? String) ?: return null
                truthy(row.opt("view")) -> (row.opt("view") as? String) ?: return null
                else -> ""
            }
            val caption = when {
                truthy(row.opt("caption")) -> (row.opt("caption") as? String) ?: return null
                else -> ""
            }.take(MAX_CAPTION)
            val identities = when (val raw = row.opt("identities")) {
                null, JSONObject.NULL -> emptyList()
                !is JSONArray -> if (truthy(raw)) return null else emptyList()
                else -> parseIdentities(raw)
            }
            val liked = row.opt("liked") as? Boolean
            photos.add(
                WirePhoto(
                    id = id, thumb = thumb, browse = browse, caption = caption,
                    likes = safeIntegral(row.opt("likes")) ?: 0L,
                    liked = liked, identities = identities,
                    unknownCats = truthy(row.opt("unknown_cats")),
                )
            )
        }
        val rawNext = reply.opt("next_cursor")
        val next: String? = when {
            !truthy(rawNext) -> null
            rawNext is String -> rawNext
            else -> return null
        }
        return WireReply(
            append = reply.opt("append") == true,
            photos = photos,
            total = safeIntegral(reply.opt("total"))?.takeIf { it >= 0L } ?: 0L,
            next = next,
            revision = reply.opt("photo_revision") as? String,
            note = (reply.opt("note") as? String).orEmpty(),
        )
    }

    private fun parseIdentities(source: JSONArray): List<ArchiveIdentity> {
        val limit = minOf(source.length(), MAX_IDENTITIES)
        val marks = ArrayList<ArchiveIdentity>(limit)
        for (index in 0 until limit) {
            val mark = source.optJSONObject(index) ?: continue
            val catId = (mark.opt("cat_id") as? String)?.takeIf(::validPublicAlbumId) ?: continue
            val name = mark.opt("name") as? String ?: continue
            if (!acceptedText(name, MAX_IDENTITY_NAME)) continue
            val x = (mark.opt("x") as? Number)?.toDouble()
            val y = (mark.opt("y") as? Number)?.toDouble()
            val located = x != null && y != null && x >= 0.0 && x <= 1.0 && y >= 0.0 && y <= 1.0
            marks.add(ArchiveIdentity(catId, name, if (located) x else null, if (located) y else null))
        }
        return marks
    }

    /** Mirrors `MimiOldViewerMerge.thumbnailKey` / the profile's `publicKey(photo.url)`. */
    private fun thumbnailKey(value: String, media: String, policy: CatThumbnailPolicy): String {
        if (!media.startsWith("https://") || value.isEmpty() || value.length > MAX_MEDIA_LENGTH) return ""
        if (policy.urls(JSONArray().put(value).toString()).singleOrNull() != value) return ""
        return value + "|"
    }

    private companion object {
        const val MAX_PHOTOS = 4096
        const val MAX_CAPTION = 160
        const val MAX_IDENTITIES = 32
        const val MAX_IDENTITY_NAME = 200
        const val MAX_MEDIA_LENGTH = 1024
        const val MAX_SAFE = 9_007_199_254_740_991.0

        /** JavaScript truthiness for `!!x` / `x || ...` (objects and arrays are truthy). */
        fun truthy(value: Any?): Boolean = when (value) {
            null, JSONObject.NULL -> false
            is Boolean -> value
            is String -> value.isNotEmpty()
            is Number -> value.toDouble().let { it != 0.0 && !it.isNaN() }
            else -> true
        }

        /** JavaScript `Number(value)` where representable; `null` for "Not a Number". */
        fun jsNumber(value: Any?): Double? = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().let { text -> if (text.isEmpty()) 0.0 else text.toDoubleOrNull() }
            is Boolean -> if (value) 1.0 else 0.0
            else -> null
        }

        /** `Number(value) || 0` restricted to finite safe integers (the ledger's `likes`/`total`). */
        fun safeIntegral(value: Any?): Long? {
            val number = jsNumber(value) ?: return null
            if (!number.isFinite() || number % 1.0 != 0.0) return null
            if (number < -MAX_SAFE || number > MAX_SAFE) return null
            return number.toLong()
        }

        /**
         * `Number.isSafeInteger(likes) && likes >= 0 && typeof liked === "boolean"` for the confirmed
         * viewer like: JSON numbers only (a numeric string is not a number), non-negative, integral and
         * exactly representable. `0` and `false` are valid values, never treated as missing.
         */
        fun validLikeCount(value: Any?): Long? {
            if (value !is Number) return null
            val number = value.toDouble()
            if (!number.isFinite() || number % 1.0 != 0.0 || number < 0.0 || number > MAX_SAFE) return null
            return number.toLong()
        }

        /** `NativeCatAlbumCache.publicSnapshot`'s text rule (length bound + no disallowed controls). */
        fun acceptedText(value: String, max: Int): Boolean =
            value.length <= max && value.none { it.code < 32 && it !in "\n\r\t" || it.code == 127 }
    }
}
