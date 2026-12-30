package cn.nynu.campusdemo.feature.academic

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class GradeRow(
    val term: String,
    val code: String,
    val name: String,
    val grade: String,
    val credits: String,
    val earned: String,
    val points: String,
    val creditPoints: String,
    val method: String,
    val enrollment: String,
    val category: String,
    val notes: String,
)

private fun JSONObject.str(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return (get(key) as String).trim()
}

private val reportCourseLabel = Regex("""^[\[［]([A-Za-z0-9]+)[\]］]\s*(.+)$""")

fun parseGrades(data: JSONObject): List<GradeRow> {
    val arr = data.optJSONArray("grades") ?: throw IllegalStateException("成绩数据缺失")
    if (arr.length() == 0) throw IllegalStateException("成绩为空")
    val out = ArrayList<GradeRow>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: throw IllegalStateException("成绩项异常")
        val term = o.str("term")
        if (!term.matches(Regex("20[0-9]{2}-[12]"))) throw IllegalStateException("学期缺失")
        val label = if (o.has("course")) {
            reportCourseLabel.matchEntire(o.str("course"))
                ?: throw IllegalStateException("教务课程缺少代码或名称")
        } else null
        val code = label?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: o.str("code")
        val name = label?.groupValues?.get(2)?.trim() ?: o.str("name")
        if (name.isEmpty()) throw IllegalStateException("课程名缺失")
        out.add(
            GradeRow(
                term = term,
                code = code,
                name = name,
                grade = o.str("grade"),
                credits = o.str("credits"),
                earned = o.str("earned"),
                points = o.str("points"),
                creditPoints = o.str("creditPoints"),
                method = o.str("method"),
                enrollment = o.str("enrollment"),
                category = o.str("category"),
                notes = o.str("notes"),
            )
        )
    }
    return out
}

fun encodeGrades(rows: List<GradeRow>): JSONArray = JSONArray().apply {
    for (row in rows) {
        put(JSONObject().put("term", row.term).put("code", row.code).put("name", row.name)
            .put("grade", row.grade).put("credits", row.credits).put("earned", row.earned)
            .put("points", row.points).put("creditPoints", row.creditPoints).put("method", row.method)
            .put("enrollment", row.enrollment).put("category", row.category).put("notes", row.notes))
    }
}

fun gradeMean(rows: List<GradeRow>, points: Boolean): Double? {
    var sum = 0.0
    var weights = 0.0
    for (row in rows) {
        val value = (if (points) row.points else row.grade).toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
        val weight = row.credits.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 1.0
        sum += value * weight
        weights += weight
    }
    return if (weights > 0) sum / weights else null
}
