package cn.nynu.campusdemo.feature.academic

import cn.nynu.campusdemo.designsystem.CampusDisclosureMark
import cn.nynu.campusdemo.designsystem.campusDisclosureTween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.feature.home.Scene

private fun average(rows: List<GradeRow>, points: Boolean) =
    gradeMean(rows, points)?.let { String.format(java.util.Locale.ROOT, "%.2f", it) }.orEmpty()

internal fun LazyListScope.gradeItems(
    rows: List<GradeRow>,
    current: String,
    history: Boolean,
    expandedTerms: List<String>,
    onTermClick: (String) -> Unit,
    placeTermRows: Boolean,
    beforeDetailToggle: () -> Unit,
) {
    val cur = current.trim()
    val filtered = rows.filter { r ->
        if (!history) {
            r.term == cur
        } else {
            cur.isEmpty() || r.term < cur
        }
    }
    val grouped = filtered.groupBy { it.term }.toSortedMap(reverseOrder())
    item(key = "grade-cover") {
        val label = if (history) "历史成绩" else "本学期成绩"
        val subtitle = when {
            history -> "${grouped.size} 个学期"
            cur.isNotEmpty() -> gradeTermLabel(cur)
            else -> "当前学期"
        }
        AcademicCover(Scene.Library, label, subtitle, Glyph.chart)
    }
    if (grouped.isEmpty()) {
        item(key = "grade-empty") {
            AcademicEmpty(Glyph.book, if (history) "暂无历史成绩" else "本学期暂无成绩")
        }
        return
    }
    grouped.forEach { (term, list) ->
        val expanded = !history || term in expandedTerms
        item(key = "head-$term") {
            Box(academicListMotion(placeRows = history && placeTermRows)) {
                GradeSummary(term, list, showTerm = history, expanded = expanded) { onTermClick(term) }
            }
        }
        if (expanded) {
            items(list.size, key = { index -> "grade-$term-$index" }) { index ->
                Box(academicListMotion(placeRows = history && placeTermRows)) {
                    GradeItem(list[index], beforeDetailToggle)
                }
            }
        }
    }
}

private fun gradeTermLabel(term: String): String =
    "${term.substringBefore('-')} 学年 · 第 ${term.substringAfter('-')} 学期"

@Composable
private fun GradeSummary(
    term: String,
    rows: List<GradeRow>,
    showTerm: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val metrics = buildList {
        average(rows, false).takeIf { it.isNotEmpty() }?.let { add(it to "加权均分") }
        average(rows, true).takeIf { it.isNotEmpty() }?.let { add(it to "平均绩点") }
        add(rows.size.toString() to "课程门数")
    }
    AcademicTermSummary(
        if (showTerm) gradeTermLabel(term) else "成绩概览",
        metrics,
        expanded.takeIf { showTerm },
        onClick = onClick,
    )
}

@Composable
private fun GradeItem(row: GradeRow, beforeToggle: () -> Unit) {
    var expanded by rememberSaveable(row) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(onClickLabel = if (expanded) "收起课程详情" else "查看课程详情") {
                beforeToggle()
                expanded = !expanded
            }
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.name, color = colors.onSurface, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (row.credits.isNotEmpty()) GradeMeta("学分 ${row.credits}")
                    if (row.points.isNotEmpty()) GradeMeta("绩点 ${row.points}")
                }
            }
            val compactScore = row.grade.length <= 5
            if (compactScore) {
                Text(
                    row.grade.ifEmpty { "—" },
                    Modifier.widthIn(min = 52.dp).background(academicTint(.08f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 7.dp, vertical = 7.dp),
                    textAlign = TextAlign.Center,
                    color = colors.primary,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            CampusDisclosureMark(expanded, 17.dp)
        }
        if (row.grade.length > 5) Text("成绩 ${row.grade}", color = colors.primary,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(campusDisclosureTween(), expandFrom = Alignment.Top) + fadeIn(campusDisclosureTween()),
            exit = shrinkVertically(campusDisclosureTween(), shrinkTowards = Alignment.Top) + fadeOut(campusDisclosureTween()),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = colors.onSurface.copy(alpha = .09f))
                listOf(
                    "代码" to row.code, "学分" to row.credits, "获得" to row.earned,
                    "绩点" to row.points, "学分绩点" to row.creditPoints, "方式" to row.method,
                    "选课" to row.enrollment, "类别" to row.category, "备注" to row.notes,
                ).forEach { (label, value) ->
                    if (value.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(label, Modifier.weight(.29f), style = MaterialTheme.typography.bodySmall,
                                color = academicMuted())
                            Text(value, Modifier.weight(.71f), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GradeMeta(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = academicMuted())
}
