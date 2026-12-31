package cn.nynu.campusdemo.feature.quiz

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.quiz.core.MAX_FILL_INPUT
import kotlinx.coroutines.launch

@Composable
internal fun QuizSessionScreen(
    session: QuizSessionView,
    onBack: () -> Unit,
    onChoice: (String) -> Unit,
    onBlank: (Int, String) -> Unit,
    onFavorite: () -> Unit,
    onJump: (Int) -> Unit,
    onConfirm: () -> Unit,
    onFinish: () -> Unit,
) {
    val exam = session.mode == QuizMode.Exam
    var answerSheet by rememberSaveable { mutableStateOf(false) }
    var submitDialog by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val pager = key(session.pagerReset) {
        rememberPagerState(initialPage = session.position) { session.total }
    }
    val jumpTo by rememberUpdatedState(onJump)
    // 手势、答题卡和无障碍操作共享同一页码来源，旧的持久化回包不能把手势拉回去。
    LaunchedEffect(pager) {
        var last = session.position
        snapshotFlow { pager.settledPage }.collect { index ->
            if (index != last) {
                last = index
                focus.clearFocus()
                jumpTo(index)
            }
        }
    }
    val position = pager.settledPage
    val ready = position == session.position
    val current = if (ready) session else session.pageAt(position)
    val footer: (@Composable () -> Unit)? = if (exam) {
        {
            Button({ submitDialog = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = ready) {
                Text("交卷")
            }
        }
    } else null
    QuizPage(session.mode.label, onBack, actions = {
        QuizFavorite(current.favorite, onFavorite, enabled = ready)
    }, footer = footer) {
        QuizProgress(current, { answerSheet = true }) { index ->
            scope.launch { pager.animateScrollToPage(index) }
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("quiz-pager"),
            beyondViewportPageCount = 1,
            verticalAlignment = Alignment.Top,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                snapPositionalThreshold = 0.28f,
                snapAnimationSpec = spring(dampingRatio = 0.94f, stiffness = Spring.StiffnessMedium),
            ),
        ) { index ->
            val page = if (index == session.position) session else session.pageAt(index)
            QuizPracticePage(
                page, current = index == position, interactive = ready && index == position,
                onChoice, onBlank, onConfirm, onFinish,
            )
        }
    }
    if (answerSheet) {
        QuizAnswerSheet(position, session.total, session.answeredPositions, onDismiss = { answerSheet = false }) {
            answerSheet = false
            scope.launch { pager.scrollToPage(it) }
        }
    }
    if (submitDialog) {
        val missing = session.total - session.answeredPositions.size
        AlertDialog(
            onDismissRequest = { submitDialog = false },
            title = { Text("确认交卷？") },
            text = {
                Text(if (missing > 0) "还有 $missing 题未作答。交卷后会显示成绩，试卷无法再修改。"
                else "已完成全部题目。交卷后可查看成绩和错题。")
            },
            confirmButton = {
                TextButton({ submitDialog = false; onFinish() }, Modifier.heightIn(min = 48.dp)) { Text("确认交卷") }
            },
            dismissButton = {
                TextButton({ submitDialog = false }, Modifier.heightIn(min = 48.dp)) { Text("继续作答") }
            },
        )
    }
}

@Composable
private fun QuizProgress(page: QuizSessionView, onSheet: () -> Unit, jumpTo: (Int) -> Unit) {
    val position = page.position
    val actions = buildList {
        if (position > 0) add(CustomAccessibilityAction("切到上一题") { jumpTo(position - 1); true })
        if (position + 1 < page.total) add(CustomAccessibilityAction("切到下一题") { jumpTo(position + 1); true })
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "第 ${position + 1} / ${page.total} 题",
                modifier = Modifier.weight(1f).semantics { customActions = actions },
                style = MaterialTheme.typography.titleMedium,
            )
            TextButton(onSheet, modifier = Modifier.heightIn(min = 48.dp)) {
                Mark(QuizSheetIcon, 16.dp)
                Text("答题卡", Modifier.padding(start = 5.dp))
            }
        }
        LinearProgressIndicator(
            progress = { page.answeredPositions.size / page.total.toFloat() },
            modifier = Modifier.fillMaxWidth(),
            drawStopIndicator = {},
        )
    }
}

