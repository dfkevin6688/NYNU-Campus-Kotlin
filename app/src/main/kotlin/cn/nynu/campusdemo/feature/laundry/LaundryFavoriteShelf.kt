package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject

internal enum class FavoriteKind(val wire: String) { WASHER("washer"), STORE("store") }

internal data class FavoriteKey(val kind: FavoriteKind, val id: String) {
    val stableKey: String get() = "${kind.wire}:$id"
}

private val favoriteSeparator = Regex("\\s*[-—－]\\s*")

internal data class FavoriteLine(val key: FavoriteKey, val name: String, val status: String) {
    val label: String get() = name.trim().replace(favoriteSeparator, " · ").ifBlank {
        if (key.kind == FavoriteKind.WASHER) "洗衣机" else "洗衣房"
    }
}

internal data class FavoriteShelf(val revision: Int, val rows: List<FavoriteLine>) {
    operator fun contains(key: FavoriteKey) = rows.any { it.key == key }
}

/** Projects allow-listed local bookmark data. In particular it never receives QR codes. */
internal fun laundryFavoriteShelf(snapshot: JSONObject?): FavoriteShelf? {
    val source = snapshot ?: return null
    val stamp = source.opt("revision") as? Number ?: return null
    val revision = stamp.toInt().takeIf { it >= 0 && it.toDouble() == stamp.toDouble() } ?: return null
    val washers = source.optJSONArray("washers") ?: return null
    val stores = source.optJSONArray("stores") ?: return null
    if (washers.length() > 500 || stores.length() > 500) return null
    val fallback = if (source.optBoolean("loading")) "查询中…" else "待查询"

    fun cleanRows(array: JSONArray): List<JSONObject> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<JSONObject>()
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val id = row.opt("id") as? String ?: continue
            if (id.length !in 1..128 || id.isBlank() || id.any { it.isISOControl() } || !seen.add(id)) continue
            result.add(row)
        }
        return result
    }
    val washerRows = cleanRows(washers)
    val storeRows = cleanRows(stores)
    // Reuse the existing native dedup rule: exact store id beats ambiguous location text.
    val selection = laundrySaved(JSONObject().put("washers", JSONArray(washerRows))
        .put("stores", JSONArray(storeRows))).getJSONArray("visible")
    val visible = (0 until selection.length()).map { selection.getInt(it) }.toSet()

    fun item(row: JSONObject, kind: FavoriteKind, nameKey: String): FavoriteLine {
        val name = (row.opt(nameKey) as? String).orEmpty().take(160)
        val status = (row.opt("status") as? String)?.takeIf {
            it.length in 1..100 && '<' !in it && '>' !in it && it.none { ch -> ch.isISOControl() }
        } ?: fallback
        return FavoriteLine(FavoriteKey(kind, row.getString("id")), name, status)
    }
    return FavoriteShelf(revision, washerRows.map { item(it, FavoriteKind.WASHER, "store") } +
        storeRows.mapIndexedNotNull { i, row -> if (i in visible) item(row, FavoriteKind.STORE, "name") else null })
}

internal fun sameLaundryFavoriteSelection(
    currentEpoch: String, capturedEpoch: String, stage: String, busy: Boolean,
    shelf: FavoriteShelf?, capturedRevision: Int, key: FavoriteKey,
): Boolean = currentEpoch.isNotBlank() && currentEpoch == capturedEpoch &&
    stage == "favorites" && !busy && shelf?.let { it.revision == capturedRevision && key in it } == true
