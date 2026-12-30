package cn.nynu.campusdemo.feature.academic

import org.json.JSONArray
import org.json.JSONObject

// v2: 50m field fix invalidates entries parsed with the old free_score mapping.
private const val FITNESS_CACHE_VERSION = 2
const val FITNESS_CACHE_MIN_YEAR = 2000
const val FITNESS_CACHE_MAX_YEAR = 2100
private const val FITNESS_CACHE_MAX_ITEMS = 16
private const val FITNESS_CACHE_TEXT_LIMIT = 160

private fun JSONObject.fitnessCacheText(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key)
    return value.takeIf { it.isNotEmpty() && it.length <= FITNESS_CACHE_TEXT_LIMIT }
}

fun encodeFitnessCache(results: Map<Int, FitnessResult>): String {
    val years = JSONObject()
    for ((year, result) in results.toSortedMap()) {
        if (year !in FITNESS_CACHE_MIN_YEAR..FITNESS_CACHE_MAX_YEAR) continue
        val entry = JSONObject()
        when (result) {
            is FitnessResult.Scores -> {
                entry.put("kind", "scores")
                entry.put("incomplete", result.incomplete)
                result.total?.let { entry.put("total", it) }
                result.grade?.let { entry.put("grade", it) }
                val items = JSONArray()
                for (item in result.items.take(FITNESS_CACHE_MAX_ITEMS)) {
                    val row = JSONObject().put("name", item.name)
                    item.score?.let { row.put("score", it) }
                    item.grade?.let { row.put("grade", it) }
                    item.measurement?.let { row.put("measurement", it) }
                    items.put(row)
                }
                entry.put("items", items)
            }
            FitnessResult.Empty -> entry.put("kind", "empty")
            is FitnessResult.Failure -> continue
        }
        years.put(year.toString(), entry)
    }
    return JSONObject().put("version", FITNESS_CACHE_VERSION).put("years", years).toString()
}

fun decodeFitnessCache(payload: String): Map<Int, FitnessResult> = runCatching {
    val root = JSONObject(payload)
    if (root.optInt("version") != FITNESS_CACHE_VERSION) return emptyMap()
    val years = root.optJSONObject("years") ?: return emptyMap()
    val decoded = linkedMapOf<Int, FitnessResult>()
    for (key in years.keys()) {
        val year = key.toIntOrNull()?.takeIf { it in FITNESS_CACHE_MIN_YEAR..FITNESS_CACHE_MAX_YEAR } ?: continue
        val entry = years.optJSONObject(key) ?: continue
        when (entry.optString("kind")) {
            "empty" -> decoded[year] = FitnessResult.Empty
            "scores" -> {
                val total = entry.fitnessCacheText("total")
                val grade = entry.fitnessCacheText("grade")
                val incomplete = entry.optBoolean("incomplete", false)
                val array = entry.optJSONArray("items") ?: JSONArray()
                val items = (0 until minOf(array.length(), FITNESS_CACHE_MAX_ITEMS)).mapNotNull { index ->
                    val row = array.optJSONObject(index) ?: return@mapNotNull null
                    val name = row.fitnessCacheText("name") ?: return@mapNotNull null
                    FitnessItem(
                        name = name,
                        score = row.fitnessCacheText("score"),
                        grade = row.fitnessCacheText("grade"),
                        measurement = row.fitnessCacheText("measurement"),
                    )
                }
                val usable = incomplete || total != null || grade != null || items.any { it.hasResult }
                decoded[year] = if (usable) FitnessResult.Scores(total, grade, incomplete, items) else FitnessResult.Empty
            }
        }
    }
    decoded
}.getOrDefault(emptyMap())
