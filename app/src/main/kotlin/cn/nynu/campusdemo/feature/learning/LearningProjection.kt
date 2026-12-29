package cn.nynu.campusdemo.feature.learning

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale
import cn.nynu.campusdemo.core.model.CampusClock

// Match courses.js, including ECMAScript whitespace.
private const val space = """[\t\n\u000B\u000C\r \u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF]"""
private val spaces = Regex(space + "+")
private val years = Regex(
    """(?:^|[^\d])(20\d{2}|\d{2})@*[-/]@*(20\d{2}|\d{2})@*(?:[-/(]|学年@*第?)@*([12一二])(?:学期)?(?!\d)""".replace("@", space)
)
private val season = Regex("""(20\d{2})@*年?@*([春秋])""".replace("@", space))
private val termSuffix = Regex(
    """[-_:]?\(?(?:20\d{2}年?[春秋](?:季学期|学期|季|期)?|(?:20\d{2}|\d{2})[-/](?:20\d{2}|\d{2})(?:[-/(]|学年第?)[12一二](?:学期)?)\)?$"""
)
private val dashes = Regex("[—–－]")

private fun nfkc(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

private fun semesterLabel(text: String): String {
    val label = nfkc(text).replace(dashes, "-")
    years.find(label)?.destructured?.let { (firstText, secondText, half) ->
        val first = firstText.toInt() % 100 + 2000
        if (secondText.toInt() % 100 == (first + 1) % 100)
            return first.toString() + if (half in "1一") "-1" else "-2"
    }
    val (year, half) = season.find(label)?.destructured ?: return ""
    return if (half == "秋") year + "-1" else (year.toInt() - 1).toString() + "-2"
}

private fun courseKey(text: String): String = nfkc(text).replace(spaces, "")
    .replace("中国近现代史纲要", "中国近代史纲要")
    .replace(dashes, "-").lowercase(Locale.ROOT).replace(termSuffix, "")

internal fun projectLearningTasks(homework: JSONObject, start: LocalDate, courseNames: List<String>): JSONObject {
    val startText = start.toString()
    val rows = JSONArray()
    val current = homework.opt("start") == startText
    val result = JSONObject().put("format", 2).put("connected", true).put("ready", true)
        .put("busy", false).put("synced", if (current) homework.opt("synced") as? Number ?: JSONObject.NULL else JSONObject.NULL)
        .put("start", startText).put("items", rows)
    if (!current) return result

    val term = if (start.monthValue >= 8) start.year.toString() + "-1" else (start.year - 1).toString() + "-2"
    val names = courseNames.mapTo(mutableSetOf(), ::courseKey)
    val source = homework.optJSONArray("items") ?: return result
    for (index in 0 until source.length()) {
        val item = source.optJSONObject(index) ?: continue
        fun text(key: String) = item.opt(key) as? String ?: ""
        val taskTerm = semesterLabel(text("title"))
        val keep = when {
            taskTerm.isNotEmpty() -> taskTerm == term
            text("selectionTerm") == startText -> true
            else -> {
                val labels = listOf(semesterLabel(text("section")), semesterLabel(text("course"))).filter(String::isNotEmpty)
                val key = courseKey(text("course"))
                val itemDay = runCatching { LocalDate.parse(text("starts")) }.getOrNull()
                labels.none { it != term } && (labels.isNotEmpty() || (key.isNotEmpty() && key in names) ||
                    (itemDay != null && CampusClock.week(start, itemDay) != null))
            }
        }
        if (!keep) continue

        rows.put(JSONObject().apply {
            for (key in listOf("course", "title", "due", "deadline", "status")) put(key, text(key))
            put("readAt", item.opt("readAt") as? Number ?: JSONObject.NULL)
            put("action", "task-" + rows.length())
        })
    }
    return result
}
