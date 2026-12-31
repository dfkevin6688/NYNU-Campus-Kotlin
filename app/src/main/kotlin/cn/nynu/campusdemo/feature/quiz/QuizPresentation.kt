package cn.nynu.campusdemo.feature.quiz

import androidx.compose.ui.graphics.Color

internal enum class QuizType(val label: String) {
    Single("单选题"), Multiple("多选题"), Judgment("判断题"), Fill("填空题"),
}

internal enum class QuizMode(val label: String) {
    Sequence("顺序刷题"), Random("随机刷题"), Exam("模拟考试"),
}

internal data class QuizCourse(
    val id: String,
    val title: String,
    val shortName: String,
    val counts: Map<QuizType, Int>,
    val tone: Color,
    val completed: Int = 0,
    val wrongCount: Int = 0,
    val favoriteCount: Int = 0,
    val resumeLabel: String? = null,
) {
    val total: Int get() = counts.values.sum()
}

internal data class QuizOption(val key: String, val text: String)

/** The exam screen receives prompts and answers entered by the learner, never an answer key. */
internal data class QuizPrompt(
    val id: String,
    val type: QuizType,
    val chapter: String,
    val stem: String,
    val options: List<QuizOption> = emptyList(),
    val blankCount: Int = 1,
)

internal data class QuizFeedback(
    val correct: Boolean?,
    val answer: String,
    val explanation: String? = null,
    val correctKeys: Set<String> = emptySet(),
)

internal data class QuizSessionView(
    val mode: QuizMode,
    val prompt: QuizPrompt,
    val position: Int,
    val total: Int,
    val answeredPositions: Set<Int>,
    val choiceKeys: Set<String>,
    val blanks: List<String>,
    val favorite: Boolean,
    val canConfirmAnswer: Boolean,
    val feedback: QuizFeedback?,
    val pageAt: (Int) -> QuizSessionView,
    val pagerReset: Int = 0,
    val inputReset: Int = 0,
)

internal data class QuizResultView(
    val total: Int,
    val correct: Int,
    val wrong: Int,
    val unanswered: Int,
    val score: Int,
)

internal data class QuizListItem(
    val prompt: QuizPrompt,
    val match: List<IntRange> = emptyList(),
    val wrongAttempts: Int? = null,
    val answerPreview: String? = null,
    val matchedOptions: List<QuizOption> = emptyList(),
)
