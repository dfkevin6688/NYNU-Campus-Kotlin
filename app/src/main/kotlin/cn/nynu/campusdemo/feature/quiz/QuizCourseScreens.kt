package cn.nynu.campusdemo.feature.quiz

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun QuizCourseLibrary(
    courses: List<QuizCourse>,
    onBack: () -> Unit,
    previewNote: String? = null,
    onCourse: (QuizCourse) -> Unit,
) {
    QuizPage("思政刷题", onBack) {
        QuizItems {
            item {
                val cover = quizCoverColors()
                Surface(shape = RoundedCornerShape(24.dp), color = cover.container, contentColor = cover.title) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 13.dp, bottom = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("思政课程题库", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            val total = NumberFormat.getIntegerInstance(Locale.CHINA).format(courses.sumOf { it.total })
                            Text("${courses.size} 门课程  ·  $total 题", color = cover.detail, style = MaterialTheme.typography.bodyMedium)
                            previewNote?.let { Text(it, color = cover.detail, style = MaterialTheme.typography.bodySmall) }
                        }
                        QuizPaperArt(Modifier.size(76.dp, 70.dp))
                    }
                }
            }
            items(courses, key = { it.id }) { course ->
                QuizCourseRow(course) { onCourse(course) }
            }
        }
    }
}

@Composable
private fun QuizCourseRow(course: QuizCourse, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(Modifier.size(42.dp), shape = RoundedCornerShape(13.dp), color = course.tone) {
                Box(contentAlignment = Alignment.Center) {
                    Mark(Glyph.book, color = Color.White)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(course.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                QuizSecondary("已练 ${course.completed} / ${course.total} 题")
                LinearProgressIndicator(
                    progress = { course.completed.toFloat() / course.total.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = colors.primary,
                    trackColor = colors.surfaceVariant,
                    drawStopIndicator = {},
                )
            }
            Mark(Glyph.arrow, 18.dp, colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun QuizCourseOverview(
    course: QuizCourse,
    filters: Set<QuizType>,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onStart: (QuizMode) -> Unit,
    onResume: () -> Unit,
    onWrong: () -> Unit,
    onFavorites: () -> Unit,
) {
    QuizPage(course.title, onBack) {
        QuizItems {
            item { QuizCourseCover(course, onResume) { onStart(QuizMode.Sequence) } }
            item {
                Surface(
                    onClick = onSearch,
                    shape = RoundedCornerShape(15.dp),
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Mark(QuizSearchIcon, 20.dp)
                        Text("搜索题干或选项", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    QuizSectionTitle("开始练习")
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        QuizTypeButton(course, filters, onSettings)
                    }
                }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                    Column {
                        QuizMode.entries.forEachIndexed { index, mode ->
                            if (index != 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            val icon = when (mode) {
                                QuizMode.Sequence -> Glyph.book
                                QuizMode.Random -> QuizShuffleIcon
                                QuizMode.Exam -> Glyph.tasks
                            }
                            Row(
                                Modifier.fillMaxWidth().clickable { onStart(mode) }
                                    .heightIn(min = 62.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Mark(icon, 21.dp, MaterialTheme.colorScheme.primary)
                                Text(mode.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                Mark(Glyph.arrow, 17.dp, MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item { QuizSectionTitle("我的复习") }
            item {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                        QuizReviewAction("错题本", course.wrongCount, Glyph.edit, Modifier.weight(1f), onWrong)
                        VerticalDivider(Modifier.fillMaxHeight().padding(vertical = 16.dp))
                        QuizReviewAction("收藏题", course.favoriteCount, QuizBookmarkIcon, Modifier.weight(1f), onFavorites)
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuizTypeButton(course: QuizCourse, filters: Set<QuizType>, onSettings: () -> Unit) {
    val types = if (filters.size == course.counts.count { it.value > 0 }) "全部题型"
    else QuizType.entries.filter { it in filters }.joinToString("、") { it.label }
    TextButton(onSettings, Modifier.semantics { contentDescription = "题型设置，$types" }) {
        Text(types, Modifier.weight(1f, fill = false))
        Mark(Glyph.chevronDown, 16.dp)
    }
}

@Composable
private fun QuizReviewAction(title: String, count: Int, icon: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.clickable(onClick = onClick).heightIn(min = 80.dp).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Mark(icon, 22.dp, MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 10.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            QuizSecondary("$count 题")
        }
    }
}

@Composable
private fun QuizCourseCover(course: QuizCourse, onResume: () -> Unit, onStart: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val resume = course.resumeLabel
    Surface(shape = RoundedCornerShape(20.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(resume ?: "练习进度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("已练 ${course.completed} / ${course.total} 题", style = MaterialTheme.typography.bodyMedium)
                Button(if (resume == null) onStart else onResume, Modifier.heightIn(min = 48.dp)) {
                    Text(if (resume == null) "开始顺序练习" else "继续练习")
                    Mark(Glyph.arrow, 16.dp, colors.onPrimary)
                }
            }
            QuizPaperArt(Modifier.size(102.dp, 96.dp))
        }
    }
}

@Composable
internal fun QuizEntry(title: String, detail: String, icon: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(Modifier.size(40.dp), shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                Box(contentAlignment = Alignment.Center) { Mark(icon, 19.dp, colors.onPrimaryContainer) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                QuizSecondary(detail)
            }
            Mark(Glyph.arrow, 17.dp, colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun QuizTag(label: String) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(8.dp), color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium)
    }
}
