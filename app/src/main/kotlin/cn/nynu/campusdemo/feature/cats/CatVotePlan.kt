package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

private val ID_RE = Regex("^[a-zA-Z0-9_-]+$")

internal fun catVotePlan(input: JSONObject): JSONObject {
    val remaining = nonNegativeInt(input.opt("remaining"))
    val busy = input.optBoolean("busy", false)
    val voted = HashSet<String>()
    input.optJSONArray("voted")?.let { arr ->
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            if (v is String) voted.add(v)
        }
    }

    val rows = JSONArray()
    val seen = HashSet<String>()
    val cats = input.optJSONArray("cats")
    if (cats != null) {
        for (i in 0 until cats.length()) {
            val cat = cats.optJSONObject(i) ?: continue
            val id = cat.opt("id") as? String ?: continue
            if (!ID_RE.matches(id) || !seen.add(id)) continue
            val isVoted = id in voted
            rows.put(
                JSONObject()
                    .put("index", i)
                    .put("id", id)
                    .put("votes", nonNegativeInt(cat.opt("votes")))
                    .put("voted", isVoted)
                    .put("enabled", !busy && (isVoted || remaining > 0))
            )
        }
    }

    return JSONObject()
        .put("remaining", remaining)
        .put("rows", rows)
}

private fun nonNegativeInt(v: Any?): Int {
    if (v !is Number) return 0
    val d = v.toDouble()
    return if (d >= 0.0 && d <= Int.MAX_VALUE.toDouble() && d % 1.0 == 0.0) d.toInt() else 0
}
