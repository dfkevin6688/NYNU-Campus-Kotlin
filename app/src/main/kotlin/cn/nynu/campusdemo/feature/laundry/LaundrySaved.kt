package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.textOrEmpty(key: String) = if (isNull(key)) "" else optString(key)

private inline fun JSONObject.forRows(key: String, visit: (Int, JSONObject) -> Unit) {
    val items = optJSONArray(key) ?: return
    for (i in 0 until items.length()) visit(i, items.optJSONObject(i) ?: continue)
}

internal fun laundrySaved(input: JSONObject): JSONObject {
    // Match by store id first. Name-only bookmarks may represent a single washer.
    val bookmarkedIds = hashSetOf<String>()
    val bookmarkedNames = hashSetOf<String>()
    val recorded = linkedMapOf<String, JSONObject>()
    input.forRows("washers") { _, washer ->
        val id = washer.textOrEmpty("storeId")
        if (id.isNotBlank()) bookmarkedIds.add(id)
        else washer.textOrEmpty("store").takeIf { it.isNotBlank() }?.let(bookmarkedNames::add)
        recorded[washer.textOrEmpty("id")] = washer
    }
    val visible = JSONArray()
    input.forRows("stores") { i, store ->
        val hidden = store.textOrEmpty("id") in bookmarkedIds ||
            (store.optInt("total") == 1 && store.textOrEmpty("name") in bookmarkedNames)
        if (!hidden) visible.put(i)
    }

    val nearbyIds = hashSetOf<String>()
    val nearbyNames = hashSetOf<String>()
    input.forRows("nearby") { _, place ->
        nearbyIds.add(place.textOrEmpty("id"))
        nearbyNames.add(place.textOrEmpty("name"))
    }
    // A repeat scan updates the address but must not change the original action index.
    input.forRows("recent") { _, washer -> recorded[washer.textOrEmpty("id")] = washer }
    val recent = JSONArray()
    for ((id, washer) in recorded) {
        val store = washer.textOrEmpty("store")
        if (id.isBlank() || store.isBlank()) continue
        val sid = washer.textOrEmpty("storeId")
        val nearby = if (sid.isNotEmpty()) sid in nearbyIds else store in nearbyNames
        if (!nearby) recent.put(id)
    }
    return JSONObject().put("visible", visible).put("recent", recent)
}
