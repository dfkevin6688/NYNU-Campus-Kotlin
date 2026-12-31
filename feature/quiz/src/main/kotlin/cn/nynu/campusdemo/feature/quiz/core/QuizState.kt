package cn.nynu.campusdemo.feature.quiz.core

/** 一个练习/考试会话的持久化状态：固定题序、当前位置、用户输入与已提交题目。 */
data class QuizSessionState(
    val id: String,
    val courseId: String,
    val mode: QuizMode,
    val types: Set<QuizType>,
    val questionIds: List<String>,
    val position: Int = 0,
    val answers: Map<String, QuizAnswer> = emptyMap(),
    val checked: Set<String> = emptySet(),
    val submitted: Boolean = false,
    val createdAt: Long = 0L,
    /** 开题时使用的题包版本（目录 sha256）。空表示旧状态或来源未提供版本，按当前题包迁移。 */
    val packSha256: String = "",
)

/** 交卷后的成绩快照，按会话 ID 保存，用于幂等交卷与成绩复查。 */
data class QuizExamRecord(
    val sessionId: String,
    val courseId: String,
    val total: Int,
    val correct: Int,
    val wrong: Int,
    val unanswered: Int,
    val score: Int,
    val wrongQuestionIds: List<String>,
    val submittedAt: Long,
)

data class QuizState(
    val filters: Map<String, Set<QuizType>> = emptyMap(),
    val sessions: List<QuizSessionState> = emptyList(),
    val completed: Set<String> = emptySet(),
    val wrong: Map<String, Int> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val results: Map<String, QuizExamRecord> = emptyMap(),
) {
    fun session(id: String): QuizSessionState? = sessions.firstOrNull { it.id == id }

    fun replaceSession(session: QuizSessionState): QuizState =
        copy(sessions = sessions.map { if (it.id == session.id) session else it })

    fun selectedTypes(info: QuizCourseInfo): Set<QuizType> {
        val available = QuizType.entries.filterTo(java.util.EnumSet.noneOf(QuizType::class.java)) {
            (info.counts[it] ?: 0) > 0
        }
        val saved = filters[info.id]?.filterTo(java.util.EnumSet.noneOf(QuizType::class.java)) { it in available }
        return if (saved.isNullOrEmpty()) available else saved
    }
}

/** 会话视图所需的一次性快照，由仓库按当前状态与题包计算，UI 只读。 */
class QuizSessionSnapshot internal constructor(
    val session: QuizSessionState,
    private val data: QuizCourseData,
    val answeredPositions: Set<Int>,
    private val favorites: Set<String>,
) {
    val course = data.info
    val total = session.questionIds.size
    val question = data.byKey.getValue(session.questionIds[session.position])
    val favorite = question.key in favorites
    private val answer = session.answers[question.key] ?: QuizAnswer()
    val canConfirm = if (question.type == QuizType.Fill) {
        answer.blanks.size == question.blankCount && answer.blanks.all(String::isNotBlank)
    } else answer.choices.isNotEmpty()
    val feedback = if (session.mode != QuizMode.Exam && question.key in session.checked) {
        QuizFeedbackData(QuizGrader.isCorrect(question, answer), QuizGrader.answerText(question),
            question.explanation.ifBlank { null })
    } else null

    /** 翻页预览共享同一份题序与作答快照，既不切换当前题也不触发写盘。 */
    fun at(position: Int): QuizSessionSnapshot =
        if (position == session.position) this
        else QuizSessionSnapshot(session.copy(position = position), data, answeredPositions, favorites)
}
