package cn.nynu.campusdemo.feature.quiz

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

@Composable
internal fun QuizSearchPage(
    course: QuizCourse,
    filters: Set<QuizType>,
    query: String,
    matches: List<QuizListItem>,
    totalMatches: Int,
    searching: Boolean,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
    onOpen: (QuizPrompt) -> Unit,
    onSettings: () -> Unit,
) {
    QuizPage("搜题", onBack, actions = { QuizSecondary(course.shortName) }) {
        val focus = LocalFocusManager.current
        OutlinedTextField(
            query, onQuery,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            placeholder = { Text("输入题干或选项关键词") },
            leadingIcon = { Mark(QuizSearchIcon) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(
                        { onQuery("") },
                        Modifier.semantics { contentDescription = "清空关键词" },
                    ) { Mark(Glyph.close) }
                }
            } else null,
            shape = RoundedCornerShape(16.dp),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            val summary = when {
                query.isBlank() -> "当前课程"
                searching -> "正在搜索…"
                else -> "找到 $totalMatches 道题"
            }
            Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.weight(1.5f), horizontalArrangement = Arrangement.End) {
                QuizTypeButton(course, filters) {
                    focus.clearFocus()
                    onSettings()
                }
            }
        }
        QuizItems(scrollKey = query) {
            when {
                query.isBlank() -> item { QuizEmpty("按题干或选项查找", "可以输入几个字或用空格分隔多个关键词。") }
                searching -> Unit
                matches.isEmpty() -> item { QuizEmpty("没有匹配的题目", "试试缩短关键词，或换一段题干或选项。") }
                else -> {
                    items(matches, key = { it.prompt.id }) { match ->
                        QuizQuestionRow(match, query = query) {
                            focus.clearFocus()
                            onOpen(match.prompt)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuizReviewList(
    title: String,
    emptyMessage: String,
    questions: List<QuizListItem>,
    onBack: () -> Unit,
    onOpen: (QuizPrompt) -> Unit,
    onRemove: ((QuizPrompt) -> Unit)? = null,
) {
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    QuizPage(title, onBack) {
        QuizItems {
            if (questions.isEmpty()) item { QuizEmpty("暂无$title", emptyMessage) }
            else {
                item { QuizSecondary("共 " + questions.size + " 道题") }
                items(questions, key = { it.prompt.id }) { entry ->
                    val remove: (() -> Unit)? = if (onRemove != null) ({ removeId = entry.prompt.id }) else null
                    QuizQuestionRow(entry, onRemove = remove) { onOpen(entry.prompt) }
                }
            }
        }
    }
    val pending = questions.firstOrNull { it.prompt.id == removeId }
    if (pending != null && onRemove != null) {
        AlertDialog(
            onDismissRequest = { removeId = null },
            title = { Text("移出错题本？") },
            text = { Text("以后再次答错时，这道题会重新加入。") },
            confirmButton = {
                TextButton({
                    removeId = null
                    onRemove(pending.prompt)
                }, Modifier.heightIn(min = 48.dp)) { Text("确认移出") }
            },
            dismissButton = {
                TextButton({ removeId = null }, Modifier.heightIn(min = 48.dp)) { Text("取消") }
            },
        )
    }
}

@Composable
private fun QuizQuestionRow(
    entry: QuizListItem,
    onRemove: (() -> Unit)? = null,
    query: String? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val prompt = entry.prompt
    val highlight = SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer, fontWeight = FontWeight.Bold)
    val firstMatch = entry.match.firstOrNull()?.first?.coerceIn(0, prompt.stem.length) ?: 0
    val previewOffset = if (entry.answerPreview != null && firstMatch > 30) firstMatch - 12 else 0
    val previewStart = if (prompt.stem.getOrNull(previewOffset)?.isLowSurrogate() == true) previewOffset - 1 else previewOffset
    val prefix = if (previewStart > 0) "…" else ""
    val stem = buildAnnotatedString {
        append(prefix)
        append(prompt.stem.substring(previewStart))
        entry.match.forEach { range ->
            val start = range.first.coerceIn(previewStart, prompt.stem.length)
            val end = (range.last + 1).coerceIn(start, prompt.stem.length)
            if (start < end) addStyle(
                highlight,
                start - previewStart + prefix.length, end - previewStart + prefix.length,
            )
        }
    }
    val search = query != null
    Surface(
        shape = RoundedCornerShape(if (search) 0.dp else 16.dp),
        color = if (search) Color.Transparent else colors.surface,
        border = if (search) null else BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(onClick = onClick).heightIn(min = 80.dp)
                    .padding(horizontal = if (search) 0.dp else 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuizSecondary(buildList {
                        add(prompt.type.label)
                        if (prompt.chapter.isNotBlank()) add(prompt.chapter)
                        entry.wrongAttempts?.let { add("答错 $it 次") }
                    }.joinToString("  ·  "))
                    Text(stem, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (entry.matchedOptions.isNotEmpty()) {
                        val options = entry.matchedOptions.first().let { it.key + ". " + it.text }
                        Text(
                            highlightQuizMatch("匹配选项  ", options, query, highlight),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    entry.answerPreview?.takeIf(String::isNotBlank)?.let { answer ->
                        Text(
                            highlightQuizMatch("答案  ", answer, query, highlight),
                            color = colors.primary,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (!search && onRemove == null) Mark(Glyph.arrow, 17.dp, colors.onSurfaceVariant)
            }
            if (onRemove != null) {
                TextButton(onRemove, Modifier.padding(end = 6.dp).heightIn(min = 48.dp)) { Text("移出") }
            }
        }
    }
}

private fun highlightQuizMatch(prefix: String, text: String, query: String?, highlight: SpanStyle) = buildAnnotatedString {
    append(prefix)
    append(text)
    query.orEmpty().split(' ', '　').filter(String::isNotBlank).distinct().forEach { word ->
        var index = text.indexOf(word, ignoreCase = true)
        while (index >= 0) {
            addStyle(highlight, prefix.length + index, prefix.length + index + word.length)
            index = text.indexOf(word, index + word.length, ignoreCase = true)
        }
    }
}
