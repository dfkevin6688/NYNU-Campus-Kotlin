package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

internal fun catUploadPlan(input: JSONObject): JSONObject = when (input.optString("kind", "")) {
    "image" -> imagePlan(input)
    "selection" -> selectionPlan(input)
    else -> JSONObject().put("valid", false)
}

private fun imagePlan(i: JSONObject): JSONObject {
    val bad = JSONObject().put("valid", false).put("width", 0).put("height", 0)
    if (i.has("bytes")) {
        val b = i.opt("bytes")
        if (b !is Number || !isPosInt(b.toDouble(), 20L * 1024 * 1024)) return bad
    }
    val hw = i.has("width")
    val hh = i.has("height")
    if (hw != hh) return bad
    if (!hw) return JSONObject().put("valid", true).put("width", 0).put("height", 0)
    val w = i.opt("width")
    val h = i.opt("height")
    if (w !is Number || h !is Number || !isPosInt(w.toDouble(), 8000) || !isPosInt(h.toDouble(), 8000)) return bad
    val maxSide = if (!i.has("maxSide")) 1707 else {
        val m = i.opt("maxSide")
        if (m !is Number || !isPosInt(m.toDouble(), Int.MAX_VALUE.toLong())) return bad
        m.toInt()
    }
    var rw = w.toInt()
    var rh = h.toInt()
    val mx = maxOf(rw, rh)
    if (mx > maxSide) {
        val s = maxSide.toDouble() / mx
        rw = maxOf(1, Math.round(rw * s).toInt())
        rh = maxOf(1, Math.round(rh * s).toInt())
    }
    return JSONObject().put("valid", true).put("width", rw).put("height", rh)
}

private fun selectionPlan(input: JSONObject): JSONObject {
    val mode = input.optString("mode", "")
    val unknown = mode == "multiple" && input.opt("unknown") == true
    val invalid = JSONObject().put("valid", false).put("ids", JSONArray()).put("unknown", unknown)
    val allowed = input.optJSONArray("allowed") ?: return invalid
    val catalog = hashSetOf<String>()
    for (i in 0 until allowed.length()) {
        val id = allowed.opt(i) as? String ?: return invalid
        if (id.isNotBlank()) catalog.add(id)
    }
    val selection = when (mode) {
        "single" -> JSONArray().put(input.opt("current"))
        "multiple" -> input.optJSONArray("selected") ?: return invalid
        else -> return invalid
    }
    val ids = linkedSetOf<String>()
    for (i in 0 until selection.length()) {
        val id = selection.opt(i) as? String ?: return invalid
        if (id !in catalog) return invalid
        ids.add(id)
    }
    if (ids.isEmpty() || (mode == "multiple" && ids.size < 2 && !unknown)) return invalid
    return JSONObject().put("valid", true).put("ids", JSONArray(ids)).put("unknown", unknown)
}

private fun isPosInt(d: Double, max: Long): Boolean =
    d.isFinite() && d > 0 && d <= max && d == d.toLong().toDouble()
