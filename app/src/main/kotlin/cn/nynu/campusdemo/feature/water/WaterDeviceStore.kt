package cn.nynu.campusdemo.feature.water

import org.json.JSONObject
import java.security.MessageDigest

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

    /** Stable, non-reversible service-account key for private note ownership. */
    fun ownerKey(account: String): String {
        val normalized = account.trim()
        if (normalized.isEmpty()) return ""
        return MessageDigest.getInstance("SHA-256")
            .digest(("water-device-owner/v1:" + normalized).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    /**
     * 设备名（未自定义的 label）是扫码从服务端读到的公开信息，不属于私人备注，任何会话都可显示；
     * 只有用户自定义的备注（labelCustom=true）才需要当前账号归属匹配。
     */
    private fun canShowLabel(row: JSONObject, owner: String?): Boolean {
        if (!row.optBoolean("labelCustom", false)) return true
        if (owner == null) return true // legacy pure-call behavior for old callers/tests
        return owner.isNotBlank() && row.optString("labelOwner") == owner
    }

    /**
     * Favorite rows. When [owner] is supplied, custom labels/remarks without matching confirmed
     * ownership are hidden (device id still readable as a public bookmark); original data stays
     * untouched in [map]. 旧版本保存的自动设备名没有 labelCustom/labelOwner，仍按公开设备名显示，
     * 不会因升级退化成“设备 <id>”。
     */
    fun favorites(map: JSONObject, owner: String? = null): List<WaterFav> {
        val rows = ArrayList<WaterFav>()
        for (key in map.keys()) {
            val row = map.optJSONObject(key) ?: continue
            if (!row.optBoolean("favorite", false)) continue
            if (canShowLabel(row, owner)) {
                val label = row.optString("label").ifBlank {
                    row.optString("deviceName").ifBlank { "设备 $key" }
                }
                val original = row.optString("deviceName", label.takeUnless { it == "设备 $key" }.orEmpty())
                rows += WaterFav(key, label, original)
            } else {
                rows += WaterFav(key, "设备 $key", "")
            }
        }
        return rows.sortedBy { it.label }
    }

    fun remember(map: JSONObject, did: String, name: String, address: String, owner: String = "") {
        val existing = map.optJSONObject(did)
        val row = existing ?: JSONObject()
        val custom = row.optBoolean("labelCustom", false)
        if (name.isNotBlank()) {
            row.put("deviceName", name)
            // 自动名称跟随服务端设备名刷新；用户自定义备注保持不动。
            if (!custom) row.put("label", name)
        }
        if (address.isNotBlank()) row.put("address", address)
        // 扫码证明当前账号正在使用该设备：只把公开设备名归属到当前账号，自定义备注不随扫码转移。
        if (!custom && owner.isNotBlank() && row.optString("labelOwner") != owner) row.put("labelOwner", owner)
        map.put(did, row)
    }

    /** Toggles favourite on [did]; returns true when the device ends up favourited. */
    fun toggle(map: JSONObject, did: String, fallbackLabel: String, owner: String = ""): Boolean {
        val existing = map.optJSONObject(did)
        if (existing != null && existing.optBoolean("favorite", false)) {
            existing.put("favorite", false)
        } else {
            val fresh = existing == null
            val row = existing ?: JSONObject()
            if (row.optString("label").isBlank()) row.put("label", fallbackLabel)
            if (fresh && owner.isNotBlank()) row.put("labelOwner", owner)
            row.put("favorite", true)
            map.put(did, row)
        }
        return map.optJSONObject(did)?.optBoolean("favorite", false) == true
    }

    fun remove(map: JSONObject, did: String) {
        map.optJSONObject(did)?.put("favorite", false)
    }

    fun rename(map: JSONObject, did: String, label: String, owner: String = "") {
        val row = map.optJSONObject(did) ?: JSONObject()
        if (!row.has("deviceName")) row.put("deviceName", row.optString("label").removePrefix("设备 $did"))
        val nextLabel = label.trim().take(40).ifBlank { "设备 $did" }
        if (row.optString("label").isNotBlank() && row.optString("label") != nextLabel &&
            (!row.optBoolean("labelCustom", false) || row.optString("labelOwner") != owner)) {
            row.put("legacyLabel", row.optString("label"))
        }
        row.put("label", nextLabel)
        row.put("labelCustom", true)
        if (owner.isNotBlank()) row.put("labelOwner", owner)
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
