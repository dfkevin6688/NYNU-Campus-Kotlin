package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

private fun validCount(value: Any?): Long? {
    val n = (value as? Number)?.toDouble() ?: return null
    return n.takeIf { it >= 0 && it < (1L shl 53) && it % 1.0 == 0.0 }?.toLong()
}

internal fun catPhotoSeen(input: JSONObject): JSONObject {
    val items = input.optJSONArray("items") ?: JSONArray()
    val seen = input.optJSONObject("seen")
    val added = JSONArray()
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i)
        val id = item?.opt("id") as? String
        val old = id?.let { seen?.opt(it) }
        val count = validCount(if (old is JSONObject) old.opt("total") else old)
        val total = validCount(item?.opt("total"))
        added.put(if (total == null || count == null) 0L else (total - count).coerceAtLeast(0L))
    }
    return JSONObject().put("added", added)
}
