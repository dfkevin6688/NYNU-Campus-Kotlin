package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizMode as CoreMode
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import cn.nynu.campusdemo.feature.quiz.core.QuizStorage
import cn.nynu.campusdemo.feature.quiz.core.QuizStudyCore
import cn.nynu.campusdemo.feature.quiz.core.QuizType as CoreType
import cn.nynu.campusdemo.feature.quiz.core.availableCount
import cn.nynu.campusdemo.feature.quiz.core.favoriteItems
import cn.nynu.campusdemo.feature.quiz.core.latestResumable
import cn.nynu.campusdemo.feature.quiz.core.questionDetail
import cn.nynu.campusdemo.feature.quiz.core.removeWrong
import cn.nynu.campusdemo.feature.quiz.core.saveFilters
import cn.nynu.campusdemo.feature.quiz.core.search
import cn.nynu.campusdemo.feature.quiz.core.startSession
import cn.nynu.campusdemo.feature.quiz.core.selectedTypes
import cn.nynu.campusdemo.feature.quiz.core.toggleFavorite
import cn.nynu.campusdemo.feature.quiz.core.wrongItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class QuizPage { Library, Course, Settings, ExamSetup, Search, Wrong, Favorites, Session, Question, Results }

internal data class QuizUiState(
    val ready: Boolean = false,
    /** 未配置任何题包来源（未配置服务地址的非调试包）。 */
    val unavailable: Boolean = false,
    /** 课程目录首次加载失败且本地没有缓存目录；可重试。 */
    val libraryError: Boolean = false,
    /** 正在按需下载/读取当前进入课程的题包；页面保留课程标题并显示加载态。 */
    val courseLoading: Boolean = false,
    /** 当前课程题包不可用（下载失败且没有可用旧缓存）；显示重试入口。 */
    val courseError: Boolean = false,
    val page: QuizPage = QuizPage.Library,
    val courses: List<QuizCourse> = emptyList(),
    val course: QuizCourse? = null,
    val filters: Set<QuizType> = emptySet(),
    val settingsDraft: Set<QuizType> = emptySet(),
    val examAvailable: Int = 0,
    val countText: String = "",
    val session: QuizSessionView? = null,
    val resultTitle: String = "",
    val result: QuizResultView? = null,
    val resultWrong: List<QuizListItem> = emptyList(),
    val searchQuery: String = "",
    val searchMatches: List<QuizListItem> = emptyList(),
    val searchTotal: Int = 0,
    val searching: Boolean = false,
    val reviewTitle: String = "",
    val reviewEmpty: String = "",
    val reviewingFavorites: Boolean = false,
    val reviewItems: List<QuizListItem> = emptyList(),
    val detailPrompt: QuizPrompt? = null,
    val detailFeedback: QuizFeedback? = null,
    val detailFavorite: Boolean = false,
    val notice: String? = null,
)

/**
 * 思政刷题生产宿主：把 [QuizStudyCore] 的会话/题库状态映射为现有 Compose 页面模型。
 * 所有异步回包在写 UI 前校验会话作用域（存活、退出登录门禁、账号 epoch/revision、页面代次）。
 */
