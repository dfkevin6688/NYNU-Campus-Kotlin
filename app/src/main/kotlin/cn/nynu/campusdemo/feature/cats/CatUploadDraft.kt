package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

private const val maxDraftCats = 8

/** Only the private in-memory form. No permission, image, or write operation is handled here. */
internal fun catUploadDraft(input: JSONObject): JSONObject? {
    val mode = input.opt("mode") as? String ?: return null
    if (mode !in setOf("single", "multiple")) return null
    val source = input.optJSONArray("allowed") ?: return null
    val allowed = HashSet<String>()
    for (i in 0 until source.length()) {
        val id = source.opt(i) as? String ?: return null
        if (id.isBlank() || id.length > 128) return null
        allowed.add(id)
    }
    val selected = input.optJSONArray("selected") ?: return null
    val picks = LinkedHashSet<String>()
    for (i in 0 until selected.length()) {
        val id = selected.opt(i) as? String ?: return null
        if (id in allowed) picks.add(id)
    }
    if (picks.size > maxDraftCats) return null
    var unknown = input.opt("unknown") == true
    var nextMode = mode
    when (input.opt("change")) {
        "single" -> nextMode = "single"
        "multiple" -> nextMode = "multiple"
        "unknown" -> {
            if (mode != "multiple") return null
            unknown = !unknown
        }
        "pick" -> {
            val id = input.opt("id") as? String ?: return null
            if (mode != "multiple" || id !in allowed) return null
            if (!picks.remove(id)) {
                if (picks.size >= maxDraftCats) return JSONObject().put("limit", true)
                picks.add(id)
            }
        }
        else -> return null
    }
    return JSONObject().put("mode",nextMode).put("selected",JSONArray(picks)).put("unknown",unknown)
}
