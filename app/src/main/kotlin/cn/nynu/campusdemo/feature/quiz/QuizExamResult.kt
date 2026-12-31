package cn.nynu.campusdemo.feature.quiz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun QuizAnswerSheet(
    position: Int,
    total: Int,
    answered: Set<Int>,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("答题卡") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已答 ${answered.size} 题 · 未答 ${total - answered.size} 题")
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(48.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items((0 until total).toList(), key = { it }) { index ->
                        val label = when {
                            index == position -> "当前题"
                            index in answered -> "已答"
                            else -> "未答"
                        }
                        val container = when {
                            index == position -> colors.primary
                            index in answered -> colors.primaryContainer
                            else -> colors.surfaceVariant
                        }
                        val content = when {
                            index == position -> colors.onPrimary
                            index in answered -> colors.onPrimaryContainer
                            else -> colors.onSurfaceVariant
                        }
                        Surface(
                            onClick = { onJump(index) },
                            modifier = Modifier.heightIn(min = 48.dp).semantics {
                                contentDescription = "第 ${index + 1} 题，$label"
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = container,
                            contentColor = content,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text((index + 1).toString(), fontWeight = if (index == position) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text("关闭") }
        },
    )
}

@Composable
internal fun QuizExamResult(
    courseTitle: String,
    result: QuizResultView,
    wrongAnswers: List<QuizListItem>,
    onBack: () -> Unit,
    onReview: () -> Unit,
    onOpenQuestion: (QuizPrompt) -> Unit,
) {
    QuizPage("考试成绩", onBack, footer = {
        Button(onBack, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("返回课程")
        }
    }) {
        QuizItems {
            item {
                val cover = quizCoverColors()
                Surface(shape = RoundedCornerShape(24.dp), color = cover.container, contentColor = cover.title) {
                    Column(
                        Modifier.fillMaxWidth().padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(courseTitle, color = cover.detail, style = MaterialTheme.typography.titleMedium)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(result.score.toString(), style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold)
                            Text(" / 100 分", Modifier.padding(bottom = 8.dp), color = cover.detail)
                        }
                        Text("共 ${result.total} 题", color = cover.detail)
                    }
                }
            }
            item {
                QuizPanel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        QuizScoreStat("答对", result.correct)
                        QuizScoreStat("答错", result.wrong)
                        QuizScoreStat("未答", result.unanswered)
                    }
                }
            }
            if (wrongAnswers.isNotEmpty()) {
                item { QuizEntry("打开错题本", "本次 ${result.wrong} 道答错题目已记录", cn.nynu.campusdemo.Glyph.edit, onReview) }
                item { QuizSectionTitle("本次错题") }
                items(wrongAnswers.size, key = { wrongAnswers[it].prompt.id }) { index ->
                    val prompt = wrongAnswers[index].prompt
                    QuizEntry(prompt.stem, prompt.type.label, cn.nynu.campusdemo.Glyph.book) { onOpenQuestion(prompt) }
                }
            }
        }
    }
}

@Composable
private fun QuizScoreStat(label: String, value: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(value.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        QuizSecondary(label)
    }
}
