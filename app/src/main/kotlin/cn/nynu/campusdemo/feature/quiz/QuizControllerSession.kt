package cn.nynu.campusdemo.feature.quiz

import cn.nynu.campusdemo.feature.quiz.core.QuizMode as CoreMode
import cn.nynu.campusdemo.feature.quiz.core.choose
import cn.nynu.campusdemo.feature.quiz.core.confirm
import cn.nynu.campusdemo.feature.quiz.core.fillBlank
import cn.nynu.campusdemo.feature.quiz.core.finishPractice
import cn.nynu.campusdemo.feature.quiz.core.jump
import cn.nynu.campusdemo.feature.quiz.core.latestResumable
import cn.nynu.campusdemo.feature.quiz.core.sessionSnapshot
import cn.nynu.campusdemo.feature.quiz.core.startSession
import cn.nynu.campusdemo.feature.quiz.core.submitExam
import cn.nynu.campusdemo.feature.quiz.core.toggleFavorite

internal fun QuizController.startPractice(mode: QuizMode) {
    val coreMode = when (mode) {
        QuizMode.Sequence -> CoreMode.Sequence
        QuizMode.Random -> CoreMode.Random
        QuizMode.Exam -> return
    }
    launch {
        val id = core.startSession(courseId, coreMode) ?: run {
            note("当前题型没有可用题目")
            return@launch
        }
        sessionId = id
        trail = trail + QuizPage.Session
        refreshSession()
    }
}

internal fun QuizController.resume() {
    launch {
        val resumed = core.latestResumable(courseId) ?: return@launch
        sessionId = resumed.id
        trail = trail + QuizPage.Session
        refreshSession()
    }
}

/** 重新读取当前会话快照并发布到 UI；当前题目无法恢复时回到课程页。 */
internal suspend fun QuizController.refreshSession() {
    val id = sessionId ?: return
    val snapshot = core.sessionSnapshot(id)
    if (sessionId != id || trail.lastOrNull() != QuizPage.Session) return
    if (snapshot == null) {
        sessionId = null
        trail = trail.filterNot { it == QuizPage.Session }
        note("当前练习已结束")
        showCourse()
        return
    }
    update { state ->
        val view = snapshot.toView().copy(
            pagerReset = state.session?.pagerReset ?: 0,
            inputReset = state.session?.inputReset ?: 0,
        )
        state.copy(page = QuizPage.Session, session = view)
    }
}

internal fun QuizController.onChoice(optionKey: String, questionKey: String? = ui.value.session?.prompt?.id) {
    val id = sessionId ?: return
    if (questionKey == null) return
    sessionAction {
        val accepted = core.choose(id, optionKey, questionKey)
        if (sessionId != id || trail.lastOrNull() != QuizPage.Session || ui.value.session?.prompt?.id != questionKey) {
            return@sessionAction
        }
        if (!accepted) {
            refreshSession()
            if (ui.value.session?.feedback == null) note("作答未保存，请重试")
        } else refreshSession()
    }
}

internal fun QuizController.onBlank(index: Int, text: String) {
    val id = sessionId ?: return
    sessionAction {
        if (!core.fillBlank(id, index, text)) {
            update { state ->
                val view = state.session ?: return@update state
                state.copy(session = view.copy(inputReset = view.inputReset + 1), notice = "作答未保存，请重试")
            }
            return@sessionAction
        }
        refreshSession()
    }
}

internal fun QuizController.onJump(position: Int) {
    val id = sessionId ?: return
    sessionAction(sameQuestion = false) {
        if (core.jump(id, position)) {
            refreshSession()
        } else {
            update { state ->
                val current = state.session ?: return@update state
                state.copy(session = current.copy(pagerReset = current.pagerReset + 1), notice = "进度未保存，请重试")
            }
        }
    }
}

internal fun QuizController.onFavorite() {
    val key = ui.value.session?.prompt?.id ?: return
    sessionAction {
        if (!core.toggleFavorite(key)) {
            note("收藏未保存，请重试")
            return@sessionAction
        }
        refreshSession()
    }
}

internal fun QuizController.onConfirm() {
    val id = sessionId ?: return
    sessionAction {
        if (!core.confirm(id)) {
            note("请先完成作答再确认")
            return@sessionAction
        }
        refreshSession()
    }
}

internal fun QuizController.onFinish() {
    val id = sessionId ?: return
    sessionAction {
        val session = core.current().session(id)
        if (session == null) {
            showCourse()
            return@sessionAction
        }
        if (session.mode == CoreMode.Exam) submit(id) else finishPractice(id)
    }
}

private suspend fun QuizController.submit(id: String) {
    val outcome = core.submitExam(id) ?: run {
        note("交卷失败，请重试")
        return
    }
    sessionId = null
    val refreshed = info()?.let { buildCourse(it) }
    trail = listOf(QuizPage.Library, QuizPage.Course, QuizPage.Results)
    update {
        it.copy(
            page = QuizPage.Results,
            session = null,
            course = refreshed ?: it.course,
            resultTitle = info()?.title.orEmpty(),
            result = QuizResultView(outcome.summary.total, outcome.summary.correct, outcome.summary.wrong,
                outcome.summary.unanswered, outcome.summary.score),
            resultWrong = outcome.wrongItems.map { item -> item.toListItem() },
        )
    }
}

private suspend fun QuizController.finishPractice(id: String) {
    core.finishPractice(id)
    trail = trail.filterNot { it == QuizPage.Session }
    showCourse()
}
