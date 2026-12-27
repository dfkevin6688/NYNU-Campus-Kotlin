package cn.nynu.campusdemo.feature.laundry

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Native U净 favourites storage. The legacy raw JSON shapes (`nynu-ujing-washers-v1` /
 * `nynu-ujing-stores-v1`, raw arrays) are kept in prefs `ujing` so the existing
 * [decodeLaundryLegacyFavorites] / query projection keeps working. 0.7 no longer imports old
 * WebView localStorage favourites; native prefs are authoritative from first run.
 */
internal object UjingFavoritesStore {
    private const val KEY_WASHERS = "nativeFavoritesWashers"
    private const val KEY_STORES = "nativeFavoritesStores"
    private const val KEY_INITIALIZED = "nativeFavoritesInitialized"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)

    fun initialized(context: Context): Boolean = prefs(context).getBoolean(KEY_INITIALIZED, false)

    /**
     * Raw favourite strings; before migration completes this is an empty list (never the old page).
     * The async WebView storage migration only overwrites while [initialized] is still false.
     */
    fun read(context: Context): LaundryFavoritesRaw {
        val p = prefs(context)
        return LaundryFavoritesRaw(
            p.getString(KEY_WASHERS, "[]") ?: "[]",
            p.getString(KEY_STORES, "[]") ?: "[]",
        )
    }

    fun migrate(context: Context, raw: LaundryFavoritesRaw) {
        val p = prefs(context)
        p.edit()
            .putString(KEY_WASHERS, sanitizeArray(raw.washers))
            .putString(KEY_STORES, sanitizeArray(raw.stores))
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
    }

    /** True when [deviceId] is in the native washer favourites list. */
    fun isFavorite(context: Context, deviceId: String): Boolean {
        if (deviceId.isEmpty()) return false
        val rows = parse(read(context)?.washers)
        for (i in 0 until rows.length()) {
            if (rows.optJSONObject(i)?.optString("id") == deviceId) return true
        }
        return false
    }

    /** True when [storeId] is in the native laundry-room favourites list. */
    fun isStoreFavorite(context: Context, storeId: String): Boolean {
        if (storeId.isEmpty()) return false
        val rows = parse(read(context)?.stores)
        for (i in 0 until rows.length()) {
            if (rows.optJSONObject(i)?.optString("id") == storeId) return true
        }
        return false
    }

    /** Adds or removes a favourite laundry room from the nearby list (old store shape). */
    fun toggleStore(context: Context, store: JSONObject): Boolean {
        val id = store.optString("id")
        if (id.isEmpty()) return false
        val current = read(context) ?: LaundryFavoritesRaw("[]", "[]")
        val rows = parse(current.stores)
        val out = JSONArray()
        var removed = false
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                removed = true
                continue
            }
            out.put(row)
        }
        if (!removed) {
            out.put(JSONObject().put("id", id).put("name", store.optString("name"))
                .put("total", store.optInt("total", 0))
                .put("deviceTypeId", store.optInt("deviceTypeId", 0)))
        }
        prefs(context).edit()
            .putString(KEY_WASHERS, sanitizeArray(current.washers))
            .putString(KEY_STORES, out.toString())
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
        return !removed
    }

    /** Resolve a current, unambiguous washer bookmark only after the user taps its card. */
    fun washerQr(context: Context, deviceId: String, owner: String? = null): String? =
        read(context)?.washers?.let { savedLaundryWasherQr(it, deviceId, owner) }

    /**
     * 直接扫码成功后调用：把同一台洗衣机的旧版无归属收藏绑定到当前账号，并刷新为本次扫到的二维码；
     * 已归属其他账号的收藏不接管，仍需用户显式取消后重新收藏。
     */
    fun adoptLegacyWasher(context: Context, washer: JSONObject, owner: String): Boolean {
        val raw = read(context)?.washers ?: return false
        val updated = adoptLegacyWasherFavorites(raw, washer, owner) ?: return false
        prefs(context).edit().putString(KEY_WASHERS, updated).apply()
        return true
    }

    /** Adds or removes a favourite washer (old shape: id/name/store/storeId/qrCode). */
    fun toggleWasher(context: Context, washer: JSONObject, owner: String = ""): Boolean {
        val id = washer.optString("id")
        if (id.isEmpty()) return false
        val current = read(context) ?: LaundryFavoritesRaw("[]", "[]")
        val rows = parse(current.washers)
        val out = JSONArray()
        var removed = false
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                removed = true
                continue
            }
            out.put(row)
        }
        if (!removed) {
            val saved = JSONObject(washer.toString())
            if (owner.isNotBlank()) saved.put("favoriteOwner", owner)
            out.put(saved)
        }
        val p = prefs(context)
        p.edit()
            .putString(KEY_WASHERS, out.toString())
            .putString(KEY_STORES, sanitizeArray(current.stores))
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
        return !removed
    }

    fun removeWasher(context: Context, deviceId: String) {
        if (deviceId.isEmpty()) return
        val current = read(context) ?: return
        val rows = parse(current.washers)
        val out = JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") != deviceId) out.put(row)
        }
        prefs(context).edit()
            .putString(KEY_WASHERS, out.toString())
            .putString(KEY_STORES, sanitizeArray(current.stores))
            .putBoolean(KEY_INITIALIZED, true)
            .apply()
    }

    private fun parse(raw: String?): JSONArray =
        runCatching { JSONArray(raw.orEmpty()) }.getOrElse { JSONArray() }

    private fun sanitizeArray(raw: String?): String {
        if (raw.isNullOrBlank()) return "[]"
        return runCatching { JSONArray(raw).toString() }.getOrElse { "[]" }
    }
}


