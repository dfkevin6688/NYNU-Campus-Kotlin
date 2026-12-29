package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/**
 * Host-side background prefetch handling for the single archive owner.
 *
 * The old page no longer merges a background prefetch into its local ledger nor saves it through
 * `catAlbumCache("save")`. The host observes the settled first page, merges it against the existing
 * public SQLite snapshot with the same OPEN first-page rules as [MimiArchiveOwner] (`cachedTail`,
 * first-page deduplication, total/revision/note), persists the public projection through the existing
 * [NativeCatAlbumCache] lease/CAS writer, and pushes it to the old page as a read-only prefetch
 * mirror. When the album becomes visible, `enterOwner` seeds from the persisted snapshot and applies
 * the buffered reply (cursor included); the identical public snapshot is not saved a second time.
 */
internal object MimiArchivePrefetch {
    private const val VISIT = "prefetch:1"
    private val leaseFormat = Regex("\\d{1,19}:\\d{1,19}")

    data class Merged(val snapshot: JSONObject, val publicJson: String)
    data class Saved(val publicJson: String, val lease: String, val wrote: Boolean)

    fun validLease(value: String?): Boolean = value != null && leaseFormat.matches(value)

    /**
     * Pure merge of a settled background first page against the cached public snapshot. Mirrors an
     * OPEN first page on a seeded owner: same revision + matching id/thumb/browse prefix + next cursor
     * keeps the cached tail, anything else adopts only the deduplicated incoming page. A stray `append`
     * flag is ignored (a background prefetch reply is always a first page, exactly like the old
     * prefetch merge). `null` for an invalid album or a malformed/contradictory reply.
     */
    fun merge(album: String, cached: JSONObject?, reply: JSONObject): Merged? {
        if (!validPublicAlbumId(album)) return null
        val scratch = MimiArchiveOwner()
        if (!scratch.enter(album, VISIT, 0L)) return null
        if (cached != null) {
            val seed = when {
                cached.opt("cat_id") == album -> cached
                cached.opt("cat_id") == null || cached.opt("cat_id") == JSONObject.NULL ->
                    JSONObject(cached.toString()).put("cat_id", album)
                else -> null
            }
            if (seed != null) scratch.seedFromPublicCache(seed)
        }
        val ticket = scratch.beginFirstPage() ?: return null
        val first = runCatching { JSONObject(reply.toString()) }.getOrNull() ?: return null
        if (first.opt("append") == true) first.put("append", false)
        if (!scratch.applyFirstPage(ticket, first)) return null
        val snapshot = scratch.snapshot() ?: return null
        val publicJson = scratch.toPublicCacheJson() ?: return null
        return Merged(snapshot, publicJson)
    }

    /**
     * True when the stored public snapshot already carries exactly the new public cache projection,
     * so the existing CAS writer can be skipped (one save per public change; adopting a prefetch on
     * entry does not need a second identical CAS).
     */
    fun samePublic(stored: JSONObject?, publicJson: String): Boolean {
        if (stored == null) return false
        val fresh = runCatching { JSONObject(publicJson) }.getOrNull() ?: return false
        return jsonEquals(stored, fresh)
    }

