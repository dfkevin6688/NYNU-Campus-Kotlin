package cn.nynu.campusdemo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal const val LEARNING_CACHE = "learning.v3"
private const val SWEEP = 6 * 60 * 60_000L
private const val INBOX = 5 * 60_000L
private val noticeId = Regex("[0-9a-fA-F]{32}")

internal data class LearningPlan(val sweep: Boolean, val inbox: Boolean)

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
    if (incoming.optBoolean("relinked")) {
        result.remove("seen")
        result.remove("attempt")
        result.remove("failures")
    }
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
    val sweep = old?.optString("start") != term || sweepAt <= 0 || sweepAt > now || now - sweepAt >= SWEEP
    val last = cache.optLong("attempt")
    val wait = INBOX * (1 shl cache.optInt("failures").coerceIn(0, 3))
    val inbox = cache.optString("inboxTerm") != term || last <= 0 || last > now || now - last >= wait
    return if (sweep || inbox) LearningPlan(sweep, inbox) else null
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

internal data class InboxChanges(val ids: List<String>, val names: List<String>, val unknownDeadline: Boolean)

internal fun inboxChanges(result: JSONObject?, known: Set<String>): InboxChanges? {
    val rows = result?.optJSONArray("publications") ?: return null
    val ids = linkedSetOf<String>()
    val courses = linkedSetOf<String>()
    var unknown = false
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val id = row.optString("id")
        if (!noticeId.matches(id) || id in known) continue
        val name = (row.opt("course") as? String)?.trim().orEmpty()
        if (name.length in 1..170) courses.add(name)
        else if (row.optString("kind") == "deadline") unknown = true
        else continue
        ids.add(id)
    }
    return InboxChanges(ids.toList(), courses.toList(), unknown)
}

internal interface LearningReader {
    suspend fun inbox(known: Set<String>): JSONObject?
    suspend fun assignments(scope: String): JSONObject?
}

// cache is a detached, scoped copy. Every durable write must still pass the caller's
// owner + epoch + foreground checks. Never store the raw inbox or any credentials.
internal suspend fun runLearningRefresh(
    cache: JSONObject, start: LocalDate, names: List<String>, plan: LearningPlan,
    reader: LearningReader, now: () -> Long, current: () -> Boolean,
    persist: suspend (JSONObject, Boolean) -> Unit
) {
    val term = start.toString()
    val pick = cache.optJSONObject("pick")?.takeIf { it.optString("start") == term }
    val selected = pick?.optJSONArray("selected")
    suspend fun scan(hints: List<String>?): Boolean {
        if (!current() || names.size > 256 || names.any { it.length > 170 } ||
            (selected != null && selected.length() !in 1..512)) return false
        val input = JSONObject().put("start", term).put("trusted", true).put("names", JSONArray(names))
            .put("pick", pick).put("inboxCourses", hints?.let { JSONArray(it) })
        val scope = learningScope(input)
        if (scope.isBlank() || scope.length > 48_000 ||
            (pick != null && !JSONObject(scope).has("selected"))) return false
        val data = reader.assignments(scope) ?: return false
        if (!current() || data.optBoolean("partialFullScan") || data.optLong("synced") <= 0 ||
            data.optBoolean("inboxTargeted") != (hints != null)) return false
        val old = cache.optJSONObject("homework")
        val checked = data.optJSONArray("checkedCourseIds") ?: return false
        val count = data.optInt("scanned", -1)
        if (count <= 0 || count > data.optInt("total", -1) ||
            (old != null && data.optLong("synced") < old.optLong("synced") && old.optLong("synced") <= now()) ||
            (hints != null && (checked.length() != count || count != hints.size)) ||
            (selected != null && !data.optBoolean("manualSelection"))) return false
        val merged = withContext(Dispatchers.Default) {
            mergeHomework(JSONObject().put("start", term).put("data", data)
                .put("homework", old).put("selected", selected).put("preserveSkipped", true)
                .put("targetedCourseIds", if (hints != null) checked else null))
        }
        if (!current()) return false
        cache.put("homework", merged)
        persist(cache, true)
        return true
    }

    if (plan.sweep && !scan(null)) return
    if (!plan.inbox || !current()) return
    if (cache.optString("inboxTerm") != term)
        cache.put("inboxTerm", term).put("failures", 0).remove("seen")
    val seen = cache.optJSONArray("seen") ?: JSONArray()
    val known = (0 until seen.length()).map { seen.optString(it) }.filter(noticeId::matches).toSet()
    cache.put("attempt", now())
    persist(cache, false)
    if (!current()) return
    val changes = inboxChanges(reader.inbox(known), known)
    if (!current()) return
    cache.put("failures", if (changes == null) cache.optInt("failures").coerceIn(0, 2) + 1 else 0)
    persist(cache, false)
    if (changes == null || changes.ids.isEmpty()) return
    if (!plan.sweep) {
        val hints = changes.names.takeUnless { changes.unknownDeadline || it.size > 20 }
        if (!scan(hints)) return
    }
    if (current()) {
        cache.put("seen", JSONArray((changes.ids + known).distinct().take(200)))
        persist(cache, false)
    }
}
