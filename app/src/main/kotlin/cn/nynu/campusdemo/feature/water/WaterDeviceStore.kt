package cn.nynu.campusdemo.feature.water

import org.json.JSONObject

/** Pure transformations of the `water-native` device/favourites preference map. */
internal object WaterDeviceStore {
    private val VALID_KEY = Regex("[A-Za-z0-9_-]{1,64}")

    fun parse(raw: String?): JSONObject =
        runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())

    fun favoriteIds(map: JSONObject): Set<String> {
        val ids = HashSet<String>()
        for (key in map.keys()) {
            if (map.optJSONObject(key)?.optBoolean("favorite", false) == true) ids += key
        }
        return ids
    }

    fun favorites(map: JSONObject): List<WaterFav> {
        val rows = ArrayList<WaterFav>()
        for (key in map.keys()) {
            val row = map.optJSONObject(key) ?: continue
            if (!row.optBoolean("favorite", false)) continue
            val label = row.optString("label").ifBlank { "设备 $key" }
            val original = row.optString("deviceName", label.takeUnless { it == "设备 $key" }.orEmpty())
            rows += WaterFav(key, label, original)
        }
        return rows.sortedBy { it.label }
    }

    fun remember(map: JSONObject, did: String, name: String, address: String) {
        val row = map.optJSONObject(did) ?: JSONObject()
        if (name.isNotBlank()) {
            row.put("deviceName", name)
            if (row.optString("label").isBlank()) row.put("label", name)
        }
        if (address.isNotBlank()) row.put("address", address)
        map.put(did, row)
    }

    /** Toggles favourite on [did]; returns true when the device ends up favourited. */
    fun toggle(map: JSONObject, did: String, fallbackLabel: String): Boolean {
        val existing = map.optJSONObject(did)
        if (existing != null && existing.optBoolean("favorite", false)) {
            existing.put("favorite", false)
        } else {
            val row = existing ?: JSONObject()
            if (row.optString("label").isBlank()) row.put("label", fallbackLabel)
            row.put("favorite", true)
            map.put(did, row)
        }
        return map.optJSONObject(did)?.optBoolean("favorite", false) == true
    }

    fun remove(map: JSONObject, did: String) {
        map.optJSONObject(did)?.put("favorite", false)
    }

    fun rename(map: JSONObject, did: String, label: String) {
        val row = map.optJSONObject(did) ?: JSONObject()
        if (!row.has("deviceName")) row.put("deviceName", row.optString("label").removePrefix("设备 $did"))
        row.put("label", label.trim().take(40).ifBlank { "设备 $did" })
        map.put(did, row)
    }

    /** One-time legacy merge: native entries kept; old `favorite=true` wins; `null` for invalid JSON. */
    fun mergeLegacy(map: JSONObject, raw: String?): Boolean? {
        if (raw.isNullOrBlank()) return null
        val legacy = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        var changed = false
        for (key in legacy.keys()) {
            val old = legacy.optJSONObject(key) ?: continue
            if (!VALID_KEY.matches(key)) continue
            val row = map.optJSONObject(key) ?: JSONObject()
            val oldLabel = old.optString("label").trim()
            if (row.optString("label").isBlank() && oldLabel.isNotEmpty()) row.put("label", oldLabel)
            if (old.optBoolean("favorite", false)) row.put("favorite", true)
            if (row.length() > 0) {
                map.put(key, row)
                changed = true
            }
        }
        return changed
    }
}
