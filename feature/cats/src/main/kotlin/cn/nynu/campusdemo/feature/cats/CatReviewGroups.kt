package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

internal fun catReviewGroups(input: JSONObject): JSONObject {
    val groups = input.optJSONObject("groups") ?: return invalid()
    val specs = arrayOf(
        Pair("photo", "照片认猫"),
        Pair("note", "介绍修改"),
        Pair("appeal", "信息纠错")
    )
    val rows = JSONArray()
    var total = 0L
    for ((kind, title) in specs) {
        val group = groups.optJSONObject(kind) ?: return invalid()
        val count = countOf(group.opt("count")) ?: return invalid()
        val names = namesOf(group.opt("names")) ?: return invalid()
        total += count
        if (total > Int.MAX_VALUE) return invalid()
        rows.put(JSONObject().apply {
            put("kind", kind)
            put("title", title)
            put("count", count)
            put("names", names)
        })
    }
    return JSONObject().apply {
        put("valid", true)
        put("total", total.toInt())
        put("rows", rows)
    }
}

private fun countOf(value: Any?): Int? {
    if (value == null || value == JSONObject.NULL || value !is Number) return null
    val d = value.toDouble()
    if (d < 0.0 || d > Int.MAX_VALUE.toDouble() || d % 1.0 != 0.0) return null
    return d.toInt()
}

private fun namesOf(value: Any?): String? {
    if (value !is JSONArray) return null
    val names = LinkedHashSet<String>()
    for (i in 0 until value.length()) {
        val item = value.opt(i)
        if (item !is String) return null
        val name = item.trim()
        if (name.isNotEmpty()) names.add(name)
    }
    return names.joinToString("、")
}

private fun invalid(): JSONObject = JSONObject().apply {
    put("valid", false)
    put("total", 0)
    put("rows", JSONArray())
}
