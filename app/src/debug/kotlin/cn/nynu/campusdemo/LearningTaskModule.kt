package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal enum class LearningManualMode { Sync, Full, Courses }

internal data class LearningTerm(val start: LocalDate, val names: List<String>) {
    fun scope(state: JSONObject?, mode: LearningManualMode) = learningScope(JSONObject()
        .put("start", start.toString()).put("trusted", names.isNotEmpty()).put("names", JSONArray(names))
        .put("pick", learningPick(state, start))
        .put("catalog", mode == LearningManualMode.Courses).put("full", mode == LearningManualMode.Full))
}

// Fallback exactly matches the legacy academic calendar when no current timetable has been synced.
internal fun activeLearningTerm(schedule: Schedule?, day: LocalDate): LearningTerm? {
    if (schedule != null && schedule.weekAt(day) != null)
        return LearningTerm(schedule.termStart, schedule.rows.map { it.name }.distinct())
    return listOf(LocalDate.of(2026, 9, 7), LocalDate.of(2027, 2, 22))
        .firstOrNull { CampusClock.week(it, day) != null }?.let { LearningTerm(it, emptyList()) }
}

internal fun scopedLearningState(raw: String?, scope: String): JSONObject? = raw?.let {
    runCatching { JSONObject(it) }.getOrNull()?.takeIf { state -> state.optString("scope") == scope }
}

internal fun learningPick(state: JSONObject?, start: LocalDate): JSONObject? =
    state?.optJSONObject("pick")?.takeIf { it.optString("start") == start.toString() }

internal fun needsAssignmentRead(state: JSONObject?, term: LearningTerm, mode: LearningManualMode): Boolean =
    mode != LearningManualMode.Sync || learningPick(state, term.start)?.optJSONArray("selected")?.length() != 0


internal data class LearningManualReply(val data: JSONObject? = null, val error: String? = null, val auth: Boolean = false)

/** Waiting, offline reader errors and cancellation must not turn into a persistent account failure. */
internal fun manualLearningNeedsLogin(reply: LearningManualReply) =
    reply.auth && listOf("超时", "超出", "超过", "取消", "中断").none { reply.error.orEmpty().contains(it) }

internal fun markManualLearningLoginRequired(old: JSONObject?, scope: String): JSONObject =
    (old?.takeIf { it.optString("scope") == scope }?.let { JSONObject(it.toString()) } ?: JSONObject())
        .put("scope", scope).put("authRequired", true)

internal sealed interface LearningManualRead {
    data object Inactive : LearningManualRead
    data object NoSelection : LearningManualRead
    data class Received(val result: LearningManualReply, val selectedAtStart: Set<String>?) : LearningManualRead
}

internal fun checkedLearningSelection(state: JSONObject?, term: LearningTerm): Set<String>? =
    learningPick(state, term.start)?.optJSONArray("selected")?.let { selected ->
        (0 until selected.length()).mapNotNull { (selected.opt(it) as? String)?.takeIf(LEARNING_ID::matches) }.toSet()
    }

internal suspend fun fetchManualLearning(
    existing: JSONObject?, term: LearningTerm, mode: LearningManualMode, current: () -> Boolean,
    reader: suspend (String) -> LearningManualReply
): LearningManualRead {
    if (!current()) return LearningManualRead.Inactive
    if (!needsAssignmentRead(existing, term, mode)) return LearningManualRead.NoSelection
    val chosen = checkedLearningSelection(existing, term)
    val outcome = reader(term.scope(existing, mode))
    return if (current()) LearningManualRead.Received(outcome, chosen) else LearningManualRead.Inactive
}

internal fun nativeLearningPick(rows: JSONArray, selected: JSONArray, term: LearningTerm): JSONObject {
    val known = learningChoices(rows, null)
    val allowed = (0 until known.length()).mapNotNull {
        known.getJSONObject(it).optString("id").takeIf(LEARNING_ID::matches)
    }.toCollection(linkedSetOf())
    require(selected.length() <= 512)
    val chosen = linkedSetOf<String>()
    for (i in 0 until selected.length()) {
        val id = selected.opt(i) as? String ?: throw IllegalArgumentException("selection")
        require(id in allowed)
        chosen.add(id)
    }
    return JSONObject().put("start", term.start.toString())
        .put("selected", JSONArray(chosen)).put("known", JSONArray(allowed))
}

internal fun commitLearningPick(old: JSONObject?, scope: String, choice: JSONObject?): JSONObject =
    (old?.takeIf { it.optString("scope") == scope }?.let { JSONObject(it.toString()) } ?: JSONObject())
        .put("scope", scope).put("pick", choice).put("showFull", false)

internal fun manualLearningResult(
    old: JSONObject?, data: JSONObject, scope: String, term: LearningTerm, mode: LearningManualMode
): JSONObject {
    require(mode != LearningManualMode.Courses && !data.optBoolean("inboxTargeted"))
    val safe = old?.takeIf { it.optString("scope") == scope }
    val start = term.start.toString()
    val previous = safe?.optJSONObject("homework")?.takeIf { it.optString("start") == start }
    val stamp = data.opt("synced") as? Number ?: throw IllegalArgumentException("timestamp")
    require(stamp.toDouble().isFinite() && stamp.toLong() > 0 && stamp.toLong() >= (previous?.optLong("synced") ?: 0))
    val scanned = data.opt("scanned") as? Number ?: throw IllegalArgumentException("coverage")
    val total = data.opt("total") as? Number ?: throw IllegalArgumentException("coverage")
    require(scanned.toDouble() == scanned.toInt().toDouble() && total.toDouble() == total.toInt().toDouble() &&
        scanned.toInt() in 0..total.toInt())
    val pick = learningPick(safe, term.start)
    val selected = pick?.optJSONArray("selected")
    if (mode == LearningManualMode.Sync && selected != null) require(data.optBoolean("manualSelection"))
    if (mode == LearningManualMode.Full) require(!data.optBoolean("manualSelection"))
    // A partial full scan is successful only when at least one whole course was read.
    if (data.optBoolean("partialFullScan")) require(mode == LearningManualMode.Full && scanned.toInt() > 0)
    val merged = mergeHomework(JSONObject().put("data", data).put("homework", previous).put("start", start)
        .put("selected", selected).put("preserveSkipped", true))
    val incoming = JSONObject().put("connected", true).put("busy", false)
        .put("homework", merged).put("pick", pick)
    return requireNotNull(acceptLearningHandoff(safe, incoming, scope)).put("showFull", mode == LearningManualMode.Full)
}

internal fun nativeLearningDashboard(state: JSONObject?, term: LearningTerm?, busy: Boolean = false): JSONObject {
    val connected = state?.optBoolean("connected") == true
    val homework = state?.optJSONObject("homework")
    if (!connected || homework == null || term == null) return JSONObject().put("connected", connected)
        .put("ready", false).put("busy", busy).put("items", JSONArray())
    val selected = checkedLearningSelection(state, term)
    // Selecting a narrower scope updates the display, not the last-known offline records.
    val display = if (selected != null && state?.optBoolean("showFull") != true) {
        val filtered = JSONArray()
        val records = homework.optJSONArray("items")
        for (index in 0 until (records?.length() ?: 0)) {
            val row = records?.optJSONObject(index) ?: continue
            if (row.optString("courseId") in selected) filtered.put(row)
        }
        JSONObject(homework.toString()).put("items", filtered)
    } else homework
    return projectLearningTasks(display, term.start, term.names).put("busy", busy)
}
