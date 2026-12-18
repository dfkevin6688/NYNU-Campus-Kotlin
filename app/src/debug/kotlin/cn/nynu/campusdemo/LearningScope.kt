package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject

internal val LEARNING_ID = Regex("""^\d{1,20}:\d{1,20}(?::\d{1,20})?$""")

private fun validIds(arr: JSONArray): Boolean {
    for (i in 0 until arr.length()) {
        val v = arr.opt(i)
        if (v !is String || !LEARNING_ID.matches(v)) return false
    }
    return true
}

private fun pickOf(input: JSONObject, start: String): JSONObject? {
    if (start.isBlank()) return null
    val p = input.optJSONObject("pick") ?: return null
    if ((p.opt("start") as? String) != start) return null
    val known = p.optJSONArray("known") ?: return null
    val selected = p.optJSONArray("selected") ?: return null
    return if (validIds(known) && validIds(selected)) p else null
}

internal fun learningScope(input: JSONObject): String {
    val start = input.opt("start") as? String ?: ""
    val trusted = input.optBoolean("trusted", false)
    val full = input.optBoolean("full", false)
    val catalog = input.optBoolean("catalog", false)
    val inbox = input.optJSONArray("inboxCourses")
    val names = JSONArray()
    if (start.isNotEmpty() && trusted) {
        val src = input.optJSONArray("names")
        if (src != null) {
            val seen = mutableSetOf<String>()
            for (i in 0 until src.length()) {
                val v = src.opt(i)
                if (v is String && v.isNotEmpty() && seen.add(v)) names.put(v)
            }
        }
    }
    val pick = pickOf(input, start)
    if (!full && !catalog && inbox == null && pick == null && names.length() == 0) return ""
    return JSONObject().apply {
        put("start", start)
        put("names", names)
        put("full", full)
        put("catalog", catalog)
        if (pick != null) put("selected", pick.optJSONArray("selected"))
        if (inbox != null) put("inboxCourses", inbox)
    }.toString()
}

internal fun learningChoices(rows: JSONArray, pick: JSONObject?): JSONArray {
    if (rows.length() > 512) throw IllegalArgumentException("too many rows")
    val picked = mutableSetOf<String>()
    val known = mutableSetOf<String>()
    if (pick != null) {
        pick.optJSONArray("selected")?.let { a ->
            for (i in 0 until a.length()) {
                (a.opt(i) as? String)?.let { if (LEARNING_ID.matches(it)) picked.add(it) }
            }
        }
        pick.optJSONArray("known")?.let { a ->
            for (i in 0 until a.length()) {
                (a.opt(i) as? String)?.let { if (LEARNING_ID.matches(it)) known.add(it) }
            }
        }
    }
    val out = JSONArray()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: throw IllegalArgumentException("row")
        val id = row.opt("id") as? String ?: throw IllegalArgumentException("id")
        if (id.isNotEmpty() && !LEARNING_ID.matches(id)) throw IllegalArgumentException("id")
        val name = row.opt("name") as? String ?: throw IllegalArgumentException("name")
        if (name.isEmpty() || name.length > 500) throw IllegalArgumentException("name")
        val suggested = if (row.has("suggested")) {
            row.opt("suggested") as? Boolean ?: throw IllegalArgumentException("suggested")
        } else false
        val starts = if (row.has("starts")) {
            row.opt("starts") as? String ?: throw IllegalArgumentException("starts")
        } else ""
        val checked = id.isNotEmpty() && (if (pick != null) picked.contains(id) else suggested)
        val info = if (id.isEmpty()) {
            "学习通未提供可识别的班级编号"
        } else {
            val parts = mutableListOf<String>()
            if (starts.isNotEmpty()) parts.add(starts)
            val label = if (pick != null) {
                if (!known.contains(id)) "新出现" else if (suggested) "建议选择" else ""
            } else if (suggested) "建议选择" else ""
            if (label.isNotEmpty()) parts.add(label)
            parts.joinToString(" · ")
        }
        out.put(JSONObject().apply {
            put("id", id)
            put("name", name)
            put("checked", checked)
            put("info", info)
        })
    }
    return out
}
