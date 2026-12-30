package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.CatBrowseUrl
import cn.nynu.campusdemo.feature.cats.CatThumbnailPolicy
import cn.nynu.campusdemo.feature.cats.MimiArchiveOwner
import cn.nynu.campusdemo.feature.cats.MimiArchivePrefetch
import cn.nynu.campusdemo.feature.cats.MimiArchiveRefreshHint
import cn.nynu.campusdemo.feature.cats.NativeCatAlbumCache

class MimiArchivePrefetchTest {
    private val base = "https://synthetic.example.invalid/campus"
    private val media = "$base/media/"
    private val scope = "scope-a"
    private val album = "album-a"

    private inner class Memory : NativeCatAlbumCache.AlbumRecords {
        val generation = mutableMapOf<String, Long>()
        val rows = mutableMapOf<Pair<String, String>, Pair<Long, String?>>()
        var writes = 0
        var blocked = false
        override fun get(scope: String, album: String): NativeCatAlbumCache.Slot {
            val row = rows[scope to album]
            return NativeCatAlbumCache.Slot(generation[scope] ?: 0, row?.first ?: 0, row?.second)
        }
        override fun write(scope: String, album: String, current: NativeCatAlbumCache.Slot, snapshot: String?):
            NativeCatAlbumCache.Slot? {
            if (blocked || current.lease != get(scope, album).lease) return null
            rows[scope to album] = current.revision + 1 to snapshot
            writes++
            return get(scope, album)
        }
        override fun clear(scope: String): Boolean {
            if (blocked) return false
            generation[scope] = (generation[scope] ?: 0) + 1
            rows.keys.removeAll { it.first == scope }
            return true
        }
        fun cache(): NativeCatAlbumCache {
            val policy = CatThumbnailPolicy(base)
            val browse = CatBrowseUrl(base)
            return NativeCatAlbumCache(this, { policy.urls(JSONArray().put(it).toString()).size == 1 },
                { browse.publicUrl(it) != null })
        }
        fun stored(): JSONObject? = rows[scope to album]?.second?.let { JSONObject(it) }
    }

    private fun view(id: String) = "${media}view/$id.webp"
    private fun browse(id: String) = "${media}browse/$id.webp"
    private fun ids(rows: List<String>) = rows.map { view(it) }

    private fun publicRow(id: String, caption: String = "caption $id", likes: Int = 2) = JSONObject()
        .put("id", id).put("url", view(id)).put("browse", browse(id)).put("caption", caption)
        .put("likes", likes).put("identities", JSONArray()).put("unknownCats", false)

    private fun cachedAlbum(rows: List<String> = (0 until 18).map { "p$it" }, total: Int = 25,
                            revision: String? = "rev-a", note: String? = "old note"): JSONObject {
        val obj = JSONObject().put("cat_id", album).put("photos", JSONArray(rows.map { publicRow(it) }))
            .put("total", total)
        if (revision != null) obj.put("revision", revision)
        if (note != null) obj.put("note", note)
        return obj
    }

    private fun replyRow(id: String, caption: String = "caption $id", likes: Int = 2, liked: Any? = null,
                         unknown: Boolean = false): JSONObject {
        val row = JSONObject().put("photo_id", id).put("thumb", view(id)).put("browse", browse(id))
            .put("caption", caption).put("likes", likes).put("unknown_cats", unknown)
        if (liked is Boolean) row.put("liked", liked)
        return row
    }

    private fun reply(rows: List<JSONObject>, total: Int = 25, revision: String? = "rev-a",
                      next: String? = "cursor-2", note: String? = "new note", append: Boolean? = null): JSONObject {
        val obj = JSONObject().put("photos", JSONArray(rows)).put("total", total).put("note", note ?: "")
        if (revision != null) obj.put("photo_revision", revision)
        if (next != null) obj.put("next_cursor", next)
        if (append != null) obj.put("append", append)
        return obj
    }

    private fun rowsOf(publicJson: String): JSONObject = JSONObject(publicJson)

    private fun idsOf(obj: JSONObject): List<String> {
        val photos = obj.getJSONArray("photos")
        return (0 until photos.length()).map { photos.getJSONObject(it).getString("id") }
    }

