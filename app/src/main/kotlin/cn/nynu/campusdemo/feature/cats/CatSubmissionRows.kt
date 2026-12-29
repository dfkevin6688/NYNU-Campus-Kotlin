package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

internal fun catSubmissionRows(input: JSONObject): JSONObject {
    val rows = JSONArray()
    val items = input.optJSONArray("items") ?: JSONArray()
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue
        val status = item.str("status")
        val row = JSONObject()
        row.put("index", i)
        row.put("name", item.str("cat_name"))
        row.put("label", label(status))
        row.put("caption", item.str("caption"))
        row.put("created", item.str("created_at"))
        row.put("thumbKey", item.str("thumbKey"))
        row.put("cancel", status == "pending" && (item.opt("photo_id") as? String)?.isNotBlank() == true)
        rows.put(row)
    }
    return JSONObject().put("rows", rows)
}

private fun JSONObject.str(key: String): String = opt(key) as? String ?: ""

private fun label(status: String): String = when (status) {
    "pending" -> "待公审"
    "approved" -> "已公开"
    "rejected" -> "未通过"
    "cancelled" -> "已撤销"
    else -> status
}
