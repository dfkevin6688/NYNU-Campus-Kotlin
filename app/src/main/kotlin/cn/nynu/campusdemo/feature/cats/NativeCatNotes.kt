package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** The current ServiceActivity epoch selects the store. This codec never opens old browser storage. */
internal class NativeCatNotes(private val read: () -> String?, private val commit: (String) -> Boolean) {
    private data class Snapshot(val revision: Long, val follows: Set<String>, val seen: Map<String,Long>) {
        fun json() = JSONObject().put("revision",revision.toString()).put("follows",JSONArray(follows))
            .put("seen",JSONObject().apply { seen.forEach { (id, count) -> put(id,count) } })
    }

    private fun snapshot(value: JSONObject, revision: Long): Snapshot? {
        val follows = value.optJSONArray("follows") ?: return null
        val seen = value.optJSONObject("seen") ?: return null
        if (follows.length() > MAX_ROWS || seen.length() > MAX_ROWS) return null
        val followed = LinkedHashSet<String>()
        repeat(follows.length()) { index ->
            val id = follows.opt(index) as? String ?: return null
            if (!CAT_ID.matches(id) || !followed.add(id)) return null
        }
        val rows = LinkedHashMap<String,Long>()
        for (id in seen.keys()) {
            if (!CAT_ID.matches(id)) return null
            rows[id] = count(seen.opt(id)) ?: return null
        }
        return Snapshot(revision,followed,rows)
    }

    private fun persisted(raw: String): Snapshot? {
        if (raw.length > MAX_CHARS) return null
        val value = JSONObject(raw)
        if (value.length() != 3) return null
        val revision = (value.opt("revision") as? String)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return snapshot(value,revision)
    }

    /** Called under the existing native exit monitor so open/activate/mutation is one write fence. */
    fun handle(operation: String, expected: String, raw: String): JSONObject? = runCatching {
        if (raw.length > MAX_CHARS) return null
        val stored = read()
        val live = if (stored == null) null else persisted(stored) ?: return null
        if (operation == "load") return (live ?: Snapshot(0,emptySet(),emptyMap())).json()
        if (operation == "activate") {
            if (expected != "0") return null
            if (live != null) return live.json()
            val archive = JSONObject(raw)
            if (archive.length() != 2) return null
            return persist(snapshot(archive,1) ?: return null)
        }
        if (live == null || expected != live.revision.toString() || live.revision == Long.MAX_VALUE) return null
        val command = JSONObject(raw)
        val id = (command.opt("id") as? String)?.takeIf(CAT_ID::matches) ?: return null
        if (command.length() != 2) return null
        val next = when (operation) {
            "follow" -> {
                val followed = command.opt("value") as? Boolean ?: return null
                if ((id in live.follows) == followed) return live.json()
                nextFollow(live,id,followed) ?: return null
            }
            "seen" -> {
                val total = count(command.opt("value")) ?: return null
                if (live.seen[id] == total) return live.json()
                if (id !in live.seen && live.seen.size >= MAX_ROWS) return null
                live.copy(revision = live.revision + 1, seen = live.seen + (id to total))
            }
            else -> return null
        }
        persist(next)
    }.getOrNull()

    private var projectionRaw: String? = null
    private var projectedFollows: Set<String>? = null

    /** Same activated store, with no implicit import, initialization, or write. Under the existing gate. */
    fun confirmedFollows(): Set<String>? = runCatching {
        val raw = read()?.takeIf { it.length <= MAX_CHARS }
        if (projectionRaw != raw) {
            val decoded = raw?.let(::persisted)?.follows?.toSet()
            projectionRaw = raw
            projectedFollows = decoded
        }
        projectedFollows
    }.getOrNull()

    /** Same store and write rule as the compatibility action, under its existing NativeExit gate. */
    fun toggleRenderedFollow(expected: String, id: String, wasFollowed: Boolean): JSONObject? = runCatching {
        if (!CAT_ID.matches(id)) return null
        val live = read()?.let(::persisted) ?: return null
        if (live.revision.toString() != expected || live.revision == Long.MAX_VALUE ||
            (id in live.follows) != wasFollowed) return null
        val next = nextFollow(live,id,!wasFollowed) ?: return null
        persist(next)
    }.getOrNull()

    /** With the store gate held: a gallery seen-write may advance the revision, not the desired follow state. */
    fun toggleDetailFollow(expected: String, id: String, before: Boolean): Pair<JSONObject?, Boolean> {
        toggleRenderedFollow(expected, id, before)?.let { return it to true }
        val latest = handle("load", "", "") ?: return null to false
        val revision = latest.optString("revision")
        val follows = latest.optJSONArray("follows") ?: return latest to false
        if (revision == expected || (0 until follows.length()).any { follows.optString(it) == id } != before) {
            return latest to false
        }
        val updated = toggleRenderedFollow(revision, id, before)
        return if (updated == null) latest to false else updated to true
    }

    private fun nextFollow(live: Snapshot, id: String, followed: Boolean): Snapshot? {
        if (followed && live.follows.size >= MAX_ROWS) return null
        return live.copy(revision = live.revision + 1,
            follows = if (followed) live.follows + id else live.follows - id)
    }

    private fun persist(snapshot: Snapshot): JSONObject? {
        val value = snapshot.json()
        val raw = value.toString()
        return if (raw.length <= MAX_CHARS && commit(raw)) value else null
    }

    companion object {
        const val MAX_CHARS = 262_144
        private const val MAX_ROWS = 1000
        private val CAT_ID = Regex("[A-Za-z0-9_-]{1,96}")
        private fun count(value: Any?): Long? = when(value) {
            is Long, is Int -> (value as Number).toLong().takeIf { it in 0..9_007_199_254_740_991L }
            else -> null
        }

        // Prefix comes only from the current genuine page's captured epoch, not its payload.
        fun storageKey(epoch: String): String? =
            "mimi.notes.v1.$epoch".takeIf { epoch.length in 1..96 && CAT_ID.matches(epoch) }
    }
}

/** Photo-cache clear retains notes but disallows any previously prepared page lease. */
internal class CatNotesWindow {
    private var generation = 1L
    fun retireLeases() { check(generation < Long.MAX_VALUE); generation++ }
    fun lease(revision: String): String = "$generation:$revision"
    fun revision(lease: String): String? = lease.takeIf { it.length <= 39 }
        ?.split(':')?.takeIf { it.size == 2 && it[0] == generation.toString() }
        ?.get(1)?.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }
}
