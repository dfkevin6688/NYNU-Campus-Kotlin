package cn.nynu.campusdemo.feature.quiz.core

private class ExamGrade(
    val total: Int,
    val correct: Int,
    val wrongIds: List<String>,
    val unanswered: Int,
    val answered: Set<String>,
)

private fun gradeExam(session: QuizSessionState, ids: List<String>, data: QuizCourseData): ExamGrade {
    var correct = 0
    val wrongIds = ArrayList<String>()
    val answered = HashSet<String>()
    for (id in ids) {
        val question = data.byKey[id] ?: continue
        val answer = session.answers[id]
        if (answer?.filled != true) continue
        answered += id
        if (QuizGrader.isCorrect(question, answer)) correct++ else wrongIds += id
    }
    return ExamGrade(ids.size, correct, wrongIds, ids.size - answered.size, answered)
}

/**
 * 考试交卷：原子写入试卷提交状态、成绩快照、错题增量与进度。重复调用（或崩溃后恢复重试）返回
 * 已保存的同一份成绩，不再重复记错。[alreadySubmitted] 为 true 表示本次没有产生新写入。
 * 未作答计 0 分并单列，不计入实错，也不进入错题本。
 */
suspend fun QuizStudyCore.submitExam(sessionId: String): QuizExamOutcome? {
    val before = current()
    val session = before.session(sessionId) ?: return null
    val data = sessionPack(session)
    // 已交卷记录幂等返回，不再判分（即使原题包缓存已清理也保留原成绩摘要）
    before.results[sessionId]?.let { record -> return examOutcome(data, record, alreadySubmitted = true) }
    if (session.mode != QuizMode.Exam || session.submitted) return null
    // 固定题包版本不可用时不判分（不拿当前新版题包/答案给旧试卷评分，也不写任何状态）
    if (data == null) return null
    val (written, result) = mutateReturning { state ->
        val existing = state.results[sessionId]
        if (existing != null) return@mutateReturning state to (existing to false)
        val live = state.session(sessionId)
        if (live == null || live.mode != QuizMode.Exam || live.submitted) return@mutateReturning state to null
        val ids = live.questionIds.filter { it in data.byKey }
        if (ids.isEmpty()) return@mutateReturning state to null
        val graded = gradeExam(live, ids, data)
        val record = QuizExamRecord(
            sessionId = sessionId,
            courseId = live.courseId,
            total = graded.total,
            correct = graded.correct,
            wrong = graded.wrongIds.size,
            unanswered = graded.unanswered,
            score = QuizGrader.score(graded.correct, graded.total),
            wrongQuestionIds = graded.wrongIds,
            submittedAt = now(),
        )
        val wrong = state.wrong.toMutableMap()
        for (id in graded.wrongIds) wrong[id] = (wrong[id] ?: 0) + 1
        val next = state
            .replaceSession(live.copy(submitted = true, questionIds = ids))
            .copy(results = state.results + (sessionId to record), wrong = wrong,
                completed = state.completed + graded.answered)
        next to (record to true)
    }
    val pair = result ?: return null
    if (!written) return null
    return examOutcome(data, pair.first, alreadySubmitted = !pair.second)
}

private fun QuizStudyCore.examOutcome(
    data: QuizCourseData?,
    record: QuizExamRecord,
    alreadySubmitted: Boolean,
): QuizExamOutcome {
    val wrong = current().wrong
    return QuizExamOutcome(
        summary = QuizExamSummaryData(record.total, record.correct, record.wrong, record.unanswered, record.score),
        wrongItems = record.wrongQuestionIds.mapNotNull { id ->
            data?.byKey?.get(id)?.let { question -> QuizReviewItem(question, wrong[question.key]) }
        },
        alreadySubmitted = alreadySubmitted,
    )
}

suspend fun QuizStudyCore.examRecord(sessionId: String): QuizExamRecord? = current().results[sessionId]
