package cn.nynu.campusdemo.feature.learning

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal const val LEARNING_CACHE = "learning.v3"
private const val SWEEP = 6 * 60 * 60_000L

internal data class LearningPlan(val sweep: Boolean)

// Only import a settled service result. A missing/older reply cannot replace a successful
// snapshot. The UUID is rotated on logout; the school identifier never enters this cache.
internal fun acceptLearningHandoff(old: JSONObject?, incoming: JSONObject, scope: String): JSONObject? {
    if (scope.isBlank() || incoming.opt("connected") != true || incoming.opt("busy") != false) return null
    val prior = old?.takeIf { it.optString("scope") == scope }
    val previous = prior?.optJSONObject("homework")
    val work = incoming.optJSONObject("homework") ?: return null
    val rows = work.optJSONArray("items") ?: return null
    val stamp = (work.opt("synced") as? Number)?.toLong() ?: return null
    if (stamp <= 0 || stamp < (previous?.optLong("synced") ?: 0) ||
        runCatching { LocalDate.parse(work.opt("start") as? String ?: "") }.isFailure) return null
    if (previous != null && previous.optLong("synced") == stamp &&
        (previous.optJSONArray("items")?.length() ?: 0) > 0 && rows.length() == 0) return null
    if ((0 until rows.length()).any { i ->
        val row = rows.optJSONObject(i)
        row == null || listOf("course", "title", "due", "status").any { row.opt(it) !is String }
    }) return null
    // Whitelist the historical assignment format. Unknown fields (e.g. links) stay out of prefs.
    val cleanRows = JSONArray()
    for (index in 0 until rows.length()) {
        val source = rows.getJSONObject(index)
        val clean = JSONObject()
        for (key in listOf("course", "title", "due", "status", "courseId", "starts", "deadline", "section", "selectionTerm"))
            if (source.opt(key) is String) clean.put(key, source.getString(key))
        (source.opt("readAt") as? Number)?.let { clean.put("readAt", it) }
        cleanRows.put(clean)
    }
    val snapshot = JSONObject().put("items", cleanRows).put("start", work.getString("start")).put("synced", stamp)
    for (key in listOf("sweepAt", "scanned", "total"))
        (work.opt(key) as? Number)?.let { snapshot.put(key, it) }
    val pick = incoming.optJSONObject("pick")?.let { original ->
        val safe = JSONObject().put("start", original.optString("start"))
        for (key in listOf("known", "selected")) {
            val ids = original.optJSONArray(key) ?: return null
            if (ids.length() > 512 || (0 until ids.length()).any { !LEARNING_ID.matches(ids.optString(it)) }) return null
            safe.put(key, JSONArray(ids.toString()))
        }
        safe
    }
    val result = prior?.let { JSONObject(it.toString()) } ?: JSONObject()
    return result.put("scope", scope).put("connected", true)
        .put("authRequired", incoming.optBoolean("authRequired"))
        .put("homework", snapshot).put("pick", pick)
}

// An empty response is not evidence of an empty assignment list. Only the reader can
// certify coverage. Explicit manual deselection remains a separate user action.
internal fun checkLearningCoverage(data: JSONObject, previous: JSONObject?, selected: JSONArray?) {
    if (data.optJSONArray("items")?.length() != 0 || (previous?.optJSONArray("items")?.length() ?: 0) == 0) return
    val scanned = data.opt("scanned") as? Number
    val total = data.opt("total") as? Number
    val deselected = data.optBoolean("manualSelection") && selected?.length() == 0
    require(scanned != null && total != null && scanned.toDouble() == scanned.toInt().toDouble() &&
        total.toDouble() == total.toInt().toDouble() && total.toInt() >= scanned.toInt() &&
        (scanned.toInt() > 0 || (scanned.toInt() == 0 && deselected)))
}

internal fun learningPlan(cache: JSONObject, term: String, now: Long, enabled: Boolean, online: Boolean,
                          busy: Boolean): LearningPlan? {
    if (busy || !enabled || !online || term.isBlank() || !cache.optBoolean("connected") ||
        cache.optBoolean("authRequired")) return null
    val old = cache.optJSONObject("homework")
    val sweepAt = old?.optLong("sweepAt", old.optLong("synced")) ?: 0L
    val due = old?.optString("start") != term || sweepAt <= 0 || sweepAt > now || now - sweepAt >= SWEEP
    return if (due) LearningPlan(true) else null
}

internal class LearningWindow {
    private var claimed: Pair<String, String>? = null
    fun claim(scope: String, term: String): Boolean {
        val key = scope to term
        if (scope.isBlank() || term.isBlank() || claimed == key) return false
        claimed = key
        return true
    }
    fun background() { claimed = null }
}

/** Reads assignments from the official course homework pages; no inbox/notification path. */
internal interface LearningReader {
    suspend fun assignments(scope: String): JSONObject?
}

// cache is a detached, scoped copy. Every durable write must still pass the caller's
// owner + epoch + foreground checks. Never store raw pages or any credentials.
internal suspend fun runLearningRefresh(
    cache: JSONObject, start: LocalDate, names: List<String>, plan: LearningPlan,
    reader: LearningReader, now: () -> Long, current: () -> Boolean,
    persist: suspend (JSONObject, Boolean) -> Unit
) {
    if (!plan.sweep) return
    val term = start.toString()
    val pick = cache.optJSONObject("pick")?.takeIf { it.optString("start") == term }
    val selected = pick?.optJSONArray("selected")
    if (!current() || names.size > 256 || names.any { it.length > 170 } ||
        (selected != null && selected.length() !in 1..512)) return
    val input = JSONObject().put("start", term).put("trusted", true).put("names", JSONArray(names))
        .put("pick", pick)
    val scope = learningScope(input)
    if (scope.isBlank() || scope.length > 48_000 ||
        (pick != null && !JSONObject(scope).has("selected"))) return
    val data = reader.assignments(scope) ?: return
    if (!current() || data.optBoolean("partialFullScan") || data.optLong("synced") <= 0) return
    val old = cache.optJSONObject("homework")
    val count = data.optInt("scanned", -1)
    if (count <= 0 || count > data.optInt("total", -1) ||
        (old != null && data.optLong("synced") < old.optLong("synced") && old.optLong("synced") <= now()) ||
        (selected != null && !data.optBoolean("manualSelection"))) return
    val merged = withContext(Dispatchers.Default) {
        mergeHomework(JSONObject().put("start", term).put("data", data)
            .put("homework", old).put("selected", selected).put("preserveSkipped", true))
    }
    if (!current()) return
    cache.put("homework", merged)
    persist(cache, true)
}
