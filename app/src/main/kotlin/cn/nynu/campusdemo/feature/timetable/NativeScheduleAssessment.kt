package cn.nynu.campusdemo.feature.timetable

import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.feature.academic.ecmaSchoolWhitespace

internal data class TimetableAssessment(
    val code: String,
    val method: String,
    val meta: AssessmentMeta
) {
    companion object {
        fun from(row: JSONObject) = TimetableAssessment(
            (row.opt("code") as? String).orEmpty().trim(),
            (row.opt("method") as? String).orEmpty(),
            AssessmentMeta.from(row)
        )
    }
}

private val languageOrdinal = Regex("""^(大学英语|大学日语)\(?([一二三四五六1-6])\)?$""")
private val assessmentCode = Regex("[a-z0-9]+")

internal fun assessmentNameKey(name: String): String {
    val clean = Normalizer.normalize(name, Normalizer.Form.NFKC).filterNot(::ecmaSchoolWhitespace)
    val alias = languageOrdinal.matchEntire(clean) ?: return clean
    val ordinal = alias.groupValues[2]
    val digit = "一二三四五六".indexOf(ordinal).takeIf { it >= 0 }?.plus(1)?.toString() ?: ordinal
    return alias.groupValues[1] + digit
}

/**
 * Matches only the already-read same-term plan. Keys are timetable rows, so repeated
 * occurrences of a single course do not compete with one another during decoding.
 */
internal fun matchNativeTimetableAssessment(data: JSONObject): Map<Int, TimetableAssessment> {
    val term = data.getString("term")
    val source = data.getJSONObject("assessmentSource")
    require(source.getString("term") == term && term.matches(Regex("20[0-9]{2}-[12]")))
    val plan = source.getJSONArray("plan")
    val courses = data.getJSONArray("courses")
    require(plan.length() in 1..512 && courses.length() in 1..256)

    val byCode = HashMap<String, MutableMap<Pair<String, String>, TimetableAssessment>>()
    val byName = HashMap<String, MutableMap<Pair<String, String>, TimetableAssessment>>()
    for (index in 0 until plan.length()) {
        val item = plan.getJSONObject(index)
        val binding = TimetableAssessment.from(item)
        val code = binding.code.lowercase(Locale.ROOT)
        val name = item.get("name") as? String ?: throw IllegalArgumentException("课程名无效")
        val key = assessmentNameKey(name)
        require(code.length in 1..96 && assessmentCode.matches(code) && name.length in 1..170 && key.isNotEmpty())
        require(item.opt("method") is String && binding.method.length <= 30)
        val identity = code to binding.method
        // Same code + method is the legacy identity of duplicate plan rows.
        byCode.getOrPut(code) { LinkedHashMap() }[identity] = binding
        byName.getOrPut(key) { LinkedHashMap() }[identity] = binding
    }
    return buildMap {
        for (index in 0 until courses.length()) {
            val row = courses.getJSONObject(index)
            val code = (row.opt("code") as? String).orEmpty().trim().lowercase(Locale.ROOT)
            val name = row.opt("name") as? String ?: continue
            val candidates = if (code.isNotEmpty()) byCode[code] else byName[assessmentNameKey(name)]
            candidates?.values?.singleOrNull()?.let { put(index,it) }
        }
    }
}
