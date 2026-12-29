package cn.nynu.campusdemo.feature.learning

import org.json.JSONArray
import org.json.JSONObject

private val assignmentDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

private fun JSONArray.strings() = (0 until length()).mapNotNull { opt(it) as? String }.toSet()
private fun JSONObject.ids(key: String) = optJSONArray(key)?.strings()?.filter(LEARNING_ID::matches)?.toSet().orEmpty()
private fun JSONObject.count(key: String): Long? {
    val n = opt(key) as? Number ?: return null
    return n.toLong().takeIf { it in 0..9_007_199_254_740_991L && it.toDouble() == n.toDouble() }
}
private fun JSONObject.text(key: String) = opt(key) as? String ?: ""
private fun JSONObject.legacyKey() = Triple(text("course"), text("section"), text("title"))

// No persistence until the entire response, including targeted coverage, has been validated.
internal fun mergeHomework(input: JSONObject): JSONObject {
    val data = requireNotNull(input.optJSONObject("data"))
    val synced = requireNotNull(data.opt("synced") as? Number)
    require(synced.toDouble().isFinite())
    val items = requireNotNull(data.optJSONArray("items"))
    val start = input.text("start")
    val old = input.optJSONObject("homework")?.takeIf { start.isNotBlank() && it.text("start") == start }
    val scanned = data.count("scanned")
    val total = data.count("total")
    val counts = scanned != null && total != null && scanned <= total
    checkLearningCoverage(data, old, input.optJSONArray("selected"))
    val manual = data.optBoolean("manualSelection")
    val incomplete = data.optBoolean("partialFullScan")
    val targeted = !input.isNull("targetedCourseIds")
    val checked = data.ids("checkedCourseIds")
    val selected = input.ids("selected")
    if (targeted) {
        val targets = requireNotNull(input.optJSONArray("targetedCourseIds"))
        require(old != null && targets.length() > 0 && targets.strings() == checked)
        require((0 until targets.length()).all { (targets.opt(it) as? String) in checked })
    }
    val fresh = JSONArray()
    val keys = mutableSetOf<Triple<String,String,String>>()
    for (i in 0 until items.length()) {
        val source = requireNotNull(items.optJSONObject(i))
        val row = JSONObject()
        for (field in listOf("course","title","due","status")) {
            row.put(field, requireNotNull(source.opt(field) as? String))
        }
        val id = source.text("courseId")
        require(!targeted || id in checked)
        if (LEARNING_ID.matches(id)) row.put("courseId",id)
        row.put("section", source.text("section"))
            .put("starts", source.text("starts").takeIf(assignmentDate::matches).orEmpty())
            .put("deadline", source.text("deadline")).put("readAt", synced)
            .put("selectionTerm", if (source.optBoolean("manuallySelected") && start.isNotEmpty()) start else JSONObject.NULL)
        keys += row.legacyKey()
        fresh.put(row)
    }
    if (old != null && (targeted || input.optBoolean("preserveSkipped"))) {
        val skipped = data.optJSONArray("skippedNames")?.strings().orEmpty()
        val previous = requireNotNull(old.optJSONArray("items"))
        for (i in 0 until previous.length()) {
            val row = requireNotNull(previous.optJSONObject(i))
            val id = row.text("courseId")
            val keep = when {
                targeted || incomplete -> id !in checked
                manual -> id in selected && id !in checked
                else -> counts && scanned != total && row.text("course") in skipped
            }
            if (keep && (id.isNotEmpty() || row.legacyKey() !in keys)) fresh.put(row)
        }
    }
    val complete = !targeted && !incomplete && (!manual || checked.containsAll(selected))
    val sweep = if (complete) synced else old?.opt("sweepAt") as? Number ?: old?.opt("synced") as? Number ?: 0
    return JSONObject().apply {
        put("synced", synced)
        put("sweepAt", sweep)
        put("start", if (start.isBlank()) JSONObject.NULL else start)
        put("items", fresh)
        if (targeted) {
            put("scanned",old?.opt("scanned"))
            put("total",old?.opt("total"))
        } else if (counts) {
            put("scanned",scanned)
            put("total",total)
        }
    }
}
