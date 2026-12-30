package cn.nynu.campusdemo.feature.cats

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.ArchiveOverlay
import cn.nynu.campusdemo.feature.cats.CatBrowseUrl
import cn.nynu.campusdemo.feature.cats.CatThumbnailPolicy
import cn.nynu.campusdemo.feature.cats.MimiArchiveOwner
import cn.nynu.campusdemo.feature.cats.NativeCatAlbumCache
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.ReadKind
import cn.nynu.campusdemo.feature.cats.ReadTicket

/**
 * Synthetic JVM coverage for [MimiArchiveOwner]. Only fixture strings, fake media URLs and fake
 * replies are used; nothing here touches Android, SQLite files, the network or a real account.
 */
class MimiArchiveOwnerTest {
    private val base = "https://synthetic.example.invalid/campus"
    private val media = "$base/media/"
    private val album = "fixture-album"
    private val otherAlbum = "fixture-album-b"
    private val visit = "synthetic:1"
    private val otherVisit = "synthetic:2"
    private val thumbPolicy = CatThumbnailPolicy(base)
    private val browsePolicy = CatBrowseUrl(base)

    private fun view(id: String) = "${media}view/$id.webp"
    private fun browseRaw(id: String) = "${media}browse/$id.webp"

    /** Wire row like `normalizePhoto` receives; `remove(...)` models a missing field. */
    private fun wire(
        id: String,
        thumb: Any = view(id),
        browse: Any = browseRaw(id),
        caption: Any = "caption $id",
        likes: Any = 2,
        liked: Any = false,
    ) = JSONObject().apply {
        put("photo_id", id)
        put("thumb", thumb)
        put("browse", browse)
        put("caption", caption)
        put("likes", likes)
        put("liked", liked)
    }

    private fun reply(
        rows: List<JSONObject>,
        append: Boolean? = null,
        next: Any? = null,
        total: Any? = 2,
        revision: Any? = "rev-1",
        note: Any? = null,
    ) = JSONObject().apply {
        put("photos", JSONArray(rows))
        if (append != null) put("append", append)
        if (next != null) put("next_cursor", next)
        if (total != null) put("total", total)
        if (revision != null) put("photo_revision", revision)
        if (note != null) put("note", note)
    }

    private fun cacheSnapshot(rows: List<JSONObject>, total: Any? = rows.size, revision: Any? = "rev-seed", note: Any? = null) =
        JSONObject().apply {
            put("cat_id", album)
            put("photos", JSONArray(rows))
            if (total != null) put("total", total)
            if (revision != null) put("revision", revision)
            if (note != null) put("note", note)
        }

    private fun cachedRow(id: String, likes: Any = 2, caption: Any = "caption $id") =
        JSONObject().apply {
            put("id", id)
            put("url", view(id))
            put("browse", browseRaw(id))
            put("caption", caption)
            put("likes", likes)
            put("identities", JSONArray())
            put("unknownCats", false)
        }

    private fun opened(generation: Long = 0L, archive: String = album, entryVisit: String = visit): MimiArchiveOwner {
        val owner = MimiArchiveOwner()
        assertTrue(owner.enter(archive, entryVisit, generation))
        return owner
    }

    /** Drives one open first-page read through begin/apply; returns the applied reply. */
    private fun firstPage(
        owner: MimiArchiveOwner,
        rows: List<JSONObject>,
        next: Any? = null,
        total: Any? = rows.size,
        revision: Any? = "rev-1",
        note: Any? = null,
    ): JSONObject {
        val ticket = owner.beginFirstPage()
        assertNotNull("an open first page needs a free read slot", ticket)
        val wireReply = reply(rows, next = next, total = total, revision = revision, note = note)
        assertTrue("open first page must apply", owner.applyFirstPage(ticket, wireReply))
        return wireReply
    }

    private fun snap(owner: MimiArchiveOwner): JSONObject =
        owner.snapshot() ?: throw AssertionError("expected an active archive")

    private fun JSONObject.ids(): List<String> {
        val photos = optJSONArray("photos") ?: return emptyList()
        return (0 until photos.length()).map { photos.getJSONObject(it).getString("id") }
    }

    private fun JSONObject.photo(id: String): JSONObject? {
        val photos = optJSONArray("photos") ?: return null
        for (i in 0 until photos.length()) {
            val row = photos.optJSONObject(i) ?: continue
            if (row.optString("id") == id) return row
        }
        return null
    }

    private fun JSONObject.row(index: Int): JSONObject = getJSONArray("photos").getJSONObject(index)

    // ---------------------------------------------------------------------------------------------
    // 1. First page, append dedup / same-ID refresh / refresh & reset
    // ---------------------------------------------------------------------------------------------