    /**
     * Persists a public cache projection through the existing single public SQLite writer.
     *
     * `preferredLease` is the lease the caller observed; a stale one is retried once against the
     * current store lease (the existing CAS retry). An identical stored snapshot is not written again.
     * Slots are never created or activated here: when the slot is still vacant (lease ends `:0`, or
     * the caller has no lease) migration/activation stays with the existing cache path and `null` is
     * returned (the owner still adopts the in-memory snapshot / buffered reply).
     */
    fun save(
        cache: NativeCatAlbumCache, scope: String, album: String, publicJson: String,
        preferredLease: String?,
    ): Saved? {
        if (scope.isEmpty() || !validPublicAlbumId(album)) return null
        val public = runCatching { cache.publicSnapshot(album, publicJson) }.getOrNull() ?: return null
        var head = runCatching { JSONObject(cache.load(scope, album)) }.getOrNull() ?: return null
        var headLease = head.optString("lease")
        var headSnapshot = head.optJSONObject("snapshot")
        if (samePublic(headSnapshot, public))
            return headLease.takeIf(::validLease)?.let { Saved(public, it, wrote = false) }
        var lease = preferredLease?.takeIf { validLease(it) && !it.endsWith(":0") }
            ?: headLease.takeIf { validLease(it) && !it.endsWith(":0") }
            ?: return null
        var saved = runCatching { cache.save(scope, album, lease, public) }.getOrDefault("")
        if (saved.isEmpty()) {
            head = runCatching { JSONObject(cache.load(scope, album)) }.getOrNull() ?: return null
            headLease = head.optString("lease")
            headSnapshot = head.optJSONObject("snapshot")
            if (samePublic(headSnapshot, public))
                return headLease.takeIf(::validLease)?.let { Saved(public, it, wrote = false) }
            lease = headLease.takeIf { validLease(it) && !it.endsWith(":0") } ?: return null
            saved = runCatching { cache.save(scope, album, lease, public) }.getOrDefault("")
        }
        val newLease = runCatching { JSONObject(saved) }.getOrNull()?.optString("lease") ?: return null
        if (!validLease(newLease)) return null
        return Saved(public, newLease, wrote = true)
    }

    /**
     * Read-only prefetch mirror payload for `window.nynuMimiArchive`. It carries the merged rows and
     * the first-page cursor only; the old page stores it for the album without rendering or treating
     * it as a visible archive, and performs no local ledger/cache write.
     */
    fun mirrorPayload(album: String, snapshot: JSONObject, lease: String?, cacheGeneration: Long? = null): JSONObject {
        val payload = JSONObject()
            .put("owned", true)
            .put("prefetch", true)
            .put("album", album)
            .put("photos", snapshot.optJSONArray("photos") ?: JSONArray())
            .put("total", snapshot.opt("total") ?: JSONObject.NULL)
            .put("note", snapshot.opt("note") ?: JSONObject.NULL)
            .put("revision", snapshot.opt("revision") ?: JSONObject.NULL)
            .put("next", snapshot.opt("next") ?: JSONObject.NULL)
            .put("busy", false)
            .put("loading", false)
            .put("error", "")
        lease?.takeIf { validLease(it) && !it.endsWith(":0") }?.let { payload.put("cacheLease", it) }
        cacheGeneration?.let { payload.put("cacheGeneration", it) }
        return payload
    }

    private fun jsonEquals(a: Any?, b: Any?): Boolean {
        val aNull = a == null || a == JSONObject.NULL
        val bNull = b == null || b == JSONObject.NULL
        if (aNull || bNull) return aNull && bNull
        if (a is JSONObject && b is JSONObject) {
            if (a.length() != b.length()) return false
            for (key in a.keys()) if (!jsonEquals(a.opt(key), b.opt(key))) return false
            return true
        }
        if (a is JSONArray && b is JSONArray) {
            if (a.length() != b.length()) return false
            for (index in 0 until a.length()) if (!jsonEquals(a.opt(index), b.opt(index))) return false
            return true
        }
        if (a is Number && b is Number) return a.toDouble() == b.toDouble()
        return a == b
    }
}

/**
 * Decides whether a settled first-page read for the visible owner archive is a refresh rather than an
 * open (and so must not keep a same-revision cached tail). Inputs are all existing observations:
 *  - `deleteExpected`: the existing confirmed delete/detach requested a refresh;
 *  - `ownerError == "refresh"`: retrying a failed refresh;
 *  - `pageLoaded`: a page was already committed in this visit (identity-edit refresh, or a retry after
 *    a failed refresh; the first open — including one seeded from SQLite — has not loaded yet);
 *  - `catalogueRefreshed`: an existing-catalogue refresh was observed while the archive is open (the
 *    identity-edit flow awaits `loadCatalog(true)` right before its refresh, which also covers editing
 *    before the first page settled).
 */
internal object MimiArchiveRefreshHint {
    fun firstPageRefresh(
        ownerError: String, pageLoaded: Boolean, deleteExpected: Boolean, catalogueRefreshed: Boolean,
    ): Boolean = deleteExpected || ownerError == "refresh" || pageLoaded || catalogueRefreshed
}
