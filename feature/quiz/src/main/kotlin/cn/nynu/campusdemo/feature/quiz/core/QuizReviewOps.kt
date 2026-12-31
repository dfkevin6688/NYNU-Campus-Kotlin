package cn.nynu.campusdemo.feature.quiz.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 收藏/取消收藏；同课程同稳定题 ID 独立计数，切换课程互不影响。 */
suspend fun QuizStudyCore.toggleFavorite(questionKey: String): Boolean {
    findQuestion(questionKey) ?: return false
    return mutate { state ->
        val favorites = if (questionKey in state.favorites) state.favorites - questionKey else state.favorites + questionKey
        state.copy(favorites = favorites)
    }
}

/** 仅移除错题本记录，之后再次答错可重新加入。 */
suspend fun QuizStudyCore.removeWrong(questionKey: String): Boolean =
    mutate { state -> state.copy(wrong = state.wrong - questionKey) }

/** 本课程错题（按题包源顺序），带累计答错次数。 */
suspend fun QuizStudyCore.wrongItems(courseId: String): List<QuizReviewItem> {
    val data = course(courseId)
    val wrong = current().wrong
    return data.questions.mapNotNull { question ->
        val attempts = wrong[question.key] ?: return@mapNotNull null
        QuizReviewItem(question, attempts)
    }
}

/** 本课程收藏题（按题包源顺序）。 */
suspend fun QuizStudyCore.favoriteItems(courseId: String): List<QuizReviewItem> {
    val data = course(courseId)
    val favorites = current().favorites
    return data.questions.filter { it.key in favorites }.map { QuizReviewItem(it) }
}

/** 复习详情：参考答案与可选解析（缺解析时为 null），以及当前收藏状态。 */
suspend fun QuizStudyCore.questionDetail(questionKey: String): QuizQuestionDetail? {
    val question = findQuestion(questionKey) ?: return null
    val feedback = QuizFeedbackData(
        correct = null,
        answer = QuizGrader.answerText(question),
        explanation = question.explanation.ifBlank { null },
    )
    return QuizQuestionDetail(question, feedback, questionKey in current().favorites)
}

/** 课程内联想搜索：只在指定课程题包内匹配，计算在后台调度器执行。 */
suspend fun QuizStudyCore.search(courseId: String, query: String, limit: Int = 200): QuizSearchResult {
    val data = course(courseId)
    val types = current().selectedTypes(data.info)
    val index = searchIndex(courseId, data)
    return withContext(Dispatchers.Default) { index.search(query, limit, types) }
}
