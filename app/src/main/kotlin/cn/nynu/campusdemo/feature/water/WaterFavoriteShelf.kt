package cn.nynu.campusdemo.feature.water

import org.json.JSONArray
import org.json.JSONObject

/** View of device bookmarks already present on this installation. No I/O. */
internal fun waterFavoriteShelf(input: JSONObject): JSONObject {
    val favorites = waterDevices(input).getJSONArray("favorites")
    val current = input.optString("current")
    val selectionUnavailable = input.optBoolean("selectionUnavailable")
    val rows = JSONArray()
    for (index in 0 until favorites.length()) {
        val item = favorites.getJSONObject(index)
        val id = item.getString("id")
        val active = id == current
        rows.put(JSONObject().put("id", id).put("label", item.getString("label"))
            .put("detail", if (active) "当前设备" else "")
            .put("selectable", !active && !selectionUnavailable))
    }
    return JSONObject().put("rows", rows)
}