    private fun activateOld(memory: Memory, cache: NativeCatAlbumCache, old: JSONObject) {
        assertEquals("0:1", JSONObject(cache.activate(scope, album, "0:0", old.toString())).getString("lease"))
        memory.writes = 0
    }

    // ---------------------------------------------------------------------------------------------
    // Pure merge
    // ---------------------------------------------------------------------------------------------

    @Test fun sameRevisionPrefixAndNextKeepTheCachedTailAndCursor() {
        val old = cachedAlbum()
        val page = reply((0 until 6).map { replyRow("p$it", likes = 7, liked = false) })
        val merged = MimiArchivePrefetch.merge(album, old, page)!!
        val public = rowsOf(merged.publicJson)
        assertEquals((0..5).map { "p$it" } + (6 until 18).map { "p$it" }, idsOf(public))
        assertEquals(18, public.getJSONArray("photos").length())
        assertEquals(25, public.getInt("total"))
        assertEquals("rev-a", public.getString("revision"))
        assertEquals("new note", public.getString("note"))
        val snap = merged.snapshot
        assertEquals("cursor-2", snap.getString("next"))
        assertEquals(18, snap.getJSONArray("photos").length())
        // The prefix adopted the reply's confirmed like; the cached tail stays read-only/unknown.
        assertFalse(snap.getJSONArray("photos").getJSONObject(0).optBoolean("likeUnconfirmed"))
        assertEquals(false, snap.getJSONArray("photos").getJSONObject(0).getBoolean("liked"))
        assertTrue(snap.getJSONArray("photos").getJSONObject(6).getBoolean("likeUnconfirmed"))
        assertFalse(snap.getJSONArray("photos").getJSONObject(6).has("liked"))
        // The public projection never carries live-only fields.
        val publicPhoto = public.getJSONArray("photos").getJSONObject(0)
        assertFalse(publicPhoto.has("liked"))
        assertFalse(publicPhoto.has("likeUnconfirmed"))
        assertFalse(public.has("next"))
    }

    @Test fun sameRevisionUnknownLikesStillKeepTheTail() {
        val old = cachedAlbum()
        val page = reply((0 until 6).map { replyRow("p$it") })
        val merged = MimiArchivePrefetch.merge(album, old, page)!!
        assertEquals(18, merged.snapshot.getJSONArray("photos").length())
        assertEquals("cursor-2", merged.snapshot.getString("next"))
        // Same first page (rows unchanged) still advances from "no cursor" to the reply cursor.
        assertEquals("new note", merged.snapshot.getString("note"))
    }

    @Test fun differentRevisionDropsTheTailAndAdoptsTheReply() {
        val old = cachedAlbum()
        val page = reply((0 until 6).map { replyRow("p$it") }, revision = "rev-b")
        val merged = MimiArchivePrefetch.merge(album, old, page)!!
        assertEquals(listOf("p0", "p1", "p2", "p3", "p4", "p5"), idsOf(rowsOf(merged.publicJson)))
        assertEquals("rev-b", merged.snapshot.getString("revision"))
        assertEquals("cursor-2", merged.snapshot.getString("next"))
        assertEquals(6, merged.snapshot.getJSONArray("photos").length())
    }

    @Test fun missingNextOrMissingCachedRevisionOrPrefixMismatchNeverKeepTheTail() {
        val old = cachedAlbum()
        val noNext = MimiArchivePrefetch.merge(album, old, reply((0 until 6).map { replyRow("p$it") }, next = null))!!
        assertEquals(6, noNext.snapshot.getJSONArray("photos").length())
        assertTrue(noNext.snapshot.isNull("next"))

        val noRevision = MimiArchivePrefetch.merge(album, cachedAlbum(revision = null),
            reply((0 until 6).map { replyRow("p$it", liked = false) }))!!
        assertEquals(6, noRevision.snapshot.getJSONArray("photos").length())

        val mismatchRows = (0 until 5).map { replyRow("p$it") } + replyRow("q5")
        val mismatch = MimiArchivePrefetch.merge(album, old, reply(mismatchRows))!!
        assertEquals(listOf("p0", "p1", "p2", "p3", "p4", "q5"), idsOf(rowsOf(mismatch.publicJson)))

        val longerReply = reply((0 until 8).map { replyRow("p$it") })
        val sameSize = MimiArchivePrefetch.merge(album, cachedAlbum(rows = (0 until 6).map { "p$it" }), longerReply)!!
        assertEquals(8, sameSize.snapshot.getJSONArray("photos").length())
        // The cached public tail had cached likes; the prefix adopts the reply's caption/likes.
        val updated = MimiArchivePrefetch.merge(album, cachedAlbum(),
            reply((0 until 6).map { replyRow("p$it", caption = "fresh $it", likes = 9) }))!!
        val first = rowsOf(updated.publicJson).getJSONArray("photos").getJSONObject(0)
        assertEquals("fresh 0", first.getString("caption"))
        assertEquals(9, first.getInt("likes"))
        assertEquals(18, updated.snapshot.getJSONArray("photos").length())
    }

