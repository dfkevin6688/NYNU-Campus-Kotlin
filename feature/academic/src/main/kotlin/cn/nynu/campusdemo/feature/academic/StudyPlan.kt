package cn.nynu.campusdemo.feature.academic

import java.math.BigDecimal
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.PlanCourse

typealias PlanRow = PlanCourse

data class StudyPlan(
    val year: Int,
    val major: String,
    val courses: List<PlanRow>,
    val seniorYear: Int,
    val reference: List<PlanRow>,
    val practiceMissing: Boolean,
    val seniorMissing: Boolean,
    val direction: String? = null,
    val currentTerm: String? = null,
)

private fun parseRow(o: JSONObject): PlanRow = PlanRow(
    term = o.getString("term").also { require(termValid(it)) },
    code = (o.opt("code") as? String).orEmpty().trim(),
    name = (o.opt("name") as? String).orEmpty().trim().ifEmpty { throw IllegalStateException("课程名称缺失") },
    credits = (o.opt("credits") as? String).orEmpty().trim(),
    method = (o.opt("method") as? String).orEmpty().trim(),
    category = (o.opt("category") as? String).orEmpty().trim(),
    hours = (o.opt("hours") as? String).orEmpty().trim(),
)

fun parsePlan(data: JSONObject): StudyPlan {
    val cur = data.getJSONObject("curriculum")
    val year = cur.optInt("year", 0)
    if (year < 2000 || year > 2100) throw IllegalStateException("入学年份异常")
    val major = cur.optString("major").trim()
    val seniorYear = cur.optInt("seniorYear", year)
    require(seniorYear in 2000..2100)
    val arr = cur.optJSONArray("courses") ?: throw IllegalStateException("课程为空")
    val courses = ArrayList<PlanRow>()
    for (i in 0 until arr.length()) courses.add(parseRow(arr.getJSONObject(i)))
    if (courses.isEmpty()) throw IllegalStateException("课程为空")
    val refArr = cur.optJSONArray("reference")
    val reference = ArrayList<PlanRow>()
    if (refArr != null) for (i in 0 until refArr.length()) reference.add(parseRow(refArr.getJSONObject(i)))
    if (reference.isEmpty()) cur.optJSONArray("senior")?.let { senior ->
        for (i in 0 until senior.length()) reference.add(parseRow(senior.getJSONObject(i)))
    }
    val practiceMissing = cur.optString("practiceIssue").trim().isNotEmpty()
    val seniorMissing = cur.optString("seniorIssue").trim().isNotEmpty()
    val direction = normalizePlanDirection(cur.opt("direction") as? String, major)
    val currentTerm = (cur.opt("currentTerm") as? String)?.takeIf {
        termValid(it) && it.take(4).toInt() in 2000..2100
    }
    return StudyPlan(year, major, courses, seniorYear, reference, practiceMissing, seniorMissing, direction, currentTerm)
}

internal fun normalizePlanDirection(raw: String?, major: String): String? {
    val value = raw.orEmpty().trim().replace(Regex("""^\[[^]]+\]\s*"""), "")
    if (value.length !in 1..120 || value.any(Char::isISOControl)) return null
    if (value.matches(Regex("""^(?:--.*|全部(?:方向)?|不限(?:方向)?|请选择.*|无(?:方向)?|未分方向|不分方向|默认|其他|其它)$"""))) {
        return null
    }
    if (value == major || major.contains("（$value）") || major.contains("($value)")) return null
    return value
}

fun termValid(t: String): Boolean =
    Regex("^(\\d{4})-([12])$").matches(t)

fun studyYearOf(term: String, enroll: Int): Int {
    val y = term.substring(0, 4).toIntOrNull() ?: return 0
    return y - enroll + 1
}

fun referenceTerms(plan: StudyPlan): Map<String, List<PlanRow>> {
    val myTerms = plan.courses.map { it.term }.toSet()
    val refByTerm = LinkedHashMap<String, MutableList<PlanRow>>()
    for (r in plan.reference) {
        if (!termValid(r.term)) continue
        val sy = studyYearOf(r.term, plan.seniorYear)
        if (sy <= 0) continue
        val mapped = "${plan.year + sy - 1}-${r.term.substringAfter("-")}"
        if (mapped in myTerms) continue
        refByTerm.getOrPut(mapped) { ArrayList() }.add(r.copy(term = mapped))
    }
    return refByTerm
}

// Some practice rows carry weeks instead of hours. Never present an incomplete sum as a total.
val planNumber = Regex("[0-9]+([.][0-9]+)?")

fun planTermMetrics(rows: List<PlanRow>): List<Pair<String, String>> {
    fun sum(value: (PlanRow) -> String): String? {
        var total = BigDecimal.ZERO
        for (row in rows) {
            val raw = value(row)
            if (!planNumber.matches(raw)) return null
            total += raw.toBigDecimal()
        }
        return total.stripTrailingZeros().toPlainString()
    }
    return buildList {
        sum { it.credits }?.let { add(it to "学分合计") }
        sum { it.hours }?.let { add(it to "学时合计") }
        add(rows.size.toString() to "课程门数")
    }
}
