package cn.nynu.campusdemo.feature.water

import org.json.JSONArray
import org.json.JSONObject

internal fun waterDevices(input: JSONObject): JSONObject {
    val devicesIn = input.optJSONObject("devices") ?: JSONObject()
    val names = input.optJSONObject("names") ?: JSONObject()
    val key = input.optString("key", "")
    val changes = input.optJSONObject("changes")
    val doUpdate = key.isNotEmpty() && changes != null && isValidId(key)

    val devicesOut = JSONObject()
    val keys = devicesIn.keys()
    while (keys.hasNext()) {
        val id = keys.next()
        if (!isValidId(id)) continue
        val dev = devicesIn.optJSONObject(id) ?: continue
        val copy = JSONObject()
        if (dev.has("favorite") && dev.opt("favorite") is Boolean) {
            copy.put("favorite", dev.getBoolean("favorite"))
        }
        if (dev.has("label") && dev.opt("label") is String) {
            copy.put("label", sanitize(dev.getString("label")))
        }
        devicesOut.put(id, copy)
    }

    if (doUpdate) {
        val ch = changes!!
        val dev = devicesOut.optJSONObject(key) ?: JSONObject()
        if (ch.has("favorite") && ch.opt("favorite") is Boolean) {
            dev.put("favorite", ch.getBoolean("favorite"))
        }
        if (ch.has("label") && ch.opt("label") is String) {
            dev.put("label", sanitize(ch.getString("label")))
        }
        devicesOut.put(key, dev)
    }

    val favorites = JSONArray()
    val outKeys = devicesOut.keys()
    while (outKeys.hasNext()) {
        val id = outKeys.next()
        val dev = devicesOut.getJSONObject(id)
        if (dev.optBoolean("favorite", false)) {
            val name = names.optString(id, "").trim()
            val label = if (name.isNotEmpty()) name
                else {
                    val l = dev.optString("label", "").trim()
                    if (l.isNotEmpty()) l else id
                }
            val fav = JSONObject()
            fav.put("id", id)
            fav.put("label", sanitize(label))
            favorites.put(fav)
        }
    }

    return JSONObject().put("devices", devicesOut).put("favorites", favorites)
}

private fun isValidId(id: String): Boolean {
    return id.length in 6..24 && id.all { it in '0'..'9' }
}

private fun sanitize(s: String): String {
    return s.trim().take(80)
}