    @Test fun appendFlagIsIgnoredAndEmptyRepliesAdoptAnAuthoritativeEmptyPage() {
        val old = cachedAlbum()
        val appended = reply((18 until 24).map { replyRow("p$it") }, append = true)
        val merged = MimiArchivePrefetch.merge(album, old, appended)!!
        // A prefetch reply is always a first page: a stray append must not append to the cached rows.
        assertEquals((18 until 24).map { "p$it" }, idsOf(rowsOf(merged.publicJson)))
        assertEquals(6, merged.snapshot.getJSONArray("photos").length())

        val empty = MimiArchivePrefetch.merge(album, old, reply(emptyList(), total = 0, next = null))!!
        assertEquals(0, rowsOf(empty.publicJson).getJSONArray("photos").length())
        assertEquals(0, empty.snapshot.getJSONArray("photos").length())
        assertTrue(empty.snapshot.isNull("next"))
    }

    @Test fun malformedRepliesReturnNullWithoutTouchingTheCache() {
        val memory = Memory()
        val cache = memory.cache()
        activateOld(memory, cache, cachedAlbum())
        val old = memory.stored()!!
        assertNull(MimiArchivePrefetch.merge(album, old, JSONObject().put("photos", "no")))
        assertNull(MimiArchivePrefetch.merge(album, old,
            JSONObject().put("photos", JSONArray().put(JSONObject().put("thumb", view("p0"))))))
        assertNull(MimiArchivePrefetch.merge(album, old,
            JSONObject().put("photos", JSONArray().put(replyRow("p0"))).put("next_cursor", 7)))
        assertNull(MimiArchivePrefetch.merge("bad id", old, reply((0 until 6).map { replyRow("p$it") })))
        assertEquals(0, memory.writes)
        assertEquals(old.toString(), memory.stored()!!.toString())
    }

    // ---------------------------------------------------------------------------------------------
    // Persistence / lease / CAS
    // ---------------------------------------------------------------------------------------------

    @Test fun saveWritesOnceAndIdenticalSnapshotsSkipTheSecondCas() {
        val memory = Memory()
        val cache = memory.cache()
        activateOld(memory, cache, cachedAlbum())
        val merged = MimiArchivePrefetch.merge(album, memory.stored()!!,
            reply((0 until 6).map { replyRow("p$it", likes = 7, liked = false) }))!!
        val first = MimiArchivePrefetch.save(cache, scope, album, merged.publicJson, "0:1")!!
        assertTrue(first.wrote)
        assertEquals("0:2", first.lease)
        assertEquals(1, memory.writes)
        val stored = memory.stored()!!
        assertEquals(18, stored.getJSONArray("photos").length())
        assertEquals(25, stored.getInt("total"))
        assertEquals("new note", stored.getString("note"))

        val again = MimiArchivePrefetch.save(cache, scope, album, merged.publicJson, "0:2")!!
        assertFalse(again.wrote)
        assertEquals("0:2", again.lease)
        assertEquals(1, memory.writes)
        assertTrue(MimiArchivePrefetch.samePublic(memory.stored(), merged.publicJson))
    }