@Composable
private fun QuizPracticePage(
    page: QuizSessionView,
    current: Boolean,
    interactive: Boolean,
    onChoice: (String) -> Unit,
    onBlank: (Int, String) -> Unit,
    onConfirm: () -> Unit,
    onFinish: () -> Unit,
) {
    val exam = page.mode == QuizMode.Exam
    val prompt = page.prompt
    val feedback = page.feedback?.takeUnless { exam }
    val multiple = prompt.type == QuizType.Multiple
    val fill = prompt.type == QuizType.Fill
    // 输入法必须在下一帧看到完整输入。队列里较早的写盘结果不能覆盖光标处的新文字。
    var localInput by remember(prompt.id, page.inputReset, current) { mutableStateOf<List<String>?>(null) }
    val draft = localInput ?: page.blanks
    val accessibility = if (current) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    Column(
        modifier = accessibility.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 14.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        QuizPromptContent(prompt)
        if (fill) {
            repeat(prompt.blankCount) { index ->
                OutlinedTextField(
                    draft.getOrElse(index) { "" },
                    { text ->
                        if (interactive && feedback == null) {
                            val value = text.take(MAX_FILL_INPUT)
                            localInput = List(prompt.blankCount) { slot ->
                                if (slot == index) value else draft.getOrElse(slot) { "" }
                            }
                            onBlank(index, value)
                        }
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text("第 ${index + 1} 空") },
                    readOnly = !interactive || feedback != null,
                    minLines = 1,
                    maxLines = 3,
                )
            }
        } else {
            if (multiple) QuizSecondary("请选择所有符合题意的选项")
            prompt.options.forEach { option ->
                QuizOptionRow(
                    option,
                    selected = option.key in page.choiceKeys,
                    multiple = multiple,
                    enabled = interactive && feedback == null,
                    correctKeys = feedback?.correctKeys,
                ) { onChoice(option.key) }
            }
        }
        if (feedback != null) {
            QuizFeedbackPanel(feedback)
            if (page.position == page.total - 1) {
                Button(onFinish, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = interactive) {
                    Text("完成练习")
                }
            }
        } else if (!exam && (fill || multiple || page.canConfirmAnswer)) {
            val saved = !fill || draft == page.blanks
            Button(onConfirm, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = interactive && saved && page.canConfirmAnswer) {
                Text("确认答案")
            }
        }
    }
}

@Composable
internal fun QuizQuestionReview(
    prompt: QuizPrompt,
    feedback: QuizFeedback,
    favorite: Boolean,
    onBack: () -> Unit,
    onFavorite: () -> Unit,
) {
    QuizPage("题目详情", onBack, actions = { QuizFavorite(favorite, onFavorite) }) {
        QuizItems {
            item {
                QuizPanel {
                    QuizPromptContent(prompt)
                    prompt.options.forEach { QuizOptionRow(it, selected = false, multiple = false, enabled = false) {} }
                }
            }
            item { QuizFeedbackPanel(feedback) }
        }
    }
}

@Composable
private fun QuizPromptContent(prompt: QuizPrompt) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuizTag(prompt.type.label)
        if (prompt.chapter.isNotBlank()) QuizSecondary(prompt.chapter)
    }
    Text(
        prompt.stem, style = MaterialTheme.typography.titleLarge.copy(
            fontSize = 20.sp, lineHeight = 30.sp, lineBreak = LineBreak.Heading,
        ),
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun QuizOptionRow(
    option: QuizOption,
    selected: Boolean,
    multiple: Boolean,
    enabled: Boolean,
    correctKeys: Set<String>? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = when {
        !enabled -> Modifier
        multiple -> Modifier.toggleable(selected, role = Role.Checkbox) { onClick() }
        else -> Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
    }
    val correct = correctKeys?.contains(option.key) == true
    val wrong = correctKeys != null && selected && !correct
    val accent = when {
        correct -> quizSuccessColor()
        wrong -> colors.error
        selected -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val marked = correct || wrong || selected
    val description = when {
        wrong -> "已选，回答错误"
        correct && selected -> "已选，正确选项"
        correct -> "正确选项，未选"
        else -> null
    }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = if (marked) accent.copy(alpha = 0.10f) else colors.surface,
        contentColor = if (marked) accent else colors.onSurface,
        border = BorderStroke(1.dp, if (marked) accent else colors.outlineVariant),
    ) {
        Row(
            Modifier.then(interaction).semantics {
                if (description != null) stateDescription = description
            }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(option.key, color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(option.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (marked) Mark(if (wrong) Glyph.close else Glyph.check, 19.dp, accent)
        }
    }
}

@Composable
private fun quizSuccessColor(): Color = if (MaterialTheme.colorScheme.background.luminance() < 0.45f) {
    Color(0xFF81E1BA)
} else Color(0xFF107353)

@Composable
private fun QuizFavorite(checked: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    IconToggleButton(
        checked, { onClick() },
        Modifier.size(48.dp).semantics { contentDescription = if (checked) "取消收藏" else "收藏本题" },
        enabled = enabled,
    ) {
        if (checked) {
            val tint = MaterialTheme.colorScheme.primary
            Canvas(Modifier.size(22.dp)) {
                val p = Path().apply {
                    moveTo(size.width * .24f, size.height * .1f)
                    lineTo(size.width * .76f, size.height * .1f)
                    lineTo(size.width * .76f, size.height * .88f)
                    lineTo(size.width * .50f, size.height * .68f)
                    lineTo(size.width * .24f, size.height * .88f)
                    close()
                }
                drawPath(p, tint)
            }
        } else Mark(QuizBookmarkIcon, 22.dp, MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun QuizFeedbackPanel(feedback: QuizFeedback) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        feedback.correct?.let { correct ->
            Text(
                if (correct) "回答正确" else "回答错误",
                color = if (correct) quizSuccessColor() else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (feedback.correct == null) "参考答案" else "正确答案", style = MaterialTheme.typography.bodyLarge)
            Text(feedback.answer, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        }
        feedback.explanation?.takeIf(String::isNotBlank)?.let {
            QuizSectionTitle("解析")
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
