package cn.nynu.campusdemo.feature.quiz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun QuizTypeSettings(
    course: QuizCourse,
    selected: Set<QuizType>,
    onBack: () -> Unit,
    onToggle: (QuizType) -> Unit,
    onApply: () -> Unit,
) {
    QuizPage("题型设置", onBack, footer = {
        Button(
            onApply,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = selected.isNotEmpty(),
        ) { Text("保存设置") }
    }) {
        QuizItems {
            item {
                QuizPanel {
                    QuizSectionTitle(course.title)
                    QuizSecondary("适用于本课程的搜题和新开的练习、考试。续做仍按原题型进行。")
                }
            }
            item {
                QuizPanel {
                    QuizType.entries.forEach { type ->
                        val count = course.counts[type] ?: 0
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
                                value = type in selected,
                                enabled = count > 0,
                                role = Role.Checkbox,
                                onValueChange = { onToggle(type) },
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = type in selected, onCheckedChange = null, enabled = count > 0)
                            Text(type.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            QuizSecondary("${count} 题")
                        }
                    }
                    if (selected.isEmpty()) {
                        Text("请至少选择一种题型", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuizExamSetup(
    course: QuizCourse,
    filters: Set<QuizType>,
    available: Int,
    countText: String,
    onCount: (String) -> Unit,
    onBack: () -> Unit,
    onStart: (Int) -> Unit,
) {
    val count = countText.toIntOrNull()
    val valid = count != null && count in 1..available
    QuizPage("模拟考试", onBack, footer = {
        Button(
            { count?.let(onStart) },
            enabled = valid,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("开始考试") }
    }) {
        QuizItems {
            item {
                QuizPanel {
                    QuizSectionTitle(course.title)
                    QuizSecondary(QuizType.entries.filter { it in filters }.joinToString("、") { it.label })
                    Text("交卷后查看得分和答案，答错的题目会进入错题本。", style = MaterialTheme.typography.bodyMedium)
                }
            }
            item {
                QuizPanel {
                    QuizSectionTitle("试卷题量")
                    QuizSecondary("当前可抽取 $available 题")
                    val presets = listOf(10, 20, 50).filter { it <= available }
                    if (presets.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            presets.forEach { preset ->
                                FilterChip(
                                    selected = count == preset,
                                    onClick = { onCount(preset.toString()) },
                                    label = { Text("$preset 题") },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        countText, onCount, Modifier.fillMaxWidth(),
                        label = { Text("题目数量") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        isError = countText.isNotBlank() && !valid,
                        supportingText = if (countText.isNotBlank() && !valid && available > 0) {
                            { Text("请输入 1 至 $available 的整数") }
                        } else null,
                    )
                }
            }
        }
    }
}
