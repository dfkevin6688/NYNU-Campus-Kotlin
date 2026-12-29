package cn.nynu.campusdemo.feature.academic

import cn.nynu.campusdemo.designsystem.CampusDisclosureMark
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import org.json.JSONObject
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.home.Scene

internal data class PlanRow(
    val term: String,
    val code: String,
    val name: String,
    val credits: String,
    val method: String,
    val category: String,
    val hours: String,
)

internal data class StudyPlan(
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

internal fun parsePlan(data: JSONObject): StudyPlan {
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

private fun termValid(t: String): Boolean =
    Regex("^(\\d{4})-([12])$").matches(t)

private fun termIndex(t: String): Int {
    val m = Regex("^(\\d{4})-([12])$").find(t) ?: return Int.MAX_VALUE
    val y = m.groupValues[1].toInt()
    val h = m.groupValues[2].toInt()
    return y * 2 + (h - 1)
}

private fun studyYearOf(term: String, enroll: Int): Int {
    val y = term.substring(0, 4).toIntOrNull() ?: return 0
    return y - enroll + 1
}

internal fun referenceTerms(plan: StudyPlan): Map<String, List<PlanRow>> {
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

internal fun LazyListScope.planItems(
    plan: StudyPlan?,
    busy: Boolean,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
) {
    item(key = "plan-cover") {
        if (plan == null) {
            AcademicCover(Scene.Lake, "我的专业", "教务系统", Glyph.book)
        } else {
            AcademicCover(
                Scene.Lake,
                plan.major.ifEmpty { "未标注专业" },
                listOfNotNull("${plan.year}级", plan.direction).joinToString(" · "),
                Glyph.book,
                eyebrow = "我的专业",
            )
        }
    }
    if (plan == null) {
        if (!busy) item(key = "plan-empty") {
            AcademicEmpty(Glyph.book, "暂无培养方案", "点「同步」从教务系统读取培养方案。")
        }
        return
    }
    if (plan.practiceMissing) item(key = "plan-practice-issue") {
        PlanWarning("实践环节信息缺失，以下仅统计已读取的课程。")
    }
    val own = plan.courses.filter { termValid(it.term) }.groupBy { it.term }
    planTerms(own, plan.year, false, expanded, onToggle, currentTerm = plan.currentTerm)
    val reference = referenceTerms(plan)
    if (reference.isNotEmpty() || plan.seniorMissing) {
        val key = "plan-reference"
        val open = key in expanded
        item(key = key) {
            Box(academicListMotion()) {
                PlanReferenceHeading(
                    subtitle = if (reference.isNotEmpty()) "${plan.seniorYear}级 · ${reference.size} 个学期"
                    else "教务暂未提供参考课程",
                    expanded = open,
                ) { onToggle(key) }
            }
        }
        if (open) {
            planTerms(reference, plan.year, true, expanded, onToggle)
            if (plan.seniorMissing) item(key = "plan-senior-issue") {
                Box(academicListMotion().padding(start = 12.dp)) { PlanWarning("高年级课程信息缺失") }
            }
        }
    }
}

@Composable
private fun PlanReferenceHeading(subtitle: String, expanded: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
        .clickable(
            onClickLabel = if (expanded) "收起往届参考" else "展开往届参考",
            role = Role.Button,
            onClick = onClick,
        )
    AcademicPanel(modifier = interaction) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).background(colors.surfaceVariant, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Mark(Glyph.clock, 19.dp, colors.onSurfaceVariant) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("往届同专业参考", color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = academicMuted(), style = MaterialTheme.typography.bodySmall)
            }
            CampusDisclosureMark(expanded, 18.dp)
        }
    }
}

@Composable
private fun PlanWarning(message: String) {
    Text(
        message, Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onErrorContainer,
    )
}

private fun LazyListScope.planTerms(
    terms: Map<String, List<PlanRow>>,
    enroll: Int,
    reference: Boolean,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
    currentTerm: String? = null,
) {
    val indent = if (reference) 12.dp else 0.dp
    for ((term, rows) in terms.entries.sortedBy { termIndex(it.key) }) {
        val key = if (reference) "ref-$term" else "plan-$term"
        val open = key in expanded
        item(key = key) {
            val year = studyYearOf(term, enroll)
            val half = if (term.endsWith("-1")) "上" else "下"
            val yearLabel = when (year) {
                1 -> "一"
                2 -> "二"
                3 -> "三"
                4 -> "四"
                5 -> "五"
                6 -> "六"
                else -> year.toString()
            }
            val prefix = if (reference) "参考 · " else ""
            val title = if (year > 0) "大$yearLabel$half" else
                "${term.substringBefore('-')} 学年 · ${half}学期"
            Box(academicListMotion().padding(start = indent)) {
                AcademicTermSummary(
                    title = "$prefix$title",
                    metrics = remember(rows) { planTermMetrics(rows) },
                    expanded = open,
                    badge = "当前学期".takeIf { !reference && term == currentTerm },
                ) { onToggle(key) }
            }
        }
        if (open) {
            items(rows.size, key = { index -> "$key-course-$index" }) { index ->
                Box(academicListMotion().padding(start = indent)) { PlanCourse(rows[index]) }
            }
        }
    }
}

// Some practice rows carry weeks instead of hours. Never present an incomplete sum as a total.
private val planNumber = Regex("[0-9]+([.][0-9]+)?")

internal fun planTermMetrics(rows: List<PlanRow>): List<Pair<String, String>> {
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

@Composable
private fun PlanCourse(row: PlanRow) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(17.dp))
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val badge = row.credits.isNotEmpty() && row.credits.length <= 5
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                row.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold, color = colors.onSurface,
            )
            if (badge) Text(
                "${row.credits} 学分",
                Modifier.background(academicTint(.08f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                color = colors.primary, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val meta = buildList {
            if (!badge && row.credits.isNotEmpty()) add("${row.credits} 学分")
            if (row.category.isNotEmpty()) add(row.category)
            if (row.method.isNotEmpty()) add(row.method)
            if (row.hours.isNotEmpty()) add(if (planNumber.matches(row.hours)) "${row.hours} 学时" else row.hours)
            if (row.code.isNotEmpty()) add(row.code)
        }
        if (meta.isNotEmpty()) Text(
            meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = academicMuted(),
        )
    }
}
