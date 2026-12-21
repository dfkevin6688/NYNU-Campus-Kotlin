package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject

private val schoolOperations = mapOf(
    "account" to "课表", "school-cookie" to "学校会话", "grades" to "成绩",
    "curriculum" to "培养方案", "trajectory" to "行为轨迹", "classroom" to "空教室"
)

// Only local labels enter the history. No account data, URLs, exception text or query arguments.
internal class SchoolTiming(private val kind: String, private val started: Long) {
    private var since = started
    private var phase = if (kind == "trajectory") "读取门户" else "连接学校"
    private val durations = linkedMapOf<String, Long>()

    fun step(label: String, now: Long) {
        if (now < since) return
        val next = when {
            label.startsWith("正在打开") -> "打开教务系统"
            label.startsWith("已核对") -> "读取教务数据"
            else -> "身份核验"
        }
        durations[phase] = (durations[phase] ?: 0L) + now - since
        phase = next
        since = now
    }

    fun finish(history: String, now: Long, at: Long): String {
        val name = schoolOperations[kind] ?: return history
        if (now < since || at <= 0) return history
        step("", now)
        val phases = JSONArray()
        for ((key, ms) in durations) if (ms > 0) {
            phases.put(JSONObject().put("name", key).put("ms", ms))
        }
        val row = JSONObject().put("name", name).put("at", at).put("ms", now - started)
            .put("automatic", false).put("phases", phases)
        val old = runCatching { JSONArray(history) }.getOrNull()
        val rows = JSONArray().put(row)
        val seen = mutableSetOf(name)
        for (i in 0 until (old?.length() ?: 0)) {
            val prior = old?.optJSONObject(i) ?: continue
            val key = prior.optString("name")
            if (key in schoolOperations.values && seen.add(key)) rows.put(prior)
        }
        return rows.toString()
    }
}

internal fun combinedTimings(vararg sources: String): JSONArray {
    val rows = sources.flatMap { raw ->
        val records = runCatching { JSONArray(raw) }.getOrNull() ?: return@flatMap emptyList()
        (0 until records.length()).mapNotNull { records.optJSONObject(it) }
    }
    return JSONArray(rows.sortedByDescending { it.optLong("at") })
}
