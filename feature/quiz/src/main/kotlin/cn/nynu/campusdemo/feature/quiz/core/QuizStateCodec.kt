package cn.nynu.campusdemo.feature.quiz.core

import org.json.JSONArray
import org.json.JSONObject

/** [QuizState] 的 JSON 编解码。解码容错：损坏字段按缺省值处理，不因单条坏数据丢掉整份进度。 */
object QuizStateCodec {
    private const val VERSION = 1

    fun encode(state: QuizState): String {
        val root = JSONObject().put("v", VERSION)
        root.put("filters", JSONObject().apply {
            state.filters.forEach { (course, types) -> if (types.isNotEmpty()) put(course, JSONArray(types.map(QuizType::name))) }
        })
        root.put("sessions", JSONArray(state.sessions.map(::encodeSession)))
        root.put("completed", JSONArray(state.completed.toList()))
        root.put("wrong", JSONObject().apply { state.wrong.forEach { (key, count) -> put(key, count) } })
        root.put("favorites", JSONArray(state.favorites.toList()))
        root.put("results", JSONObject().apply { state.results.forEach { (id, record) -> put(id, encodeRecord(record)) } })
        return root.toString()
    }

    fun decode(text: String?): QuizState {
        if (text.isNullOrBlank()) return QuizState()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return QuizState()
        return QuizState(
            filters = decodeFilters(root.optJSONObject("filters")),
            sessions = decodeSessions(root.optJSONArray("sessions")),
            completed = root.optJSONArray("completed").strings().toSet(),
            wrong = decodeCounts(root.optJSONObject("wrong")),
            favorites = root.optJSONArray("favorites").strings().toSet(),
            results = decodeResults(root.optJSONObject("results")),
        )
    }

    private fun encodeSession(session: QuizSessionState): JSONObject = JSONObject()
        .put("id", session.id)
        .put("course", session.courseId)
        .put("mode", session.mode.name)
        .put("types", JSONArray(session.types.map(QuizType::name)))
        .put("ids", JSONArray(session.questionIds))
        .put("position", session.position)
        .put("answers", JSONObject().apply {
            session.answers.forEach { (key, answer) ->
                put(key, JSONObject().put("c", JSONArray(answer.choices.toList())).put("b", JSONArray(answer.blanks)))
            }
        })
        .put("checked", JSONArray(session.checked.toList()))
        .put("submitted", session.submitted)
        .put("createdAt", session.createdAt)
        .put("pack", session.packSha256)

    private fun decodeSession(raw: JSONObject): QuizSessionState? {
        val id = raw.optString("id")
        val courseId = raw.optString("course")
        val mode = runCatching { QuizMode.valueOf(raw.optString("mode")) }.getOrNull() ?: return null
        val ids = raw.optJSONArray("ids").strings().filter(String::isNotEmpty)
        if (id.isBlank() || courseId.isBlank() || ids.isEmpty()) return null
        val answers = HashMap<String, QuizAnswer>()
        raw.optJSONObject("answers")?.let { map ->
            map.keys().forEach { key ->
                val item = map.optJSONObject(key) ?: return@forEach
                answers[key] = QuizAnswer(item.optJSONArray("c").strings().toSet(), item.optJSONArray("b").strings())
            }
        }
        return QuizSessionState(
            id = id,
            courseId = courseId,
            mode = mode,
            types = raw.optJSONArray("types").strings().mapNotNull { QuizType.entries.firstOrNull { type -> type.name == it } }.toSet(),
            questionIds = ids,
            position = raw.optInt("position", 0).coerceIn(ids.indices),
            answers = answers,
            checked = raw.optJSONArray("checked").strings().toSet(),
            submitted = raw.optBoolean("submitted", false),
            createdAt = raw.optLong("createdAt", 0L),
            packSha256 = raw.optString("pack").trim().lowercase(),
        )
    }

    private fun encodeRecord(record: QuizExamRecord): JSONObject = JSONObject()
        .put("course", record.courseId)
        .put("total", record.total)
        .put("correct", record.correct)
        .put("wrong", record.wrong)
        .put("unanswered", record.unanswered)
        .put("score", record.score)
        .put("wrongIds", JSONArray(record.wrongQuestionIds))
        .put("at", record.submittedAt)

    private fun decodeRecord(id: String, raw: JSONObject): QuizExamRecord? {
        val courseId = raw.optString("course")
        if (id.isBlank() || courseId.isBlank()) return null
        return QuizExamRecord(
            sessionId = id,
            courseId = courseId,
            total = raw.optInt("total", 0),
            correct = raw.optInt("correct", 0),
            wrong = raw.optInt("wrong", 0),
            unanswered = raw.optInt("unanswered", 0),
            score = raw.optInt("score", 0),
            wrongQuestionIds = raw.optJSONArray("wrongIds").strings(),
            submittedAt = raw.optLong("at", 0L),
        )
    }

    private fun decodeFilters(raw: JSONObject?): Map<String, Set<QuizType>> {
        if (raw == null) return emptyMap()
        val out = HashMap<String, Set<QuizType>>()
        raw.keys().forEach { course ->
            val types = raw.optJSONArray(course).strings()
                .mapNotNull { name -> QuizType.entries.firstOrNull { it.name == name } }.toSet()
            if (types.isNotEmpty()) out[course] = types
        }
        return out
    }

    private fun decodeSessions(array: JSONArray?): List<QuizSessionState> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(::decodeSession) }
            .distinctBy(QuizSessionState::id)
    }

    private fun decodeCounts(raw: JSONObject?): Map<String, Int> {
        if (raw == null) return emptyMap()
        val out = HashMap<String, Int>()
        raw.keys().forEach { key -> raw.optInt(key, 0).takeIf { it > 0 }?.let { out[key] = it } }
        return out
    }

    private fun decodeResults(raw: JSONObject?): Map<String, QuizExamRecord> {
        if (raw == null) return emptyMap()
        val out = HashMap<String, QuizExamRecord>()
        raw.keys().forEach { id ->
            val item = raw.optJSONObject(id)
            if (item != null) decodeRecord(id, item)?.let { out[id] = it }
        }
        return out
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { index ->
            if (isNull(index)) null else optString(index).takeIf(String::isNotEmpty)
        }
}
