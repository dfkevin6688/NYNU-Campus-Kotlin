package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Catalogue only; the existing authorized reader retains its device identity and requests. */
internal class NativeCatCatalogCache(
    private val read: () -> String?,
    private val commit: (String) -> Boolean,
    private val publicCover: (String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val revision: Long, val snapshot: JSONObject?, val confirmed: Boolean = false,
                             val checkedAt: Long = 0L) {
        fun json() = JSONObject().put("revision", revision.toString()).apply {
            if (snapshot != null) put("snapshot", snapshot)
            if (confirmed) put("confirmedBasis", true)
            if (checkedAt > 0) put("checkedAt",checkedAt)
        }
    }

    /** Passed only within this process; no credentials or storage identity in a DTO. */
    internal class Draft(internal val snapshot: JSONObject)

    fun prepare(raw: String): Draft? {
        if (raw.isEmpty() || raw.length > MAX_CHARS) return null
        return runCatching {
            val data = JSONObject(raw)
            val cats = data.optJSONArray("cats") ?: return null
            if (cats.length() > 1000) return null
            val ver = when (val value = data.opt("version")) {
                is String -> value.takeIf { text(it, 256) } ?: return null
                is Int, is Long -> value
                else -> return null
            }
            val rows = JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until cats.length()) {
                val item = cats.optJSONObject(i) ?: return null
                val id = item.opt("cat_id") as? String ?: return null
                if (!CAT_ID.matches(id) || !seen.add(id)) return null
                val row = JSONObject().put("cat_id", id)
                for ((field, limit) in SIMPLE_FIELDS) {
                    val value = item.opt(field) as? String ?: continue
                    if (text(value, limit)) row.put(field, value)
                }
                val count = item.opt("photo_count")
                if ((count is Int || count is Long) && (count as Number).toLong() in 0L..Int.MAX_VALUE.toLong())
                    row.put("photo_count", count)
                val cover = item.opt("cover") as? String
                if (cover != null && (cover.isEmpty() || cover.length <= 1024 && publicCover(cover))) row.put("cover", cover)
                rows.put(row)
            }
            val result = JSONObject().put("version", ver).put("cats", rows)
            val at = data.opt("at")
            if ((at is Int || at is Long) && (at as Number).toLong() >= 0) result.put("at", at)
            if (result.toString().length > MAX_CHARS) return null
            Draft(result)
        }.getOrNull()
    }

    private fun entry(raw: String): Entry? = runCatching {
        if (raw.length > MAX_CHARS + 128) return null
        val body = JSONObject(raw)
        val rev = body.optString("revision").toLongOrNull()?.takeIf { it > 0L } ?: return null
        if (!body.has("snapshot")) Entry(rev, null)
        else Entry(rev, prepare(body.optJSONObject("snapshot")?.toString().orEmpty())?.snapshot ?: return null,
            body.opt("confirmedBasis") == true, body.optLong("checkedAt",0L))
    }.getOrNull()

    // The host calls this under the app's shared exit fence. A valid empty catalogue is present.
    fun load(): String {
        val raw = read() ?: return Entry(0, null).json().toString()
        return entry(raw)?.json()?.toString().orEmpty()
    }

    // Seal even a missing or invalid old snapshot; future reads may not revive the archive.
    fun activate(expected: String, legacy: Draft?): String {
        val raw = read()
        if (raw != null) return entry(raw)?.json()?.toString().orEmpty()
        if (expected != "0") return ""
        return persist(Entry(1, legacy?.snapshot))
    }

    fun save(expected: String, draft: Draft, receipt: MimiCatalogueBasis? = null): String {
        val live = read()?.let(::entry) ?: return ""
        if (live.revision.toString() != expected || live.revision == Long.MAX_VALUE) return ""
        val basis = MimiCatalogueBasis.fromSnapshot(draft.snapshot)
        val previous = if (live.confirmed) live.snapshot?.let(MimiCatalogueBasis::fromSnapshot) else null
        val confirmed = basis != null && (basis == receipt || basis == previous)
        val checkedAt = if (confirmed && basis == receipt) clock() else if (confirmed) live.checkedAt else 0L
        return persist(Entry(live.revision + 1, draft.snapshot, confirmed, checkedAt))
    }

    /** The foreign object is only checked for exact parity; the outgoing plan is locally rebuilt. */
    fun approvedDelta(expected: String, comparison: String): MimiCatalogueBasis? {
        if (comparison.length !in 1..MAX_CHARS) return null
        val live = read()?.let(::entry) ?: return null
        if (!live.confirmed || live.revision.toString() != expected) return null
        val current = live.snapshot?.let(MimiCatalogueBasis::fromSnapshot) ?: return null
        val presented = runCatching { MimiCatalogueBasis.fromJavascript(JSONObject(comparison)) }.getOrNull()
        return current.takeIf { presented == current }
    }

    // The on-disk snapshot is comparison input, never proof merely by being present.
    fun observeOrdinary(operation: String, packet: JSONObject): Pair<String,MimiPassiveCatalogue.Kind>? {
        val live = read()?.let(::entry) ?: return null
        val kind: MimiPassiveCatalogue.Kind = when (operation) {
            "catCatalog" -> if (packet.length() == 1) MimiPassiveCatalogue.Kind.Full else return null
            "catUpdates" -> {
                if (packet.length() != 3) return null
                val candidate = JSONObject().put("version",packet.opt("version")).put("known",packet.opt("known"))
                val local = live.snapshot?.let(MimiCatalogueBasis::fromSnapshot) ?: return null
                if (MimiCatalogueBasis.fromJavascript(candidate) != local) return null
                MimiPassiveCatalogue.Kind.Delta(local)
            }
            else -> return null
        }
        return live.revision.toString() to kind
    }

    /** App clock stamped only when a genuine accepted reply commits, never from archive 'at'. */
    fun coldDisplay(now: Long): Pair<Long,JSONObject>? {
        val live = read()?.let(::entry) ?: return null
        val snap = live.snapshot ?: return null
        if (!live.confirmed || live.checkedAt <= 0 || live.checkedAt > now ||
            now - live.checkedAt >= MimiColdDirectory.FRESH_MS || MimiCatalogueBasis.fromSnapshot(snap) == null) return null
        return (live.checkedAt + MimiColdDirectory.FRESH_MS) to snap
    }

    fun currentLease(): String? = read()?.let(::entry)?.revision?.toString()

    fun currentConfirmedLease(expected: String): Boolean =
        read()?.let(::entry)?.let { it.confirmed && it.revision.toString() == expected } == true

    private fun persist(entry: Entry): String {
        val next = entry.json().toString()
        return if (commit(next)) next else ""
    }

    companion object {
        const val MAX_CHARS = 380_000
        private val CAT_ID = Regex("[A-Za-z0-9_-]{1,96}")
        private val SIMPLE_FIELDS = mapOf(
            "name" to 200, "status" to 32, "description" to 8000, "updated_at" to 160,
            "revision" to 256, "photo_revision" to 256, "cover_revision" to 256, "cachedCoverRevision" to 256,
        )
        private fun text(value: String, max: Int): Boolean =
            value.length <= max && value.none { it.code < 32 && it !in "\n\r\t" || it.code == 127 }
    }
}
