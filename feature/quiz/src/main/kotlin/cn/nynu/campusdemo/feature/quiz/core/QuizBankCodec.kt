package cn.nynu.campusdemo.feature.quiz.core

import org.json.JSONArray
import org.json.JSONObject

/** 解析离线题包（manifest + 单课程题包），对缺失字段和非法答案抛 [QuizPackFormatException]。 */
object QuizBankCodec {
    fun typeKey(type: QuizType): String = when (type) {
        QuizType.Single -> "single"
        QuizType.Multiple -> "multiple"
        QuizType.Judgment -> "judgment"
        QuizType.Fill -> "fill"
    }

    fun typeOf(raw: String?): QuizType? = when (raw) {
        "single" -> QuizType.Single
        "multiple" -> QuizType.Multiple
        "judgment" -> QuizType.Judgment
        "fill" -> QuizType.Fill
        else -> null
    }

    fun parseManifest(text: String): QuizManifest {
        val root = runCatching { JSONObject(text) }.getOrElse { throw QuizPackFormatException("manifest is not valid JSON") }
        if (root.optInt("schemaVersion", 0) != 1) throw QuizPackFormatException("unsupported manifest schema")
        val array = root.optJSONArray("courses") ?: throw QuizPackFormatException("manifest has no courses")
        val courses = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: throw QuizPackFormatException("bad course entry $index")
            parseCourseInfo(item)
        }
        if (courses.isEmpty()) throw QuizPackFormatException("manifest has no courses")
        return QuizManifest(root.optString("version"), courses.sortedBy(QuizCourseInfo::order))
    }

    private fun parseCourseInfo(raw: JSONObject): QuizCourseInfo {
        val id = raw.optString("id")
        if (id.isBlank()) throw QuizPackFormatException("course id is empty")
        val countsRaw = raw.optJSONObject("counts") ?: JSONObject()
        val counts = QuizType.entries.associateWith { type -> countsRaw.optInt(typeKey(type), 0) }
        return QuizCourseInfo(
            id = id,
            title = raw.optString("title").ifBlank { id },
            shortName = raw.optString("shortName").ifBlank { raw.optString("title") },
            order = raw.optInt("order", 0),
            counts = counts,
            packSha256 = raw.optString("sha256").trim().lowercase(),
            bytes = raw.optLong("bytes", 0L).coerceAtLeast(0L),
        )
    }

    fun parseCourse(text: String, expectedCourseId: String? = null): List<QuizQuestion> {
        val root = runCatching { JSONObject(text) }.getOrElse { throw QuizPackFormatException("course pack is not valid JSON") }
        if (root.optInt("schemaVersion", 0) != 1) throw QuizPackFormatException("unsupported course pack schema")
        val courseId = root.optString("courseId")
        if (courseId.isBlank()) throw QuizPackFormatException("course pack has no courseId")
        if (expectedCourseId != null && courseId != expectedCourseId) {
            throw QuizPackFormatException("course pack mismatch: expected $expectedCourseId but was $courseId")
        }
        val array = root.optJSONArray("questions") ?: throw QuizPackFormatException("course pack has no questions")
        val questions = (0 until array.length()).map { index ->
            val item = array.optJSONObject(index) ?: throw QuizPackFormatException("bad question entry $index")
            parseQuestion(courseId, item)
        }
        if (questions.map(QuizQuestion::key).toSet().size != questions.size) {
            throw QuizPackFormatException("duplicate question id in course $courseId")
        }
        return questions
    }

    private fun parseQuestion(courseId: String, raw: JSONObject): QuizQuestion {
        val id = raw.optString("id")
        val stem = raw.optString("stem")
        if (id.isBlank() || stem.isBlank()) throw QuizPackFormatException("question without id or stem in $courseId")
        val type = typeOf(raw.optString("type")) ?: throw QuizPackFormatException("unknown question type for $id")
        val options = parseOptions(raw.optJSONArray("options"))
        val answer = raw.optString("answer")
        val explanation = raw.optString("explanation")
        val blanks = if (type == QuizType.Fill) parseBlanks(raw.optJSONArray("blanks"), answer, id) else emptyList()
        val answerKeys = if (type == QuizType.Fill) emptySet() else choiceKeys(type, options, answer, id)
        return QuizQuestion(
            courseId = courseId,
            sourceId = id,
            type = type,
            chapter = raw.optString("chapter"),
            numberInType = raw.optInt("no", 0),
            stem = stem.trim(),
            options = options,
            answerKeys = answerKeys,
            blanks = blanks,
            rawAnswer = answer,
            explanation = explanation.trim(),
            note = raw.optString("note"),
        )
    }

    private fun parseOptions(array: JSONArray?): List<QuizOption> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val pair = array.optJSONArray(index) ?: return@mapNotNull null
            val key = pair.optString(0)
            val text = pair.optString(1)
            if (key.isBlank() || text.isBlank()) null else QuizOption(key, text)
        }
    }

    private fun parseBlanks(array: JSONArray?, answer: String, id: String): List<List<String>> {
        if (array == null) return listOf(listOf(answer.trim())).filter { it.first().isNotEmpty() }
        val groups = (0 until array.length()).map { index ->
            val group = array.optJSONArray(index) ?: throw QuizPackFormatException("bad blanks for $id")
            (0 until group.length()).map { group.optString(it).trim() }.filter(String::isNotEmpty).distinct()
        }
        if (groups.isEmpty() || groups.any { it.isEmpty() }) throw QuizPackFormatException("empty accepted answers for $id")
        return groups
    }

    private fun choiceKeys(type: QuizType, options: List<QuizOption>, answer: String, id: String): Set<String> {
        val keys = options.map(QuizOption::key).toSet()
        if (type == QuizType.Judgment) {
            val all = setOf("A", "B")
            if (keys.isNotEmpty() && keys != all) throw QuizPackFormatException("judgment $id needs A/B options")
            return when (answer.trim()) {
                "对", "正确", "A" -> setOf("A")
                "错", "错误", "B" -> setOf("B")
                else -> throw QuizPackFormatException("bad judgment answer for $id: $answer")
            }
        }
        if (options.size < 2) throw QuizPackFormatException("question $id needs at least two options")
        val letters = answer.trim().uppercase()
        if (letters.isEmpty() || letters.any { it.toString() !in keys }) throw QuizPackFormatException("answer key not in options for $id")
        if (letters.toSet().size != letters.length) throw QuizPackFormatException("duplicate answer key for $id")
        if (type == QuizType.Single && letters.length != 1) throw QuizPackFormatException("single question $id has multiple keys")
        return letters.map { it.toString() }.toSet()
    }
}
