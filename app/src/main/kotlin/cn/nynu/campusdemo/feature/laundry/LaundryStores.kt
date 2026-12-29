package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun laundryStores(input: JSONObject): JSONObject {
    val other = input.optBoolean("other", false)
    val building = input.optString("building", "").removeSuffix("号楼")
    val label = building.trim().split(" ").filter { it.isNotEmpty() }
    val labelArea = label.getOrNull(0).orEmpty()
    val labelNumber = label.getOrNull(1).orEmpty()
    val stores = input.optJSONArray("stores") ?: JSONArray()
    val rows = LinkedHashMap<String, JSONObject>()
    for (i in 0 until stores.length()) {
        val source = stores.optJSONObject(i) ?: continue
        val id = source.opt("id")
        if (id == null || !truthy(id)) continue
        val name = source.opt("name") as? String ?: continue
        if (name.trim().isEmpty()) continue
        val location = washerAddress(name)
        val matches = if (other) location.area.isEmpty()
            else location.area == labelArea && (
                location.building == labelNumber ||
                    location.building == labelNumber + "A" ||
                    location.building == labelNumber + "B"
                )
        if (!matches) continue
        val info = source.optJSONArray("storeInfo") ?: JSONArray()
        val types = ArrayList<JSONObject>()
        for (j in 0 until info.length()) {
            val type = info.optJSONObject(j) ?: continue
            if (number(type.opt("category")) == 1.0) types.add(type)
        }
        if ((other || info.length() > 0) && types.isEmpty()) continue
        val raw = source.opt("distance")
        val km = if (truthy(raw)) number(raw) else null
        val distance = if (km != null && km.isFinite() && km >= 0) (km * 1000).roundToInt() else null
        val idString = id.toString()
        rows[idString] = JSONObject().put("id", idString).put("name", name)
            .put("free", sum(types, "access") ?: JSONObject.NULL)
            .put("total", sum(types, "num") ?: JSONObject.NULL)
            .put("distance", distance ?: JSONObject.NULL)
    }
    val array = JSONArray()
    for (row in rows.values) array.put(row)
    return JSONObject().put("rows", array)
}

private fun sum(types: List<JSONObject>, field: String): Int? {
    if (types.isEmpty()) return null
    var total = 0L
    for (type in types) total += count(type.opt(field)) ?: return null
    return total.takeIf { it <= Int.MAX_VALUE }?.toInt()
}

private fun count(value: Any?): Int? {
    val d = number(value) ?: return null
    return if (d.isFinite() && d in 0.0..Int.MAX_VALUE.toDouble() && d % 1.0 == 0.0) d.toInt() else null
}

private fun number(value: Any?): Double? = when (value) {
    null, JSONObject.NULL -> null
    is Number -> value.toDouble()
    is String -> value.trim().toDoubleOrNull()
    else -> null
}

private fun truthy(value: Any?): Boolean = when (value) {
    null, JSONObject.NULL -> false
    is Boolean -> value
    is Number -> value.toDouble().let { it != 0.0 && !it.isNaN() }
    is String -> value.isNotEmpty()
    else -> true
}