    @Test fun firstPageThenAppendDeduplicatesAndRefreshesSameId() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", liked = false, likes = 2), wire("b", liked = false, likes = 2)),
            next = "cursor-2", total = 3, revision = "rev-1", note = "note one",
        )
        var s = snap(owner)
        assertEquals(listOf("a", "b"), s.ids())
        assertEquals(3L, s.getLong("total"))
        assertEquals("cursor-2", s.getString("next"))
        assertEquals("rev-1", s.getString("revision"))
        assertEquals("note one", s.getString("note"))
        assertEquals(album, s.getString("album"))
        assertEquals(visit, s.getString("visit"))
        assertEquals(0L, s.getLong("cacheGeneration"))
        assertEquals("", s.getString("error"))
        assertFalse(s.getBoolean("busy"))
        assertFalse(s.getBoolean("retryable"))
        assertFalse(s.optBoolean("loading", false))

        val more = owner.beginContinuation()!!
        val moreReply = reply(
            listOf(
                // same ID: latest reply row refreshes in place (caption plus confirmed like state)
                wire("b", caption = "fresh b", likes = 5, liked = true),
                // new ID keeps its first occurrence; the later duplicate is ignored
                wire("c", caption = "first c", likes = 1, liked = false),
                wire("c", caption = "ignored duplicate c", likes = 9, liked = true),
                wire("d", caption = "first d", likes = 0, liked = false),
            ),
            append = true, next = "cursor-3", total = 4, revision = "rev-1",
        )
        assertTrue(owner.applyContinuation(more, moreReply))
        s = snap(owner)
        assertEquals(listOf("a", "b", "c", "d"), s.ids())
        val b = s.photo("b")!!
        assertEquals("fresh b", b.getString("caption"))
        assertEquals(5L, b.getLong("likes"))
        assertTrue(b.getBoolean("liked"))
        assertFalse(b.has("likeUnconfirmed"))
        assertEquals("first c", s.photo("c")!!.getString("caption"))
        assertEquals(1L, s.photo("c")!!.getLong("likes"))
        assertEquals("caption a", s.photo("a")!!.getString("caption"))
        assertEquals(4L, s.getLong("total"))
        assertEquals("cursor-3", s.getString("next"))

        // A repeated reply with the consumed ticket cannot be applied again.
        assertFalse(owner.applyContinuation(more, moreReply))
        assertEquals(4, snap(owner).ids().size)
    }

    @Test fun sameRevisionOpenFirstPageKeepsCachedTailButExplicitEndAndRefreshDoNot() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a"), wire("b"), wire("c")),
            next = "cursor-2", total = 3, revision = "rev-1",
        )

        // Open first page of the same revision whose rows are the prefix of the live rows: the tail is kept,
        // the prefix takes the fresh wire values (caption/likes change) and the cursor is adopted.
        val open = owner.beginFirstPage()!!
        assertTrue(
            owner.applyFirstPage(
                open,
                reply(
                    listOf(wire("a"), wire("b", caption = "fresh b", likes = 7, liked = true)),
                    next = "cursor-2", total = 3, revision = "rev-1",
                ),
            )
        )
        var s = snap(owner)
        assertEquals(listOf("a", "b", "c"), s.ids())
        assertEquals("fresh b", s.photo("b")!!.getString("caption"))
        assertEquals(7L, s.photo("b")!!.getLong("likes"))
        assertTrue(s.photo("b")!!.getBoolean("liked"))
        assertEquals("cursor-2", s.getString("next"))

        // An identical first page with a next cursor and an existing cursor keeps the old cursor
        // (`updateCursor = append || !sameFirst || !hasNext || !hadNext`).
        val again = owner.beginFirstPage()!!
        assertTrue(
            owner.applyFirstPage(
                again,
                reply(
                    listOf(
                        wire("a"),
                        wire("b", caption = "fresh b", likes = 7, liked = true),
                    ),
                    next = "cursor-new", total = 3, revision = "rev-1",
                ),
            )
        )
        assertEquals("cursor-2", snap(owner).getString("next"))
        assertEquals(listOf("a", "b", "c"), snap(owner).ids())

        // Same revision but no next cursor: the reply is an explicit end, the cached tail is dropped.
        val end = owner.beginFirstPage()!!
        assertTrue(
            owner.applyFirstPage(
                end,
                reply(
                    listOf(wire("a"), wire("b", caption = "fresh b", likes = 7, liked = true)),
                    next = null, total = 3, revision = "rev-1",
                ),
            )
        )
        s = snap(owner)
        assertEquals(listOf("a", "b"), s.ids())
        assertTrue(s.isNull("next"))

        // Refresh (beginRefresh) never stitches the old tail, even for the same revision and a prefix.
        firstPage(owner, listOf(wire("a"), wire("b"), wire("c")), next = "cursor-2", total = 3, revision = "rev-1")
        val refresh = owner.beginRefresh()!!
        assertTrue(
            owner.applyFirstPage(
                refresh,
                reply(listOf(wire("a"), wire("b")), next = "cursor-refresh", total = 2, revision = "rev-1"),
            )
        )
        s = snap(owner)
        assertEquals(listOf("a", "b"), s.ids())
        assertEquals("cursor-refresh", s.getString("next"))
    }

    @Test fun resetNeverStitchesOldPageAndLateLocalLikeStillSurvives() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", liked = false, likes = 2), wire("b", liked = false, likes = 2)),
            next = "cursor-2", total = 2, revision = "rev-1",
        )
        val reset = owner.beginContinuation()!!
        // A like confirmed after this read started but before its reply arrives.
        val like = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.applyViewerLikeConfirmed(like, 5, true))
        assertTrue(
            owner.applyReset(
                reset,
                reply(
                    listOf(
                        wire("a", liked = false, likes = 1, caption = "reset a"),
                        wire("x", liked = true, likes = 1),
                    ),
                    next = "cursor-reset", total = 2, revision = "rev-9",
                ),
            )
        )
        val s = snap(owner)
        assertEquals(listOf("a", "x"), s.ids())
        // reset drops the old b and does not stitch it back; the confirmed local like of the same photo
        // and media survives, while the fresh caption/revision/total/cursor are adopted.
        val a = s.photo("a")!!
        assertEquals("reset a", a.getString("caption"))
        assertEquals(5L, a.getLong("likes"))
        assertTrue(a.getBoolean("liked"))
        assertFalse(a.has("likeUnconfirmed"))
        assertEquals("rev-9", s.getString("revision"))
        assertEquals("cursor-reset", s.getString("next"))
        assertNull(s.photo("b"))

        // An append reply is not a reset: the call is refused and the read stays usable.
        val continuation = owner.beginContinuation()!!
        val appendReply = reply(listOf(wire("y", liked = false, likes = 0)), append = true, next = null, total = 3)
        assertFalse(owner.applyReset(continuation, appendReply))
        assertTrue(owner.applyContinuation(continuation, appendReply))
        assertEquals(listOf("a", "x", "y"), snap(owner).ids())
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Unknown cached likes, confirmation, later local like protection, media replacement
    // ---------------------------------------------------------------------------------------------

    @Test fun sqlitePublicSnapshotSeedKeepsLikesUnknownUntilAuthoritativeReply() {
        val owner = opened()
        assertTrue(
            owner.seedFromPublicCache(
                cacheSnapshot(
                    listOf(cachedRow("a", likes = 4), cachedRow("b", likes = 0)),
                    total = 2, revision = "rev-seed", note = "seed note",
                )
            )
        )
        var s = snap(owner)
        assertEquals(listOf("a", "b"), s.ids())
        assertEquals(4L, s.photo("a")!!.getLong("likes"))
        assertEquals(0L, s.photo("b")!!.getLong("likes"))
        for (row in listOf(s.photo("a")!!, s.photo("b")!!)) {
            assertTrue(row.getBoolean("likeUnconfirmed"))
            assertFalse("cached rows never prove a personal like", row.has("liked"))
        }
        assertTrue(s.isNull("next"))
        assertEquals("rev-seed", s.getString("revision"))
        assertEquals("seed note", s.getString("note"))
        assertEquals(2L, s.getLong("total"))
        // Unknown likes cannot start a like request; the same cached public row also cannot be seeded twice.
        assertNull(owner.beginViewerLike(album, "a", view("a"), browseRaw("a")))
        assertFalse(owner.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("z")))))

        // An authoritative first page proves the like state; explicit 0/false are real values.
        firstPage(
            owner,
            listOf(wire("a", likes = 0, liked = false), wire("b", likes = 0, liked = true)),
            next = null, total = 2, revision = "rev-seed",
        )
        s = snap(owner)
        val a = s.photo("a")!!
        assertFalse(a.getBoolean("liked"))
        assertEquals(0L, a.getLong("likes"))
        assertFalse(a.has("likeUnconfirmed"))
        val b = s.photo("b")!!
        assertTrue(b.getBoolean("liked"))
        assertEquals(0L, b.getLong("likes"))
        assertFalse(b.has("likeUnconfirmed"))
        assertNotNull(owner.beginViewerLike(album, "a", view("a"), browseRaw("a")))
    }

    @Test fun laterConfirmedLocalLikeIsNotRevertedByAnOlderMergeButANewerReadDecidesAgain() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", liked = false, likes = 2), wire("b", liked = false, likes = 2)),
            next = "cursor-2", total = 2, revision = "rev-1",
        )
        // A continuation read is already in flight when the old viewer confirms a like on a.
        val more = owner.beginContinuation()!!
        val ticket = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.applyViewerLikeConfirmed(ticket, 3, true))
        assertTrue(
            owner.applyContinuation(
                more,
                reply(
                    listOf(
                        // stale row for a: earlier likes/liked plus a fresh caption
                        wire("a", liked = false, likes = 2, caption = "fresh caption"),
                        wire("c", liked = false, likes = 0),
                    ),
                    append = true, next = null, total = 3, revision = "rev-1",
                ),
            )
        )
        var s = snap(owner)
        assertEquals(listOf("a", "b", "c"), s.ids())
        val a = s.photo("a")!!
        assertEquals("fresh caption", a.getString("caption"))
        assertEquals(3L, a.getLong("likes"))
        assertTrue(a.getBoolean("liked"))
        assertFalse(a.has("likeUnconfirmed"))

        // A read that starts afterwards is authoritative and may determine the like state again.
        val refresh = owner.beginRefresh()!!
        assertTrue(
            owner.applyFirstPage(
                refresh,
                reply(
                    listOf(wire("a", liked = false, likes = 2, caption = "fresh caption")),
                    next = null, total = 1, revision = "rev-2",
                ),
            )
        )
        s = snap(owner)
        assertEquals(listOf("a"), s.ids())
        assertEquals(2L, s.photo("a")!!.getLong("likes"))
        assertFalse(s.photo("a")!!.getBoolean("liked"))
    }

    @Test fun sameIdWithChangedMediaLosesTheLocalLikeAndTheOldTicket() {
        for (mutation in listOf("thumb", "browse")) {
            val owner = opened()
            firstPage(
                owner,
                listOf(wire("a", liked = false, likes = 2), wire("b", liked = false, likes = 2)),
                next = "cursor-2", total = 2, revision = "rev-1",
            )
            val more = owner.beginContinuation()!!
            val ticket = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
            assertTrue(owner.applyViewerLikeConfirmed(ticket, 3, true))
            val changed = wire("a", liked = false, likes = 1, caption = "new media")
            if (mutation == "thumb") changed.put("thumb", view("a-other")) else changed.put("browse", browseRaw("a-other"))
            assertTrue(owner.applyContinuation(more, reply(listOf(changed), append = true, next = null, total = 2)))
            val a = snap(owner).photo("a")!!
            assertEquals("new media", a.getString("caption"))
            assertEquals("same ID with a changed media must not carry the old local like", 1L, a.getLong("likes"))
            assertFalse(a.getBoolean("liked"))
            assertFalse(a.has("likeUnconfirmed"))
            // The old row instance is gone, so the confirmed ticket was only a one-shot and a fresh ticket
            // for the new media is required (and the changed media keeps the old confirmation out).
            assertFalse(owner.applyViewerLikeConfirmed(ticket, 9, true))
            assertEquals(1L, snap(owner).photo("a")!!.getLong("likes"))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 3. Like confirmation validation
    // ---------------------------------------------------------------------------------------------

    @Test fun confirmedLikeRejectsMalformedValuesWrongRowsAndDuplicates() {
        val owner = opened()
        firstPage(owner, listOf(wire("a", liked = false, likes = 2)), next = null, total = 1, revision = "rev-1")
        val baseline = snap(owner).toString()

        fun reject(likes: Any?, liked: Any?) {
            val ticket = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))
            assertNotNull("a confirmed row can start a like", ticket)
            assertFalse("likes=$likes liked=$liked must be rejected", owner.applyViewerLikeConfirmed(ticket, likes, liked))
            assertEquals("a rejected reply must not change the row", baseline, snap(owner).toString())
            // The rejected reply consumed the ticket (JS cancels first): the same ticket cannot be retried.
            assertFalse(owner.applyViewerLikeConfirmed(ticket, 3, true))
            assertEquals(baseline, snap(owner).toString())
        }
        reject(3, "true")          // liked is not a JSON boolean
        reject(3, 1)
        reject(3, null)
        reject(-1, true)           // negative
        reject(2.5, true)          // fractional
        reject(9_007_199_254_740_992.0, true) // above Number.MAX_SAFE_INTEGER
        reject(1e20, true)
        reject("3", true)          // numeric strings are not numbers for Number.isSafeInteger
        reject(true, true)         // boolean is not a number
        reject(null, true)
        reject(Double.NaN, true)
        reject(Double.POSITIVE_INFINITY, true)

        // Wrong photo/media and unknown IDs cannot even start a ticket.
        assertNull(owner.beginViewerLike(album, "missing", view("missing"), browseRaw("missing")))
        assertNull(owner.beginViewerLike(album, "a", view("other"), browseRaw("a")))
        assertNull(owner.beginViewerLike(album, "a", view("a"), browseRaw("other")))
        assertNull(owner.beginViewerLike(otherAlbum, "a", view("a"), browseRaw("a")))
        assertFalse(owner.cancelViewerLike(null))

        // Explicit 0/false are valid and never treated as missing.
        val zero = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.applyViewerLikeConfirmed(zero, 0L, false))
        var a = snap(owner).photo("a")!!
        assertEquals(0L, a.getLong("likes"))
        assertFalse(a.getBoolean("liked"))
        assertFalse(a.has("likeUnconfirmed"))

        // Duplicate reply with the already consumed ticket is rejected and cannot overwrite the newer row.
        assertFalse(owner.applyViewerLikeConfirmed(zero, 99, true))
        assertEquals(0L, snap(owner).photo("a")!!.getLong("likes"))

        val valid = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.applyViewerLikeConfirmed(valid, 4, true))
        a = snap(owner).photo("a")!!
        assertEquals(4L, a.getLong("likes"))
        assertTrue(a.getBoolean("liked"))

        // A newer ticket for the same row supersedes the earlier offer; the earlier offer cannot commit.
        val first = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        val second = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertFalse(owner.applyViewerLikeConfirmed(first, 7, true))
        assertTrue(owner.applyViewerLikeConfirmed(second, 8, true))
        assertEquals(8L, snap(owner).photo("a")!!.getLong("likes"))
    }

    @Test fun likeTicketIsBoundToTheRowRevisionAndGeneration() {
        val owner = opened()
        firstPage(owner, listOf(wire("a", liked = false, likes = 2)), next = null, total = 1, revision = "rev-1")

        // An authoritative refresh that leaves the row content unchanged still moves the revision; the
        // offer from before that refresh must not commit against the newer revision.
        val staleRevision = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        val refresh = owner.beginRefresh()!!
        assertTrue(owner.applyFirstPage(refresh, reply(listOf(wire("a", liked = false, likes = 2)), next = null, total = 1, revision = "rev-2")))
        assertFalse(owner.applyViewerLikeConfirmed(staleRevision, 5, true))
        assertEquals(2L, snap(owner).photo("a")!!.getLong("likes"))

        // Cancelled tickets are one-shot as well.
        val cancelled = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.cancelViewerLike(cancelled))
        assertFalse(owner.cancelViewerLike(cancelled))
        assertFalse(owner.applyViewerLikeConfirmed(cancelled, 5, true))

        // A generation change retires the archive: the offer cannot write and nothing is revived.
        val beforeChange = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        assertTrue(owner.cacheGenerationChanged(1))
        assertFalse(owner.applyViewerLikeConfirmed(beforeChange, 5, true))
        assertNull(owner.snapshot())
        assertNull(owner.toJson())
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Confirmed delete / retire / clear / generation / album switch
    // ---------------------------------------------------------------------------------------------

    @Test fun confirmedDeleteDecrementsRowTotalClearsCursorAndInvalidatesInFlightRead() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", liked = false, likes = 1), wire("b", liked = false, likes = 2), wire("c", liked = false, likes = 3)),
            next = "cursor-2", total = 5, revision = "rev-1",
        )
        val inFlight = owner.beginContinuation()!!
        val lateReply = reply(listOf(wire("d", liked = false, likes = 0)), append = true, next = null, total = 6)

        assertFalse(owner.applyDeleteConfirmed(album, otherVisit, 0, "b"))
        assertFalse(owner.applyDeleteConfirmed(album, visit, 1, "b"))
        assertFalse(owner.applyDeleteConfirmed(otherAlbum, visit, 0, "b"))
        assertFalse(owner.applyDeleteConfirmed(album, visit, 0, "missing"))

        assertTrue(owner.applyDeleteConfirmed(album, visit, 0, "b"))
        var s = snap(owner)
        assertEquals(listOf("a", "c"), s.ids())
        assertEquals(4L, s.getLong("total"))
        assertTrue(s.isNull("next"))
        assertFalse(s.getBoolean("busy"))
        assertFalse(s.getBoolean("loading"))
        assertEquals("rev-1", s.getString("revision"))

        // Duplicate/late confirmations must not decrement again or revive the removed row.
        assertFalse(owner.applyDeleteConfirmed(album, visit, 0, "b"))
        assertEquals(4L, snap(owner).getLong("total"))

        // The delete deleted the busy entry in the old code: the older read can no longer commit.
        assertFalse(owner.applyContinuation(inFlight, lateReply))
        assertEquals(listOf("a", "c"), snap(owner).ids())
        assertEquals(4L, snap(owner).getLong("total"))

        // The existing confirmed refresh that the host runs afterwards is a normal refresh read.
        val refresh = owner.beginRefresh()!!
        assertTrue(owner.applyFirstPage(refresh, reply(listOf(wire("a"), wire("c")), next = null, total = 2, revision = "rev-2")))
        assertEquals(listOf("a", "c"), snap(owner).ids())
        assertEquals(2L, snap(owner).getLong("total"))
    }

    @Test fun albumSwitchClearAndGenerationChangeRetireOldRepliesAndCannotResurrect() {
        val owner = opened()
        val oldTicket = owner.beginFirstPage()!!
        val oldReply = reply(listOf(wire("a")), next = null, total = 1, revision = "rev-1")
        // Switching archive while A's read is in flight: A's reply must not write B or revive A.
        assertTrue(owner.enter(otherAlbum, otherVisit, 0))
        assertFalse(owner.applyFirstPage(oldTicket, oldReply))
        var s = snap(owner)
        assertEquals(otherAlbum, s.getString("album"))
        assertEquals(otherVisit, s.getString("visit"))
        assertEquals(emptyList<String>(), s.ids())
        assertEquals("", s.getString("error"))
        assertFalse(s.getBoolean("busy"))

        // B applies normally; going through A again (A -> B -> A) starts from an empty A ledger.
        firstPage(owner, listOf(wire("b")), next = null, total = 1, revision = "rev-b")
        assertTrue(owner.enter(album, visit, 0))
        assertEquals(emptyList<String>(), snap(owner).ids())
        assertFalse(owner.applyFirstPage(oldTicket, oldReply))

        // Re-entering the same album/generation with a new visit keeps the visible rows and cursor but
        // expires the old visit's tickets (read and like) and its error state.
        firstPage(owner, listOf(wire("a", liked = true, likes = 1)), next = "cursor-a", total = 2, revision = "rev-a")
        val like = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))!!
        val read = owner.beginFirstPage()!!
        assertTrue(owner.enter(album, otherVisit, 0))
        s = snap(owner)
        assertEquals(listOf("a"), s.ids())
        assertEquals(otherVisit, s.getString("visit"))
        assertEquals("cursor-a", s.getString("next"))
        assertFalse(owner.applyFirstPage(read, reply(listOf(wire("z")), total = 1, revision = "rev-z")))
        assertFalse(owner.applyViewerLikeConfirmed(like, 9, true))
        assertEquals("cursor-a", snap(owner).getString("next"))
        assertEquals(1L, snap(owner).photo("a")!!.getLong("likes"))
        assertTrue(snap(owner).photo("a")!!.getBoolean("liked"))

        // Cache generation change retires the active archive; old tickets are dead and an older
        // generation can no longer be entered, while the new generation starts clean.
        val ticket = owner.beginFirstPage()!!
        assertTrue(owner.cacheGenerationChanged(1))
        assertNull(owner.snapshot())
        assertFalse(owner.applyFirstPage(ticket, reply(listOf(wire("old")), total = 1, revision = "rev-old")))
        assertFalse(owner.enter(album, "synthetic:3", 0))
        assertFalse(owner.cacheGenerationChanged(0))
        assertNull(owner.snapshot())
        assertTrue(owner.enter(album, "synthetic:3", 1))
        firstPage(owner, listOf(wire("new")), next = null, total = 1, revision = "rev-new")
        assertEquals(listOf("new"), snap(owner).ids())
        assertFalse(owner.applyFirstPage(ticket, reply(listOf(wire("old")), total = 1, revision = "rev-old")))
        assertEquals(listOf("new"), snap(owner).ids())
        assertEquals("rev-new", snap(owner).getString("revision"))

        // Confirmed clear/retire drop the archive and reject pending replies; a later enter is fresh.
        val pending = owner.beginFirstPage()!!
        assertTrue(owner.clear())
        assertNull(owner.snapshot())
        assertNull(owner.toJson())
        assertFalse(owner.applyFirstPage(pending, reply(listOf(wire("late")), total = 1, revision = "rev-late")))
        assertFalse(owner.clear())
        assertTrue(owner.enter(album, "synthetic:4", 1))
        assertEquals(emptyList<String>(), snap(owner).ids())
        assertTrue(owner.retire())
        assertNull(owner.snapshot())
        assertFalse(owner.retire())
        assertNull(owner.beginFirstPage())
    }

    @Test fun invalidEnterAndStaleTicketsReturnFalseWithoutChangingState() {
        val owner = MimiArchiveOwner()
        assertFalse(owner.enter("bad id", visit, 0))
        assertFalse(owner.enter(album, "bad", 0))
        assertFalse(owner.enter(album, visit, -1))
        assertNull(owner.snapshot())
        assertNull(owner.beginFirstPage())
        assertTrue(owner.enter(album, visit, 0))
        assertTrue("same entry is idempotent", owner.enter(album, visit, 0))
        firstPage(owner, listOf(wire("a")), next = "cursor-2", total = 1, revision = "rev-1")
        val baseline = snap(owner).toString()
        assertFalse(owner.applyFirstPage(null, reply(listOf(wire("x")))))
        assertFalse(owner.applyContinuation(null, reply(listOf(wire("x")))))
        assertFalse(owner.applyReset(null, reply(listOf(wire("x")))))
        assertEquals(baseline, snap(owner).toString())

        // Continuation requires a cursor; only one read may be in flight.
        val read = owner.beginFirstPage()!!
        assertNull(owner.beginFirstPage())
        assertNull(owner.beginRefresh())
        assertNull(owner.beginContinuation())
        assertFalse(owner.applyContinuation(read, reply(listOf(wire("x"))))) // wrong method, read stays active
        assertFalse(owner.failRead(null))
        assertTrue(owner.failRead(read))
        assertFalse(owner.failRead(read))
        assertEquals("open", snap(owner).getString("error"))
        assertTrue(snap(owner).getBoolean("retryable"))
        assertFalse(snap(owner).getBoolean("busy"))
        assertFalse(snap(owner).getBoolean("loading"))
        // Rows survive a failed read; a retry clears the error and starts the same kind of read.
        assertEquals(listOf("a"), snap(owner).ids())
        val retry = owner.beginFirstPage()!!
        assertEquals("", snap(owner).getString("error"))
        assertTrue(snap(owner).getBoolean("busy"))
        assertTrue(owner.cancelRead(retry))
        assertFalse(owner.cancelRead(retry))
        // A failed refresh records "refresh" (retryable via beginRefresh); failed continuation "more".
        val twice = owner.beginRefresh()!!
        assertTrue(owner.failRead(twice))
        assertEquals("refresh", snap(owner).getString("error"))
        val more = owner.beginContinuation()!!
        assertTrue(owner.failRead(more))
        assertEquals("more", snap(owner).getString("error"))
        assertEquals("cursor-2", snap(owner).getString("next"))
        // Wrong ticket kinds cannot consume the active read.
        val openAgain = owner.beginRead(ReadKind.OPEN)!!
        assertFalse(owner.applyContinuation(openAgain, reply(listOf(wire("x")))))
        assertTrue(owner.cancelRead(openAgain))
    }

    // ---------------------------------------------------------------------------------------------
    // 5. Explicit empty / malformed / failure distinctions
    // ---------------------------------------------------------------------------------------------

    @Test fun explicitEmptyIsAppliedButMalformedReplyFailsTheReadAndKeepsTheLedger() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", liked = false, likes = 2), wire("b", liked = false, likes = 2)),
            next = "cursor-2", total = 2, revision = "rev-1", note = "old note",
        )
        // Malformed replies: photos not an array, missing photo_id, thumb-less rows are filtered only
        // when the thumb is absent; a row carrying a thumb without a valid id makes the reply malformed.
        val malformed = listOf(
            JSONObject().put("photos", JSONObject().put("x", 1)),
            JSONObject(),
            reply(listOf(JSONObject().put("thumb", view("a"))), next = null, total = 1),
            reply(listOf(JSONObject().put("photo_id", "a").put("thumb", view("a")).put("caption", 5)), next = null, total = 1),
            reply(listOf(wire("a")), next = 5, total = 1), // truthy non-string cursor
            reply(listOf(wire("a")).map { it.put("identities", JSONObject().put("cat_id", "cat-a")) }, next = null, total = 1), // truthy non-array identities
        )
        for (bad in malformed) {
            val ticket = owner.beginContinuation()
            assertNotNull(ticket)
            assertFalse("malformed reply must be rejected", owner.applyContinuation(ticket, bad))
            val s = snap(owner)
            assertEquals("rows stay untouched", listOf("a", "b"), s.ids())
            assertEquals("more", s.getString("error"))
            assertTrue(s.getBoolean("retryable"))
            assertFalse(s.getBoolean("busy"))
            assertEquals("cursor-2", s.getString("next"))
            assertEquals("rev-1", s.getString("revision"))
            assertFalse(owner.applyContinuation(ticket, reply(listOf(wire("x")), append = true, next = null)))
        }
        // Rows whose thumb is falsy are filtered exactly like `reply.photos.filter(item => item.thumb)`.
        val more = owner.beginContinuation()!!
        assertTrue(
            owner.applyContinuation(
                more,
                reply(
                    listOf(
                        JSONObject().put("photo_id", "no-thumb").put("caption", "ignored"),
                        wire("c", liked = true, likes = 1),
                    ),
                    append = true, next = null, total = 3, revision = "rev-1",
                ),
            )
        )
        assertEquals(listOf("a", "b", "c"), snap(owner).ids())
        assertEquals("", snap(owner).getString("error"))

        // Authoritative empty: a non-append reply with an empty photos array is applied (not a failure).
        val refresh = owner.beginRefresh()!!
        assertTrue(owner.applyFirstPage(refresh, reply(emptyList(), next = null, total = 0, revision = "rev-2", note = "")))
        val s = snap(owner)
        assertEquals(emptyList<String>(), s.ids())
        assertEquals(0L, s.getLong("total"))
        assertTrue(s.isNull("next"))
        assertEquals("", s.getString("error"))
        assertFalse(s.getBoolean("retryable"))
        assertEquals("rev-2", s.getString("revision"))
        assertEquals("", s.getString("note"))
        assertFalse(s.getBoolean("busy"))
        assertFalse(s.getBoolean("loading"))
        assertNull(owner.beginContinuation())

        // An append reply with no rows does not clear the ledger in the existing JS semantics; it keeps the
        // rows (the reply is not an authoritative empty) and adopts total/next. Verified on a fresh ledger.
        val second = opened()
        firstPage(second, listOf(wire("k", liked = false, likes = 1)), next = "cursor-k", total = 1, revision = "rev-k")
        val append = second.beginContinuation()!!
        assertTrue(second.applyContinuation(append, reply(emptyList(), append = true, next = null, total = 0, revision = "rev-k")))
        assertEquals(listOf("k"), snap(second).ids())
        assertEquals(0L, snap(second).getLong("total"))
        assertTrue(snap(second).isNull("next"))
    }

    // ---------------------------------------------------------------------------------------------
    // 6. Projections (JS field names, legacy profile, PublicAlbum, SQLite cache)
    // ---------------------------------------------------------------------------------------------

    @Test fun snapshotAndProfileProjectionKeepExistingFieldNamesAndOverlayContract() {
        val owner = opened()
        val longCaption = "长".repeat(200)
        val mark = JSONObject().put("cat_id", "cat-a").put("name", "小花")
            .put("x", 0.25).put("y", 0.75).put("extra", true)
        val badMark = JSONObject().put("cat_id", "bad id").put("name", "坏")
        firstPage(
            owner,
            listOf(
                wire("a", liked = true, likes = 3, caption = longCaption).apply {
                    put("identities", JSONArray(listOf(mark, badMark)))
                    put("unknown_cats", true)
                },
                wire("b", likes = 0, liked = false).apply { remove("liked") },
            ),
            next = "cursor-2", total = 5, revision = "rev-1", note = "live note",
        )
        val s = snap(owner)
        val a = s.photo("a")!!
        assertEquals("url is the raw wire thumb (the JS ledger field)", view("a"), a.getString("url"))
        assertFalse(a.has("key"))
        assertEquals(browseRaw("a"), a.getString("browse"))
        assertEquals("a", a.getString("id"))
        assertEquals(160, a.getString("caption").length)
        assertEquals(3L, a.getLong("likes"))
        assertTrue(a.getBoolean("liked"))
        assertFalse(a.has("likeUnconfirmed"))
        assertTrue(a.getBoolean("unknownCats"))
        val marks = a.getJSONArray("identities")
        assertEquals(1, marks.length())
        assertEquals("cat-a", marks.getJSONObject(0).getString("cat_id"))
        assertEquals("小花", marks.getJSONObject(0).getString("name"))
        assertEquals(0.25, marks.getJSONObject(0).getDouble("x"), 0.0)
        assertFalse(marks.getJSONObject(0).has("extra"))
        val b = s.photo("b")!!
        assertTrue("missing wire liked is the unknown state", b.has("likeUnconfirmed"))
        assertTrue(b.getBoolean("likeUnconfirmed"))
        assertFalse(b.has("liked"))
        assertEquals(0L, b.getLong("likes"))
        assertEquals(5L, s.getLong("total"))
        assertEquals("live note", s.getString("note"))
        assertEquals("rev-1", s.getString("revision"))
        assertEquals("cursor-2", s.getString("next"))
        assertEquals(owner.toJson(), s.toString())

        // profile() photos projection: key/photoId/browse/caption/text/button. Overlay is the only source
        // of old actions/badges/labels; with no overlay there is no button and no fabricated text.
        val plain = owner.toProfilePhotos(media, thumbPolicy, browsePolicy)!!
        assertEquals(2, plain.length())
        val plainA = plain.getJSONObject(0)
        assertEquals(view("a") + "|", plainA.getString("key"))
        assertEquals("a", plainA.getString("photoId"))
        assertEquals(browseRaw("a"), plainA.getString("browse"))
        assertEquals(160, plainA.getString("caption").length)
        assertEquals("", plainA.getString("text"))
        assertTrue(plainA.isNull("button"))

        val overlays = mapOf(
            "a" to ArchiveOverlay(
                oldViewerAction = "cat-ui-7", tileBadge = "新增 · ♥ 3", tileLabel = "第 1 张",
            ),
        )
        val moved = owner.toProfilePhotos(media, thumbPolicy, browsePolicy, overlays)!!
        val movedA = moved.getJSONObject(0)
        assertEquals("cat-ui-7", movedA.getJSONObject("button").getString("action"))
        assertEquals("第 1 张", movedA.getJSONObject("button").getString("text"))
        assertEquals("新增 · ♥ 3", movedA.getString("text"))
        assertTrue(moved.getJSONObject(1).isNull("button"))
        assertEquals("", moved.getJSONObject(1).getString("text"))

        // Invalid public media never invents a key; browse is validated like the profile.
        val bad = opened()
        firstPage(
            bad,
            listOf(wire("a").put("thumb", "https://foreign.invalid/x.webp").put("browse", "not-a-url")),
            next = null, total = 1, revision = "rev-1",
        )
        val badPhotos = bad.toProfilePhotos(media, thumbPolicy, browsePolicy)!!
        assertEquals("", badPhotos.getJSONObject(0).getString("key"))
        assertEquals("", badPhotos.getJSONObject(0).getString("browse"))
        assertEquals("a", badPhotos.getJSONObject(0).getString("photoId"))
    }

    @Test fun publicAlbumProjectionUsesTheExistingReaderAndHostOverlay() {
        val owner = opened()
        firstPage(
            owner,
            listOf(wire("a", likes = 3, liked = true).put("caption", "甲"), wire("b", likes = 0, liked = false)),
            next = "cursor-2", total = 2, revision = "rev-1",
        )
        // No overlay: valid public media rows are complete tiles; no old action is invented.
        val plain = owner.toPublicAlbum(media, thumbPolicy, browsePolicy)!!
        assertEquals(album, plain.id)
        assertEquals(visit, plain.visit)
        assertEquals(2, plain.photos.size)
        assertEquals(2L, plain.total)
        assertEquals("rev-1", plain.revision)
        assertEquals(AlbumPageInfo(hasMore = true, busy = false, retryable = false), plain.info)
        assertEquals(listOf("a", "b"), plain.photos.map { it.id })
        assertEquals("甲", plain.photos[0].caption)
        assertEquals(view("a") + "|", plain.photos[0].thumbnail)
        assertEquals(browseRaw("a"), plain.photos[0].browse)
        assertEquals("", plain.photos[0].oldViewerAction)
        assertEquals("", plain.photos[0].tileBadge)
        assertEquals(listOf("a", "b"), plain.tiles()?.map { it.id })

        // Host overlay: valid old actions, badges and labels are carried through `readPublicAlbum`.
        val overlays = mapOf(
            "a" to ArchiveOverlay("cat-ui-7", "新增 · ♥ 3", "第 1 张"),
            "b" to ArchiveOverlay("cat-ui-9", "♥ 0", "第 2 张"),
        )
        val overlaid = owner.toPublicAlbum(media, thumbPolicy, browsePolicy, overlays)!!
        assertEquals("cat-ui-7", overlaid.photos[0].oldViewerAction)
        assertEquals("新增 · ♥ 3", overlaid.photos[0].tileBadge)
        assertEquals("第 1 张", overlaid.photos[0].tileLabel)
        assertEquals("cat-ui-9", overlaid.photos[1].oldViewerAction)
        assertEquals(listOf("a", "b"), overlaid.tiles()?.map { it.id })

        // An unparsable old action (or an over-long badge/label) is not fabricated into a valid one:
        // the reader marks the frame incomplete, so the existing compatibility display stays in charge.
        val brokenAction = owner.toPublicAlbum(
            media, thumbPolicy, browsePolicy,
            mapOf("a" to ArchiveOverlay("cat-view-1", "x", "y")),
        )!!
        assertEquals("", brokenAction.photos[0].oldViewerAction)
        assertNull(brokenAction.tiles())
        val longBadge = "x".repeat(161)
        val brokenBadge = owner.toPublicAlbum(
            media, thumbPolicy, browsePolicy,
            mapOf("b" to ArchiveOverlay(tileBadge = longBadge)),
        )!!
        assertNull(brokenBadge.tiles())

        // A row whose public media cannot be represented and that has no old button is dropped by the
        // reader, which keeps the frame incomplete instead of presenting a shortened grid as complete.
        val badMedia = opened()
        firstPage(
            badMedia,
            listOf(wire("ok"), wire("bad").put("thumb", "https://foreign.invalid/x.webp").put("browse", "not-a-url")),
            next = null, total = 2, revision = "rev-1",
        )
        val partial = badMedia.toPublicAlbum(media, thumbPolicy, browsePolicy)!!
        assertEquals(listOf("ok"), partial.photos.map { it.id })
        assertNull(partial.tiles())
        // Even with the host's old button, a row with neither public thumbnail nor public browse cannot
        // be represented: it is skipped and the compat path remains in charge.
        val withButton = badMedia.toPublicAlbum(
            media, thumbPolicy, browsePolicy,
            mapOf("bad" to ArchiveOverlay("cat-ui-3", "♥ 2", "第 2 张")),
        )!!
        assertEquals(listOf("ok"), withButton.photos.map { it.id })
        assertNull(withButton.tiles())

        // Busy / retryable mirror `galleryBusy` / `galleryRetry` from the live snapshot.
        val pending = owner.beginFirstPage()!!
        val busy = owner.toPublicAlbum(media, thumbPolicy, browsePolicy)!!
        assertEquals(AlbumPageInfo(hasMore = true, busy = true, retryable = false), busy.info)
        assertTrue(owner.failRead(pending))
        val failed = owner.toPublicAlbum(media, thumbPolicy, browsePolicy)!!
        assertEquals(AlbumPageInfo(hasMore = true, busy = false, retryable = true), failed.info)

        // An authoritative empty archive is a complete empty album (tiles() == []), not a compat frame.
        val empty = opened()
        firstPage(empty, emptyList(), next = null, total = 0, revision = "rev-1")
        val emptyAlbum = empty.toPublicAlbum(media, thumbPolicy, browsePolicy)!!
        assertEquals(emptyList<String>(), emptyAlbum.photos.map { it.id })
        assertEquals(emptyList<PublicAlbumPhoto>(), emptyAlbum.tiles())
        assertEquals(AlbumPageInfo(hasMore = false, busy = false, retryable = false), emptyAlbum.info)

        // No active archive: projections are null.
        assertTrue(owner.retire())
        assertNull(owner.snapshot())
        assertNull(owner.toProfilePhotos(media, thumbPolicy, browsePolicy))
        assertNull(owner.toPublicAlbum(media, thumbPolicy, browsePolicy))
        assertNull(owner.toPublicCacheJson())
    }

    @Test fun publicCacheProjectionFeedsTheExistingSqliteWriterAndRoundTripsAsUnknownLikes() {
        val owner = opened()
        firstPage(
            owner,
            listOf(
                wire("a", liked = true, likes = 3, caption = "甲").apply {
                    put("identities", JSONArray().put(JSONObject().put("cat_id", "cat-a").put("name", "小花").put("x", 0.5).put("y", 0.2)))
                    put("unknown_cats", true)
                },
                wire("b", liked = false, likes = 0),
            ),
            next = "cursor-live", total = 2, revision = "rev-1", note = "live note",
        )
        val raw = owner.toPublicCacheJson()!!
        val own = JSONObject(raw)
        assertEquals(album, own.getString("cat_id"))
        assertEquals("live note", own.getString("note"))
        assertEquals(2L, own.getLong("total"))
        assertEquals("rev-1", own.getString("revision"))
        assertFalse("cursor is never persisted", own.has("next"))
        for (i in 0 until own.getJSONArray("photos").length()) {
            val row = own.getJSONArray("photos").getJSONObject(i)
            assertFalse("live liked is never persisted", row.has("liked"))
            assertFalse("live likeUnconfirmed is never persisted", row.has("likeUnconfirmed"))
        }
        // The existing public writer accepts the projection through its original single CAS path.
        val memory = object : NativeCatAlbumCache.AlbumRecords {
            val generation = mutableMapOf<String, Long>()
            val rows = mutableMapOf<Pair<String, String>, Pair<Long, String?>>()
            override fun get(scope: String, album: String): NativeCatAlbumCache.Slot {
                val row = rows[scope to album]
                return NativeCatAlbumCache.Slot(generation[scope] ?: 0, row?.first ?: 0, row?.second)
            }
            override fun write(scope: String, album: String, current: NativeCatAlbumCache.Slot, snapshot: String?):
                NativeCatAlbumCache.Slot? {
                if (current.lease != get(scope, album).lease) return null
                rows[scope to album] = current.revision + 1 to snapshot
                return get(scope, album)
            }
            override fun clear(scope: String): Boolean = true
        }
        val cache = NativeCatAlbumCache(
            memory,
            { thumbPolicy.urls(JSONArray().put(it).toString()).size == 1 },
            { browsePolicy.publicUrl(it) != null },
        )
        val public = cache.publicSnapshot(album, raw)
        assertNotNull("the projected public cache row must satisfy the existing public snapshot rules", public)
        val stored = JSONObject(public!!)
        assertEquals(2, stored.getJSONArray("photos").length())
        assertFalse(stored.has("next"))
        assertEquals("rev-1", stored.getString("revision"))
        assertFalse(stored.getJSONArray("photos").getJSONObject(0).has("liked"))

        // Seeding a fresh owner from that stored snapshot restores public facts but never the personal like.
        val restored = opened()
        assertTrue(restored.seedFromPublicCache(stored))
        val s = snap(restored)
        assertEquals(listOf("a", "b"), s.ids())
        assertEquals(3L, s.photo("a")!!.getLong("likes"))
        assertTrue(s.photo("a")!!.getBoolean("likeUnconfirmed"))
        assertFalse(s.photo("a")!!.has("liked"))
        assertTrue(s.photo("a")!!.getBoolean("unknownCats"))
        assertEquals("cat-a", s.photo("a")!!.getJSONArray("identities").getJSONObject(0).getString("cat_id"))
        assertEquals("live note", s.getString("note"))
        assertTrue(s.isNull("next"))
    }

    @Test fun prefetchMergeIsSeedPlusOpenFirstPageWithSameRevisionTail() {
        val owner = opened()
        // Prefetch join: the SQLite public cache of the album (rows a, b, c) is seeded while the open
        // first-page read is already in flight; the request ticket's basis becomes the seeded snapshot.
        val open = owner.beginFirstPage()!!
        assertTrue(
            owner.seedFromPublicCache(
                cacheSnapshot(
                    listOf(cachedRow("a", likes = 2), cachedRow("b", likes = 2), cachedRow("c", likes = 2)),
                    total = 3, revision = "rev-seed", note = "cached note",
                )
            )
        )
        var s = snap(owner)
        assertEquals(listOf("a", "b", "c"), s.ids())
        assertTrue(s.getBoolean("busy"))
        assertTrue(s.getBoolean("loading"))
        assertTrue(s.photo("a")!!.getBoolean("likeUnconfirmed"))
        assertEquals("cached note", s.getString("note"))

        // The ordinary first page (same revision, rows a+b as the prefix, next cursor present) confirms
        // a+b, keeps the cached tail c and adopts total/note/cursor from the reply.
        assertTrue(
            owner.applyFirstPage(
                open,
                reply(
                    listOf(wire("a", likes = 4, liked = true), wire("b", likes = 0, liked = false)),
                    next = "cursor-next", total = 3, revision = "rev-seed", note = "fresh note",
                ),
            )
        )
        s = snap(owner)
        assertEquals(listOf("a", "b", "c"), s.ids())
        val a = s.photo("a")!!
        assertEquals(4L, a.getLong("likes"))
        assertTrue(a.getBoolean("liked"))
        assertFalse(a.has("likeUnconfirmed"))
        assertFalse(s.photo("b")!!.has("likeUnconfirmed"))
        assertTrue("the cached tail stays read-only/unknown", s.photo("c")!!.getBoolean("likeUnconfirmed"))
        assertFalse(s.photo("c")!!.has("liked"))
        assertEquals("fresh note", s.getString("note"))
        assertEquals("cursor-next", s.getString("next"))
        assertEquals(3L, s.getLong("total"))

        // Seed before begin works as well, is refused once data exists, and refuses non-open reads.
        val second = opened()
        assertTrue(second.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("k")), total = 1, revision = "rev-k")))
        assertTrue("seed-before-begin keeps the seeded rows as the read basis", second.enter(album, visit, 0))
        val secondOpen = second.beginFirstPage()!!
        assertTrue(
            second.applyFirstPage(
                secondOpen,
                reply(listOf(wire("k", likes = 1, liked = true)), next = "cursor-k", total = 2, revision = "rev-k"),
            )
        )
        assertEquals(listOf("k"), snap(second).ids())
        assertEquals("cursor-k", snap(second).getString("next"))
        assertFalse(second.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("z")))))
        val third = opened()
        val refresh = third.beginRefresh()!!
        assertFalse("only an open first page reads the cache", third.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("n")))))
        assertTrue(third.failRead(refresh))
        assertTrue(third.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("n")), total = 1, revision = "rev-n")))
        assertEquals(listOf("n"), snap(third).ids())
    }

    // ---------------------------------------------------------------------------------------------
    // 7. Note, entry/seed validation and concurrency
    // ---------------------------------------------------------------------------------------------

    @Test fun confirmedNoteIsBoundToTheCurrentArchiveAndUnsetNoteKeepsTheFallback() {
        val owner = opened()
        assertTrue("an unset note is null so the catalogue description fallback survives", owner.snapshot()!!.isNull("note"))
        firstPage(owner, listOf(wire("a")), next = null, total = 1, revision = "rev-1", note = "old note")
        assertEquals("old note", snap(owner).getString("note"))
        assertFalse(owner.applyNoteConfirmed(album, otherVisit, 0, "stale visit"))
        assertFalse(owner.applyNoteConfirmed(album, visit, 1, "stale generation"))
        assertFalse(owner.applyNoteConfirmed(otherAlbum, visit, 0, "stale album"))
        assertEquals("old note", snap(owner).getString("note"))
        assertTrue(owner.applyNoteConfirmed(album, visit, 0, "新介绍"))
        assertEquals("新介绍", snap(owner).getString("note"))
        assertTrue(owner.applyNoteConfirmed(album, visit, 0, ""))
        assertEquals("", snap(owner).getString("note"))
        assertFalse("an explicit empty note is set, not unset", snap(owner).isNull("note"))
        // A reply without a note clears the server note to "" (never back to "unset").
        firstPage(owner, listOf(wire("a")), next = null, total = 1, revision = "rev-2")
        assertEquals("", snap(owner).getString("note"))
        assertTrue(owner.retire())
        assertFalse(owner.applyNoteConfirmed(album, visit, 0, "after retire"))
    }

    @Test fun seedValidatesThePublicSnapshotAndOnlyRunsOnce() {
        val owner = opened()
        assertFalse(owner.seedFromPublicCache(null))
        assertFalse(owner.seedFromPublicCache(cacheSnapshot(listOf(cachedRow("a"))).put("cat_id", otherAlbum)))
        assertFalse(owner.seedFromPublicCache(JSONObject().put("cat_id", album))) // no photos array
        assertFalse(
            owner.seedFromPublicCache(
                cacheSnapshot(listOf(cachedRow("a"), cachedRow("a"))) // duplicate ID
            )
        )
        assertFalse(owner.seedFromPublicCache(cacheSnapshot(listOf(nonPublicIdRow()))))
        assertNull(owner.snapshot()!!.getJSONArray("photos").opt(0))
        assertEquals(0, snap(owner).getJSONArray("photos").length())

        val snapshot = cacheSnapshot(listOf(cachedRow("a", likes = 2), cachedRow("b", likes = 0)), total = 5, revision = "rev-seed")
            .put("next", "archived-cursor-must-not-be-used")
        assertTrue(owner.seedFromPublicCache(snapshot))
        val s = snap(owner)
        assertEquals(listOf("a", "b"), s.ids())
        assertEquals(5L, s.getLong("total"))
        assertTrue("an archived cursor is never trusted", s.isNull("next"))
        assertTrue(s.photo("a")!!.getBoolean("likeUnconfirmed"))
        assertFalse(owner.seedFromPublicCache(snapshot))
    }

    private fun nonPublicIdRow() = JSONObject().apply {
        put("id", "..")
        put("url", view("x"))
        put("browse", browseRaw("x"))
        put("caption", "bad")
    }

    @Test fun concurrentConsumersApplyAOnceAndOneShotTicketsHold() {
        val owner = opened()
        firstPage(owner, listOf(wire("a", liked = false, likes = 2)), next = "cursor-2", total = 1, revision = "rev-1")

        // Concurrent confirmed-like replies for one ticket: exactly one commits.
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { round ->
                val like = owner.beginViewerLike(album, "a", view("a"), browseRaw("a"))
                    ?: throw AssertionError("a confirmed row must be able to start a like")
                val ready = CountDownLatch(1)
                val results = AtomicInteger()
                val tasks = (0 until 8).map {
                    pool.submit {
                        ready.await()
                        if (owner.applyViewerLikeConfirmed(like, 3 + round, true)) results.incrementAndGet()
                    }
                }
                ready.countDown()
                tasks.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, results.get())
                val row = snap(owner).photo("a")!!
                assertEquals((3 + round).toLong(), row.getLong("likes"))
                assertTrue(row.getBoolean("liked"))
                assertFalse(row.has("likeUnconfirmed"))
            }
            // Concurrent first-page replies for one read ticket: exactly one applies and the state matches
            // the winning reply, never a mix of both.
            repeat(8) { round ->
                val ticket = owner.beginFirstPage()!!
                val left = reply(listOf(wire("a", liked = true, likes = 3), wire("left", liked = false, likes = 0)), next = null, total = 2, revision = "rev-left-$round")
                val right = reply(listOf(wire("a", liked = true, likes = 3), wire("right", liked = false, likes = 0)), next = null, total = 2, revision = "rev-right-$round")
                val ready = CountDownLatch(1)
                val applied = AtomicInteger()
                val a = pool.submit {
                    ready.await()
                    if (owner.applyFirstPage(ticket, left)) applied.incrementAndGet()
                }
                val b = pool.submit {
                    ready.await()
                    if (owner.applyFirstPage(ticket, right)) applied.incrementAndGet()
                }
                ready.countDown()
                a.get(5, TimeUnit.SECONDS)
                b.get(5, TimeUnit.SECONDS)
                assertEquals(1, applied.get())
                val s = snap(owner)
                val ids = s.ids()
                assertEquals(2, ids.size)
                assertEquals("a", ids[0])
                assertTrue(ids[1] == "left" || ids[1] == "right")
                val winner = s.getString("revision")
                assertTrue(winner == "rev-left-$round" || winner == "rev-right-$round")
                assertEquals(if (winner == "rev-left-$round") "left" else "right", ids[1])
            }
            // Only one concurrent beginFirstPage can own the single read slot.
            repeat(8) {
                val ready = CountDownLatch(1)
                val tickets = AtomicInteger()
                val winner = AtomicReference<ReadTicket?>()
                val tasks = (0 until 8).map {
                    pool.submit {
                        ready.await()
                        val ticket = owner.beginFirstPage()
                        if (ticket != null) {
                            tickets.incrementAndGet()
                            winner.set(ticket)
                        }
                    }
                }
                ready.countDown()
                tasks.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, tickets.get())
                val active = owner.snapshot()!!
                assertTrue(active.getBoolean("busy"))
                assertTrue(owner.cancelRead(winner.get()))
                assertFalse(owner.snapshot()!!.getBoolean("busy"))
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