    @Test fun staleLeaseRetriesAgainstTheCurrentStoreLeaseAndVacantSlotsAreNeverActivated() {
        val memory = Memory()
        val cache = memory.cache()
        activateOld(memory, cache, cachedAlbum())
        val first = MimiArchivePrefetch.save(cache, scope, album,
            MimiArchivePrefetch.merge(album, memory.stored()!!,
                reply((0 until 6).map { replyRow("p$it", liked = false) }))!!.publicJson, "0:1")!!
        assertEquals("0:2", first.lease)
        assertEquals(1, memory.writes)
        // A second public change with a stale preferred lease retries once against the store lease.
        val second = MimiArchivePrefetch.save(cache, scope, album,
            MimiArchivePrefetch.merge(album, memory.stored()!!,
                reply((0 until 6).map { replyRow("p$it", likes = 9) }, next = "cursor-3"))!!.publicJson,
            "0:1")!!
        assertTrue(second.wrote)
        assertEquals("0:3", second.lease)
        assertEquals(2, memory.writes)
        assertEquals(9, memory.stored()!!.getJSONArray("photos").getJSONObject(0).getInt("likes"))

        // A vacant slot is never activated by this helper (migration/activation stays with cache path).
        val fresh = Memory()
        val freshCache = fresh.cache()
        val publicJson = MimiArchivePrefetch.merge(album, null,
            reply((0 until 6).map { replyRow("p$it") }))!!.publicJson
        assertNull(MimiArchivePrefetch.save(freshCache, scope, album, publicJson, "0:0"))
        assertEquals(0, fresh.writes)
        val importable = JSONObject(freshCache.load(scope, album))
        assertTrue(importable.getBoolean("importArchive"))
        assertEquals("0:0", importable.getString("lease"))
    }

    @Test fun adoptionOnEntrySeedsThePersistedTailAndDoesNotSaveTheSameSnapshotTwice() {
        val memory = Memory()
        val cache = memory.cache()
        activateOld(memory, cache, cachedAlbum())
        // Background prefetch: merge + one CAS (0:1 -> 0:2), cursor only in the buffered reply.
        val page = reply((0 until 6).map { replyRow("p$it", likes = 7, liked = false) })
        val merged = MimiArchivePrefetch.merge(album, memory.stored()!!, page)!!
        val prefetched = MimiArchivePrefetch.save(cache, scope, album, merged.publicJson, "0:1")!!
        assertEquals("0:2", prefetched.lease)
        assertEquals(1, memory.writes)

        // The album becomes visible: enterOwner seeds from SQLite and applies the buffered reply.
        val owner = MimiArchiveOwner()
        assertTrue(owner.enter(album, "visit1:1", 0L))
        assertTrue(owner.seedFromPublicCache(memory.stored()!!))
        assertTrue(owner.snapshot()!!.isNull("next"))
        val ticket = owner.beginFirstPage()!!
        assertTrue(owner.applyFirstPage(ticket, page))
        val adopted = owner.snapshot()!!
        assertEquals(18, adopted.getJSONArray("photos").length())
        assertEquals("cursor-2", adopted.getString("next"))
        assertEquals(25, adopted.getInt("total"))
        val publicJson = owner.toPublicCacheJson()!!
        assertTrue(MimiArchivePrefetch.samePublic(memory.stored(), publicJson))
        val saved = MimiArchivePrefetch.save(cache, scope, album, publicJson, prefetched.lease)!!
        assertFalse(saved.wrote)
        assertEquals("0:2", saved.lease)
        assertEquals(1, memory.writes)
        // No cursor is ever persisted in SQLite; the next visible read is the authority again.
        assertFalse(memory.stored()!!.has("next"))
    }

    @Test fun adoptionAfterAnUnknownLikeReplyStillMatchesThePersistedSnapshot() {
        val memory = Memory()
        val cache = memory.cache()
        activateOld(memory, cache, cachedAlbum())
        val page = reply((0 until 6).map { replyRow("p$it") })
        val merged = MimiArchivePrefetch.merge(album, memory.stored()!!, page)!!
        val prefetched = MimiArchivePrefetch.save(cache, scope, album, merged.publicJson, "0:1")!!
        val owner = MimiArchiveOwner()
        assertTrue(owner.enter(album, "visit1:1", 0L))
        assertTrue(owner.seedFromPublicCache(memory.stored()!!))
        assertTrue(owner.applyFirstPage(owner.beginFirstPage()!!, page))
        val publicJson = owner.toPublicCacheJson()!!
        assertTrue(MimiArchivePrefetch.samePublic(memory.stored(), publicJson))
        assertEquals("cursor-2", owner.snapshot()!!.getString("next"))
        assertFalse(MimiArchivePrefetch.save(cache, scope, album, publicJson, prefetched.lease)!!.wrote)
        assertEquals(1, memory.writes)
    }

