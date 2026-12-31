package cn.nynu.campusdemo.feature.quiz

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 思政刷题正式页面（ServiceActivity 的 quiz 面板）。题包由 [QuizSourceFactory] 按需从服务端分发
 * （仅 Debug 且内置离线题包时读 assets），并按 SHA-256 版本缓存；学习状态按当前账号 owner 隔离保存，
 * [allowed] 由宿主提供账号 epoch / 退出登录门禁校验。
 */
@Composable
internal fun QuizServiceScreen(owner: String, allowed: () -> Boolean, onExit: () -> Unit) {
    val app = LocalContext.current.applicationContext as android.app.Application
    val controller = remember(owner) { QuizController(app, owner, allowed, onExit) }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.close() }
    }
    val state by controller.ui.collectAsState()
    BackHandler(enabled = true) { controller.back() }
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(2500)
            controller.dismissNotice()
        }
    }
    Box(Modifier.fillMaxSize()) {
        QuizPageHost(controller, state)
        state.notice?.let { notice ->
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 88.dp, start = 24.dp, end = 24.dp),
            ) {
                Text(notice, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun QuizPageHost(controller: QuizController, state: QuizUiState) {
    when {
        !state.ready -> QuizPage("思政刷题", controller::back) {
            Column(Modifier.widthIn(max = 580.dp).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(Modifier.widthIn(min = 200.dp))
                QuizSecondary("正在读取题库…")
            }
        }
        state.unavailable -> QuizPage("思政刷题", controller::back) {
            QuizItems {
                item { QuizEmpty("题库服务不可用", "当前版本未配置思政题库服务，无法开始练习。") }
            }
        }
        state.libraryError -> QuizPage("思政刷题", controller::back) {
            QuizItems {
                item {
                    QuizErrorCard("题库目录加载失败", "请检查网络连接后重试。", onAction = controller::retryLibrary)
                }
            }
        }
        else -> QuizReadyPage(controller, state)
    }
}

@Composable
internal fun QuizReadyPage(controller: QuizController, state: QuizUiState) {
    when (state.page) {
        QuizPage.Library -> QuizCourseLibrary(
            courses = state.courses,
            onBack = controller::back,
            previewNote = null,
            onCourse = { controller.openCourse(it.id) },
        )
        QuizPage.Course -> when {
            state.courseError -> QuizPage(state.course?.title ?: "思政刷题", controller::back) {
                QuizItems {
                    item {
                        QuizErrorCard("题库下载失败", "请检查网络连接后重试；已有进度不受影响。", onAction = controller::retryCourse)
                    }
                }
            }
            state.courseLoading -> QuizPage(state.course?.title ?: "思政刷题", controller::back) {
                Column(
                    Modifier.widthIn(max = 580.dp).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LinearProgressIndicator(Modifier.widthIn(min = 200.dp))
                    QuizSecondary("正在下载题库…")
                }
            }
            else -> state.course?.let { course ->
                QuizCourseOverview(
                    course = course,
                    filters = state.filters,
                    onBack = controller::back,
                    onSearch = controller::openSearch,
                    onSettings = controller::openSettings,
                    onStart = { mode -> if (mode == QuizMode.Exam) controller.openExamSetup() else controller.startPractice(mode) },
                    onResume = controller::resume,
                    onWrong = controller::openWrong,
                    onFavorites = controller::openFavorites,
                )
            } ?: QuizLoading(controller::back)
        }
        QuizPage.Settings -> state.course?.let { course ->
            QuizTypeSettings(course, state.settingsDraft, controller::back, controller::toggleDraft, controller::applySettings)
        } ?: QuizLoading(controller::back)
        QuizPage.ExamSetup -> state.course?.let { course ->
            QuizExamSetup(course, state.filters, state.examAvailable, state.countText,
                controller::onCount, controller::back, controller::startExam)
        } ?: QuizLoading(controller::back)
        QuizPage.Search -> state.course?.let { course ->
            QuizSearchPage(course, state.filters, state.searchQuery, state.searchMatches, state.searchTotal, state.searching,
                controller::onQuery, controller::back, controller::openQuestion, controller::openSettings)
        } ?: QuizLoading(controller::back)
        QuizPage.Wrong, QuizPage.Favorites -> QuizReviewList(
            state.reviewTitle, state.reviewEmpty, state.reviewItems, controller::back, controller::openQuestion,
            onRemove = if (state.page == QuizPage.Wrong) controller::removeWrong else null,
        )
        QuizPage.Session -> state.session?.let { session ->
            QuizSessionScreen(
                session, controller::back, { controller.onChoice(it, session.prompt.id) }, controller::onBlank,
                controller::onFavorite, controller::onJump, controller::onConfirm, controller::onFinish,
            )
        } ?: QuizLoading(controller::back)
        QuizPage.Question -> {
            val prompt = state.detailPrompt
            val feedback = state.detailFeedback
            if (prompt != null && feedback != null) {
                QuizQuestionReview(prompt, feedback, state.detailFavorite, controller::back, controller::toggleDetailFavorite)
            } else QuizLoading(controller::back)
        }
        QuizPage.Results -> state.result?.let { result ->
            QuizExamResult(state.resultTitle, result, state.resultWrong, controller::back,
                controller::openWrong, controller::openQuestion)
        } ?: QuizLoading(controller::back)
    }
}

@Composable
private fun QuizLoading(onBack: () -> Unit) {
    QuizPage("思政刷题", onBack) {
        QuizItems { item { QuizSecondary("正在加载…") } }
    }
}
