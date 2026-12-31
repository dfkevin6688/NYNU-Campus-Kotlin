package cn.nynu.campusdemo.feature.quiz.core

/** 题型与练习模式。枚举名会写入持久化状态，改名需兼容旧数据。 */
enum class QuizType { Single, Multiple, Judgment, Fill }

enum class QuizMode { Sequence, Random, Exam }

data class QuizOption(val key: String, val text: String)

/**
 * 一道题的生产模型。业务键为 [key] = "courseId/sourceId"；同一题干可以因题型不同而各自存在。
 * 选择题的正确答案是 [answerKeys]（多选按集合完全匹配）；填空题 [blanks] 为逐空的可接受答案列表，
 * [rawAnswer] 始终保留源题库原文。
 */
data class QuizQuestion(
    val courseId: String,
    val sourceId: String,
    val type: QuizType,
    val chapter: String,
    val numberInType: Int,
    val stem: String,
    val options: List<QuizOption>,
    val answerKeys: Set<String>,
    val blanks: List<List<String>>,
    val rawAnswer: String,
    val explanation: String,
    val note: String,
) {
    val key: String get() = "$courseId/$sourceId"
    val blankCount: Int get() = if (type == QuizType.Fill) blanks.size else 0
}

data class QuizCourseInfo(
    val id: String,
    val title: String,
    val shortName: String,
    val order: Int,
    val counts: Map<QuizType, Int>,
    /** 题包内容的 SHA-256（小写十六进制），即每本书的版本；空表示来源未提供版本摘要。 */
    val packSha256: String = "",
    /** 题包原文（identity JSON）字节数；0 表示未知。 */
    val bytes: Long = 0L,
) {
    val total: Int get() = counts.values.sum()
}

data class QuizManifest(val version: String, val courses: List<QuizCourseInfo>)

data class QuizCourseData(val info: QuizCourseInfo, val questions: List<QuizQuestion>) {
    val byKey: Map<String, QuizQuestion> = questions.associateBy(QuizQuestion::key)
}

/** 按版本读取到的一课题包：info 来自该版本自己的目录条目（历史版本读本地缓存元数据）。 */
data class QuizCoursePack(val info: QuizCourseInfo, val questions: List<QuizQuestion>)

/** 用户在一道题上的输入。选择题用 [choices]，填空题用 [blanks]。 */
data class QuizAnswer(
    val choices: Set<String> = emptySet(),
    val blanks: List<String> = emptyList(),
) {
    val filled: Boolean get() = choices.isNotEmpty() || blanks.any { it.isNotBlank() }
}

data class QuizFeedbackData(
    val correct: Boolean?,
    val answer: String,
    val explanation: String?,
)

data class QuizReviewItem(
    val question: QuizQuestion,
    val wrongAttempts: Int? = null,
)

data class QuizQuestionDetail(
    val question: QuizQuestion,
    val feedback: QuizFeedbackData,
    val favorite: Boolean,
)

data class QuizExamSummaryData(
    val total: Int,
    val correct: Int,
    val wrong: Int,
    val unanswered: Int,
    val score: Int,
)

data class QuizExamOutcome(
    val summary: QuizExamSummaryData,
    val wrongItems: List<QuizReviewItem>,
    val alreadySubmitted: Boolean,
)

class QuizPackFormatException(message: String) : IllegalArgumentException(message)