internal class QuizController(
    private val app: Application,
    owner: String,
    private val allowed: () -> Boolean,
    private val onExit: () -> Unit,
    private val source: QuizQuestionSource = QuizSourceFactory.create(app),
    storage: QuizStorage = QuizFileStorage(app, owner),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val revision = NativeExit.gate.revision
    internal val core = QuizStudyCore(source, storage)
    private val _ui = MutableStateFlow(QuizUiState())
    val ui: StateFlow<QuizUiState> = _ui.asStateFlow()

    internal var manifestCourses: List<QuizCourseInfo> = emptyList()
    internal var courseId: String = ""
    internal var sessionId: String? = null
    internal var trail: List<QuizPage> = listOf(QuizPage.Library)
    internal var searchGeneration: Int = 0
    private var searchJob: Job? = null
    private val sessionActions = Mutex()
    private var detailKey: String? = null
    private var courseLoadGeneration: Int = 0

    fun start() {
        loadLibrary()
    }

    /** 首屏/重试：读取（或按 ETag 重验证）课程目录；离线时来源回退本地目录。 */
    fun retryLibrary() {
        loadLibrary()
    }

    private fun loadLibrary() {
        update { it.copy(ready = false, unavailable = false, libraryError = false) }
        launch {
            core.initialize()
            val loaded = try {
                core.manifest(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!alive()) return@launch
            if (loaded == null) {
                val missing = source === QuizMissingSource
                update { it.copy(ready = true, unavailable = missing, libraryError = !missing, courses = emptyList()) }
                return@launch
            }
            manifestCourses = loaded.courses
            val courses = buildCourses()
            update { it.copy(courses = courses, ready = true, unavailable = false, libraryError = false) }
        }
    }

    fun close() {
        searchJob?.cancel()
        scope.cancel()
    }

    internal fun alive(): Boolean = scope.isActive && revision == NativeExit.gate.revision &&
        !NativeExit.blocked(app) && !app.identityPrefs().getBoolean("pendingLogout", false) && allowed()

    internal fun launch(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note("操作失败，请稍后重试")
            }
        }
    }

    /** 快速往返、答题后立即翻页或退出时，按触发顺序保存。 */
    internal fun sessionAction(sameQuestion: Boolean = true, block: suspend () -> Unit) {
        val id = sessionId ?: return
        val promptId = ui.value.session?.prompt?.id
        launch {
            sessionActions.withLock {
                if (!alive() || sessionId != id || trail.lastOrNull() != QuizPage.Session) return@withLock
                if (sameQuestion && promptId != ui.value.session?.prompt?.id) return@withLock
                block()
            }
        }
    }

    internal fun update(block: (QuizUiState) -> QuizUiState) {
        if (alive()) _ui.value = block(_ui.value)
    }

    internal fun note(text: String) {
        update { it.copy(notice = text) }
    }

    fun dismissNotice() = update { it.copy(notice = null) }

    internal suspend fun buildCourse(info: QuizCourseInfo): QuizCourse {
        val state = core.current()
        val prefix = info.id + "/"
        val resume = core.latestResumable(info.id)
        val label = resume?.let { "${coreQuizMode(it.mode).label} · 第 ${it.position + 1} 题" }
        return info.toCourse(
            completed = state.completed.count { it.startsWith(prefix) },
            wrong = state.wrong.keys.count { it.startsWith(prefix) },
            favorites = state.favorites.count { it.startsWith(prefix) },
            resumeLabel = label,
        )
    }

    private suspend fun buildCourses(): List<QuizCourse> = manifestCourses.map { buildCourse(it) }

    internal fun info(id: String = courseId): QuizCourseInfo? = manifestCourses.firstOrNull { it.id == id }

    fun back() {
        if (trail.size <= 1) {
            onExit()
            return
        }
        if (trail.last() == QuizPage.Session) {
            sessionAction(sameQuestion = false) {
                trail = trail.dropLast(1)
                showCourse()
            }
            return
        }
        trail = trail.dropLast(1)
        val previous = trail.last()
        if (previous != QuizPage.Course) courseLoadGeneration++
        update { it.copy(courseLoading = false, courseError = false) }
        launch {
            when (previous) {
                QuizPage.Library -> {
                    val courses = buildCourses()
                    update { it.copy(page = QuizPage.Library, course = null, session = null, courses = courses,
                        courseLoading = false, courseError = false) }
                }
                QuizPage.Course -> showCourse()
                QuizPage.Search -> {
                    update { it.copy(page = QuizPage.Search) }
                    if (ui.value.searching) onQuery(ui.value.searchQuery)
                }
                QuizPage.Wrong -> {
                    val items = core.wrongItems(courseId).map { item -> item.toListItem() }
                    update { it.copy(page = QuizPage.Wrong, reviewItems = items) }
                }
                QuizPage.Favorites -> {
                    val items = core.favoriteItems(courseId).map { item -> item.toListItem() }
                    update { it.copy(page = QuizPage.Favorites, reviewItems = items, reviewingFavorites = true) }
                }
                QuizPage.Results -> update { it.copy(page = QuizPage.Results) }
                else -> update { it.copy(page = previous) }
            }
        }
    }

    fun openCourse(id: String) {
        val courseChanged = courseId != id
        if (courseChanged) {
            searchJob?.cancel()
            searchGeneration += 1
        }
        courseId = id
        trail = trail + QuizPage.Course
        val generation = ++courseLoadGeneration
        update {
            val opened = it.copy(
                page = QuizPage.Course,
                course = it.courses.firstOrNull { course -> course.id == id } ?: it.course,
                session = null,
                courseLoading = true,
                courseError = false,
                filters = if (courseChanged) emptySet() else it.filters,
            )
            if (courseChanged) opened.copy(
                searchQuery = "", searchMatches = emptyList(), searchTotal = 0, searching = false,
            ) else opened
        }
        launch { loadCoursePage(id, generation) }
    }

    /** 当前课程题包不可用时的重试入口。 */
    fun retryCourse() {
        val id = courseId
        if (id.isBlank()) return
        val generation = ++courseLoadGeneration
        update { it.copy(courseLoading = true, courseError = false) }
        launch { loadCoursePage(id, generation) }
    }

    /**
     * 进入课程：先重验证目录（拿到最新版本摘要），再按需加载/下载该课程题包。
     * 下载失败且无旧缓存时留在课程页显示重试入口；已下载缓存或来源回退的旧缓存可继续使用。
     */
    private suspend fun loadCoursePage(id: String, generation: Int) {
        fun currentRequest() = alive() && generation == courseLoadGeneration &&
            courseId == id && trail.lastOrNull() == QuizPage.Course
        val refreshed = runCatching { core.manifest(force = true) }.getOrNull()
        if (!currentRequest()) return
        if (refreshed != null) manifestCourses = refreshed.courses
        val info = info(id)
        if (info == null) {
            update { it.copy(courseLoading = false, courseError = true) }
            return
        }
        val pending = buildCourse(info)
        val coursesBefore = buildCourses()
        update { it.copy(page = QuizPage.Course, courses = coursesBefore, course = pending, courseLoading = true, courseError = false) }
        val data = try {
            core.course(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (!currentRequest()) return
        if (data == null) {
            update { it.copy(courseLoading = false, courseError = true) }
            return
        }
        val filters = toUiTypes(core.selectedTypes(id))
        val courseUi = buildCourse(data.info)
        val courses = buildCourses()
        update {
            it.copy(
                page = QuizPage.Course, courses = courses, course = courseUi, filters = filters,
                courseLoading = false, courseError = false,
            )
        }
    }

    internal suspend fun showCourse() {
        val courseInfo = info() ?: return
        val courseUi = buildCourse(courseInfo)
        val filters = toUiTypes(core.selectedTypes(courseId))
        sessionId = null
        courseLoadGeneration++
        update { it.copy(page = QuizPage.Course, course = courseUi, filters = filters, session = null,
            courseLoading = false, courseError = false) }
    }

    fun openSettings() {
        if (ui.value.page == QuizPage.Search && ui.value.searching) {
            searchJob?.cancel()
            searchGeneration++
        }
        update { it.copy(settingsDraft = it.filters) }
        trail = trail + QuizPage.Settings
        update { it.copy(page = QuizPage.Settings) }
    }

    fun toggleDraft(type: QuizType) {
        update { state ->
            val draft = if (type in state.settingsDraft) state.settingsDraft - type else state.settingsDraft + type
            state.copy(settingsDraft = draft)
        }
    }

    fun applySettings() {
        val draft = ui.value.settingsDraft
        if (draft.isEmpty()) return
        launch {
            if (!core.saveFilters(courseId, toCoreTypes(draft))) {
                note("设置未保存，请重试")
                return@launch
            }
            if (trail.lastOrNull() != QuizPage.Settings) return@launch
            trail = trail.dropLast(1)
            if (trail.lastOrNull() == QuizPage.Search) {
                update { it.copy(page = QuizPage.Search, filters = draft) }
                onQuery(ui.value.searchQuery)
            } else showCourse()
        }
    }

    fun openExamSetup() {
        launch {
            val available = core.availableCount(courseId)
            update {
                it.copy(page = QuizPage.ExamSetup, examAvailable = available,
                    countText = minOf(10, available).toString())
            }
            trail = trail + QuizPage.ExamSetup
        }
    }

    fun onCount(text: String) = update { it.copy(countText = text.filter(Char::isDigit).take(4)) }

    fun startExam(count: Int) {
        val available = ui.value.examAvailable
        if (count !in 1..available) {
            note("请输入 1 至 $available 的整数")
            return
        }
        launch {
            val id = core.startSession(courseId, CoreMode.Exam, count)
            if (id == null) {
                note("无法创建试卷，请重试")
                return@launch
            }
            sessionId = id
            trail = trail.dropLast(1) + QuizPage.Session
            refreshSession()
        }
    }

    fun openSearch() {
        trail = trail + QuizPage.Search
        val query = ui.value.searchQuery
        update { it.copy(page = QuizPage.Search, searching = query.isNotBlank()) }
        if (query.isNotBlank()) onQuery(query)
    }

    fun onQuery(text: String) {
        update { state ->
            val cleared = text.isBlank()
            state.copy(
                searchQuery = text,
                searchMatches = if (cleared) emptyList() else state.searchMatches,
                searchTotal = if (cleared) 0 else state.searchTotal,
                searching = !cleared,
            )
        }
        searchJob?.cancel()
        searchGeneration += 1
        val generation = searchGeneration
        if (text.isBlank()) return
        val targetCourse = courseId
        searchJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val result = runCatching { core.search(targetCourse, text) }.getOrNull() ?: return@launch
            val current = _ui.value
            if (!alive() || generation != searchGeneration || current.page != QuizPage.Search || current.course?.id != targetCourse) {
                return@launch
            }
            _ui.value = current.copy(
                searchMatches = result.hits.map { it.toListItem() },
                searchTotal = result.total,
                searching = false,
            )
        }
    }

    fun openWrong() {
        trail = trail + QuizPage.Wrong
        launch {
            val items = core.wrongItems(courseId).map { it.toListItem() }
            update {
                it.copy(page = QuizPage.Wrong, reviewingFavorites = false,
                    reviewTitle = "错题本", reviewEmpty = "答错的题目会自动记在这里。", reviewItems = items)
            }
        }
    }

    fun removeWrong(prompt: QuizPrompt) {
        val targetCourse = courseId
        if (ui.value.page != QuizPage.Wrong || !prompt.id.startsWith("$targetCourse/")) return
        launch {
            if (!core.removeWrong(prompt.id)) {
                note("未能移出错题本，请重试")
                return@launch
            }
            val items = core.wrongItems(targetCourse).map { it.toListItem() }
            if (courseId == targetCourse && trail.lastOrNull() == QuizPage.Wrong) {
                update { it.copy(reviewItems = items, notice = "已移出错题本") }
            }
        }
    }

    fun openFavorites() {
        trail = trail + QuizPage.Favorites
        launch {
            val items = core.favoriteItems(courseId).map { it.toListItem() }
            update {
                it.copy(page = QuizPage.Favorites, reviewingFavorites = true,
                    reviewTitle = "收藏题", reviewEmpty = "打开题目后可用书签按钮收藏。", reviewItems = items)
            }
        }
    }

    fun openQuestion(prompt: QuizPrompt) {
        launch {
            val detail = core.questionDetail(prompt.id) ?: run { note("题目已不在当前题包中"); return@launch }
            detailKey = prompt.id
            trail = trail + QuizPage.Question
            update {
                it.copy(
                    page = QuizPage.Question,
                    detailPrompt = detail.question.toPrompt(),
                    detailFeedback = detail.feedback.toUi(),
                    detailFavorite = detail.favorite,
                )
            }
        }
    }

    fun toggleDetailFavorite() {
        val key = detailKey ?: return
        launch {
            if (!core.toggleFavorite(key)) {
                note("收藏未保存，请重试")
                return@launch
            }
            val detail = core.questionDetail(key) ?: return@launch
            update { it.copy(detailFavorite = detail.favorite) }
        }
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 180L
    }
}
