package cn.nynu.campusdemo.feature.laundry

import org.json.JSONObject

internal data class LaundryNearbyControl(val key: String, val title: String, val selected: Boolean) {
    val isFloor: Boolean get() = key == "ujing-select-floor"
}

internal data class LaundryNearbyNavigation(val stamp: String, val controls: List<LaundryNearbyControl>)

private val nearbyControlKey = Regex(
    "ujing-(?:area-[1-3]|building-[0-9]{1,3}|building-refresh|select-floor)",
)

/** Labels and choices already owned by the legacy nearby controller, never device or payment commands. */
internal fun laundryNearbyNavigation(raw: JSONObject?): LaundryNearbyNavigation? {
    val model = raw ?: return null
    val stamp = (model.opt("stamp") as? String)?.takeIf { it.length in 1..320 } ?: return null
    val choices = model.optJSONArray("controls") ?: return null
    if (choices.length() > 256) return null
    val controls = ArrayList<LaundryNearbyControl>(choices.length())
    val keys = hashSetOf<String>()
    for (i in 0 until choices.length()) {
        val row = choices.optJSONObject(i) ?: return null
        val key = (row.opt("key") as? String)?.takeIf(nearbyControlKey::matches) ?: return null
        val title = (row.opt("title") as? String)?.trim()
            ?.takeIf { it.length in 1..160 && it.none(Char::isISOControl) } ?: return null
        val selected = row.opt("selected") as? Boolean ?: return null
        if (!keys.add(key)) return null
        controls += LaundryNearbyControl(key, title, selected)
    }
    return LaundryNearbyNavigation(stamp, controls)
}

internal fun nearbyControlAllowed(
    live: LaundryNearbyNavigation?, stamp: String, key: String, browsing: Boolean, busy: Boolean,
): Boolean = browsing && !busy && live != null && live.stamp == stamp &&
    live.controls.any { it.key == key && !it.isFloor }
