package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray

/**
 * Resolve a saved washer QR. When [owner] is supplied, only a bookmark explicitly recorded for
 * that same service account may expose its QR; legacy unknown-owner rows stay hidden but intact.
 */
fun savedLaundryWasherQr(raw: String, deviceId: String, owner: String? = null): String? {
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