    @Test fun mirrorPayloadCarriesOnlyMergedRowsCursorAndLease() {
        val merged = MimiArchivePrefetch.merge(album, cachedAlbum(),
            reply((0 until 6).map { replyRow("p$it") }))!!
        val payload = MimiArchivePrefetch.mirrorPayload(album, merged.snapshot, "0:2")
        assertTrue(payload.getBoolean("owned"))
        assertTrue(payload.getBoolean("prefetch"))
        assertEquals(album, payload.getString("album"))
        assertEquals(18, payload.getJSONArray("photos").length())
        assertEquals(25, payload.getInt("total"))
        assertEquals("cursor-2", payload.getString("next"))
        assertEquals("new note", payload.getString("note"))
        assertEquals("rev-a", payload.getString("revision"))
        assertFalse(payload.getBoolean("busy"))
        assertFalse(payload.getBoolean("loading"))
        assertEquals("", payload.getString("error"))
        assertEquals("0:2", payload.getString("cacheLease"))
        assertFalse(payload.has("visit"))
        assertFalse(payload.has("cacheGeneration"))
        val generation = MimiArchivePrefetch.mirrorPayload(album, merged.snapshot, "0:2", 3L)
        assertEquals(3L, generation.getLong("cacheGeneration"))
        assertNull(MimiArchivePrefetch.mirrorPayload(album, merged.snapshot, "0:0").opt("cacheLease"))
        assertNull(MimiArchivePrefetch.mirrorPayload(album, merged.snapshot, null).opt("cacheLease"))
    }

    @Test fun samePublicComparesStructureNotKeyOrder() {
        val merged = MimiArchivePrefetch.merge(album, cachedAlbum(),
            reply((0 until 6).map { replyRow("p$it") }))!!
        val stored = JSONObject(merged.publicJson)
        assertTrue(MimiArchivePrefetch.samePublic(stored, merged.publicJson))
        val reordered = JSONObject().put("revision", stored.get("revision")).put("total", stored.get("total"))
            .put("note", stored.get("note")).put("photos", stored.getJSONArray("photos"))
            .put("cat_id", stored.get("cat_id"))
        assertTrue(MimiArchivePrefetch.samePublic(reordered, merged.publicJson))
        assertFalse(MimiArchivePrefetch.samePublic(stored, merged.publicJson.replace("new note", "other note")))
        assertFalse(MimiArchivePrefetch.samePublic(stored, merged.publicJson.replace("rev-a", "rev-b")))
        assertFalse(MimiArchivePrefetch.samePublic(stored, merged.publicJson.replace("\"total\":25", "\"total\":26")))
        assertFalse(MimiArchivePrefetch.samePublic(null, merged.publicJson))
        assertFalse(MimiArchivePrefetch.samePublic(stored, "{"))
    }

    // ---------------------------------------------------------------------------------------------
    // Refresh hint
    // ---------------------------------------------------------------------------------------------

    @Test fun refreshHintCoversDeleteIdentityEditCatalogueRefreshAndRetriesButNotTheFirstOpen() {
        // First open (even when seeded from SQLite): open, keeps the cached tail.
        assertFalse(MimiArchiveRefreshHint.firstPageRefresh("", false, false, false))
        // Retry of a failed first open: still an open.
        assertFalse(MimiArchiveRefreshHint.firstPageRefresh("open", false, false, false))
        // Retry of a failed refresh.
        assertTrue(MimiArchiveRefreshHint.firstPageRefresh("refresh", false, false, false))
        // Confirmed delete refresh (even before any page loaded).
        assertTrue(MimiArchiveRefreshHint.firstPageRefresh("", false, true, false))
        // Identity edit after a page loaded in this visit.
        assertTrue(MimiArchiveRefreshHint.firstPageRefresh("", true, false, false))
        // Identity edit before the first page settled: the catalogue refresh observed while open.
        assertTrue(MimiArchiveRefreshHint.firstPageRefresh("", false, false, true))
        // A continuation failure is not a first-page open; a refresh retry still is.
        assertTrue(MimiArchiveRefreshHint.firstPageRefresh("more", true, false, false))
    }
}