/** Stable service-account key for U净 private bookmark fields (QR never logged or returned cross-owner). */
internal fun ujingFavoriteOwner(account: String): String {
    val normalized = account.trim()
    if (normalized.isEmpty()) return ""
    return MessageDigest.getInstance("SHA-256")
        .digest(("ujing-favorite-owner/v1:" + normalized).toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/**
 * Resolve a saved washer QR. When [owner] is supplied, only a bookmark explicitly recorded for
 * that same service account may expose its QR; legacy unknown-owner rows stay hidden but intact.
 */
internal fun savedLaundryWasherQr(raw: String, deviceId: String, owner: String? = null): String? {
    if (raw.length > 1_000_000 || !deviceId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
    val rows = runCatching { JSONArray(raw) }.getOrNull() ?: return null
    if (rows.length() > 500) return null
    val matches = (0 until rows.length()).mapNotNull(rows::optJSONObject)
        .filter { it.opt("id") == deviceId }
    val row = matches.singleOrNull() ?: return null
    if (owner != null && (owner.isBlank() || row.optString("favoriteOwner") != owner)) return null
    return (row.opt("qrCode") as? String)?.takeIf {
        it.isNotBlank() && it.length <= 2048 && it.none(Char::isISOControl)
    }
}

/**
 * 直接扫到某台洗衣机的二维码后，修复本机已有的同设备收藏：
 * - 旧版无归属行（缺少 favoriteOwner）→ 绑定到当前账号并写入本次扫描的二维码；
 * - 当前账号自己的行 → 仅刷新为新二维码/名称；
 * - 已归属其他账号的行 → 不改动，避免借扫码接管他人收藏。
 * 返回更新后的 washers JSON；没有任何行变化时返回 null。
 */
internal fun adoptLegacyWasherFavorites(raw: String, washer: JSONObject, owner: String): String? {
    if (raw.length > 1_000_000 || owner.isBlank()) return null
    val id = washer.optString("id")
    if (!id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
    val qr = washer.optString("qrCode")
    if (qr.isBlank() || qr.length > 2048 || qr.any(Char::isISOControl)) return null
    val rows = runCatching { JSONArray(raw) }.getOrNull() ?: return null
    if (rows.length() > 500) return null
    var changed = false
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (row.optString("id") != id) continue
        val existingOwner = row.optString("favoriteOwner")
        if (existingOwner.isNotBlank() && existingOwner != owner) continue
        if (existingOwner == owner && row.optString("qrCode") == qr &&
            listOf("name", "store", "storeId").all { washer.optString(it).isBlank() || row.optString(it) == washer.optString(it) }
        ) continue
        row.put("favoriteOwner", owner)
        row.put("qrCode", qr)
        for (field in listOf("name", "store", "storeId")) {
            val value = washer.optString(field)
            if (value.isNotBlank()) row.put(field, value)
        }
        changed = true
        break
    }
    return if (changed) rows.toString() else null
}
