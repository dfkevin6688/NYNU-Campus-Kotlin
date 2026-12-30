package cn.nynu.campusdemo

import android.net.Uri
import android.os.SystemClock
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.HomeworkCourseScope
import cn.nynu.campusdemo.feature.learning.HomeworkCourseSelection
import cn.nynu.campusdemo.feature.learning.HomeworkPortalAssignments
import cn.nynu.campusdemo.feature.learning.HomeworkPortalCourses
import cn.nynu.campusdemo.feature.learning.HomeworkReadState
import androidx.core.net.toUri

/** Chaoxing/learning sync: login state, verification panel, and homework reading. */
internal class LearningSyncFlow(
    private val ctx: SyncContext,
    scope: String?
) : SyncFlow {
    private val readState = HomeworkReadState()
    private val workCache = HomeworkWorkCache(ctx.events::learningWorkUrls, ::workUrlCache,
        Companion::officialWorkUrl, System::currentTimeMillis, WORK_URL_TTL)
    private var catalogOnly = false
    private var fullCourseScan = false
    private var chosenCourses: Set<String>? = null
    private val homeworkScope = if (ctx.kind == "chaoxing") parseHomeworkOptions(scope) else null
    private val loginState = ctx.asset("chaoxing-login-state.js")
    private val reader by lazy { ctx.asset("chaoxing-reader.js") }
    private var courseCatalog = JSONArray()
    private var courses: JSONArray? = null
    private var skippedNames = JSONArray()
    private var course: JSONObject? = null
    private var submitted = 0L
    private var learningStep = "打开学习通登录入口"
    private var submitting = false
    private var readingHomework = false
    private var restartedForAuth = false
    private var waitingFor: String? = null
    private var retriedWaitingCourse: String? = null

    private fun parseHomeworkOptions(scope: String?): HomeworkCourseScope? {
        try {
            val options = HomeworkRequestOptions.parse(scope, HomeworkCourseSelection::normalizeCourseName)
            catalogOnly = options.catalog
            fullCourseScan = options.full
            chosenCourses = options.selected
            val seed = options.scope ?: return null
            val filter = HomeworkCourseScope(seed.start, seed.names)
            return if (filter.hasNames() || catalogOnly || fullCourseScan) filter else null
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        }
    }

    override fun start() {
        val browser = ctx.web ?: return
        ctx.events.syncStep(learningStep)
        browser.loadUrl(if (ctx.explicitCredentials) LEARNING_LOGIN else LEARNING_COURSES)
        ctx.armWatchdog()
    }

    override fun onPageStarted(url: String) {
        ctx.timers.stopPolling()
    }

    override fun onPageFinished(url: String) {
        ctx.schedule(50)
    }

    override fun onRead(uri: Uri, path: String, current: Int) {
        if (!readingHomework) ctx.events.syncStage("login")
        readLearningPage(uri, path, current)
    }

    override fun onNavigate(target: Uri): Boolean? {
        if (ctx.allowed(target)) return false
        val view = ctx.web
        ctx.callbacks.post { if (view != null && ctx.web === view) ctx.finish(null,
            "已拦截学习通的第三方跳转，请重试", false) }
        return true
    }

    override fun onHttpError(request: WebResourceRequest, status: Int) {
        if (status == 401) {
            val view = ctx.web
            ctx.callbacks.post { if (view != null && ctx.web === view && !restartForLearningAuth())
                ctx.finish(null, "学习通要求重新登录（HTTP 401）", true) }
        } else {
            val where = request.url.host.toString() + request.url.path.orEmpty()
            ctx.debug("http error $status")
            ctx.finish(null, learningStep + "加载失败（HTTP $status $where）", false)
        }
    }

    override fun onReceivedError(request: WebResourceRequest, error: WebResourceError) {
        val where = request.url?.let { it.host.toString() }.orEmpty()
        val detail = learningStep + "时" + learningNetworkError(error.errorCode) + "，请重试"
        ctx.finish(null, detail, false)
    }

    override fun onRendererGone(detail: RenderProcessGoneDetail): String = "学习通页面已中断，请重试"

    override fun onExpired(browser: WebView, due: Long): Boolean {
        val issue = when {
            ctx.isVerifying() -> "学习通验证超时，请重新登录"
            readingHomework && due == ctx.timers.deadline -> "学习通同步已达总时限，停在：" + learningStep
            else -> learningStep + "超时，请重试"
        }
        if (readingHomework && !ctx.isVerifying() && courses != null && course != null &&
            due == ctx.timers.learningStepDeadline && waitingFor != null) {
            val active = checkNotNull(course)
            val id = courseId(active)
            if (retriedWaitingCourse != id) {
                retriedWaitingCourse = id
                val kind = waitingFor
                waitingFor = null
                val target = if (kind == "entry") active.optString("url")
                    else cachedWorkUrl(id).ifEmpty { active.optString("url") }
                advanceLearningStep(courseStep(if (kind == "entry") "重新打开课程页等待作业入口" else "重新加载作业列表"))
                open(target)
                return true
            }
        }
        if (fullCourseScan && readingHomework && !ctx.isVerifying() && courses != null) {
            if (due == ctx.timers.deadline) {
                if (readState.completed > 0) finishHomework(true, issue) else ctx.finish(null, issue, false)
                return true
            }
            if (skipFullCourse(issue)) return true
        }
        ctx.finish(null, issue, false)
        ctx.debug("watchdog expired kind=${ctx.kind}")
        return true
    }

    override fun onClosed() = Unit

    override fun submittedForFinish(): Long = submitted

    override fun isReadingHomework(): Boolean = readingHomework

    private fun describeLearningStep(step: String) {
        if (step == learningStep) return
        learningStep = step
        reportLearningStep()
    }

    private fun reportLearningStep() {
        var detail = learningStep
        if (fullCourseScan && courses != null) {
            detail += " · 成功 " + readState.completed + " 门 · 已跳过 " + readState.skipped + " 门"
            if (readState.lastIssue.isNotEmpty()) detail += " · 最近跳过：" + readState.lastIssue
        }
        ctx.events.syncStep(detail)
    }

    private fun advanceLearningStep(step: String) {
        describeLearningStep(step)
        ctx.timers.learningStepDeadline = SystemClock.elapsedRealtime() + LEARNING_STEP_LIMIT
        ctx.armWatchdog()
    }

    private fun readLearningPage(uri: Uri, path: String, current: Int) {
        val browser = ctx.web ?: return
        val pageHost = uri.host
        if (pageHost != null && LEARNING_AUTH_HOST.matches(pageHost)) {
            if (readingHomework) {
                if (!restartForLearningAuth()) ctx.finish(null, "读取作业时，学习通要求重新登录", true)
            } else {
                if (!ctx.isVerifying() && submitted == 0L) describeLearningStep("等待学习通登录表单")
                browser.evaluateJavascript(loginState) { inspectLogin(current, it) }
            }
            return
        }
        val catalogPage = path == LEARNING_CATALOG_PATH || path == LEARNING_CATALOG_PATH + "/"
        if (!readingHomework && !catalogPage) {
            if (!ctx.isVerifying()) describeLearningStep("等待跳转到学习通课程列表")
            ctx.schedule()
            return
        }
        if (!readingHomework && !ctx.isVerifying() && ctx.timers.learningStepDeadline == 0L) {
            describeLearningStep("读取学习通课程列表")
            ctx.timers.deadline = SystemClock.elapsedRealtime() + LEARNING_CATALOG_LIMIT
            ctx.timers.learningStepDeadline = ctx.timers.deadline
            ctx.armWatchdog()
        }
        browser.evaluateJavascript(reader + "(" + readState.previousPage + ")") { value ->
            if (current != ctx.generation || ctx.expired()) return@evaluateJavascript
            if (value == "null") { ctx.schedule(); return@evaluateJavascript }
            try {
                val observed = JSONObject(value)
                if (observed.optBoolean("login")) {
                    if (!restartForLearningAuth()) ctx.finish(null, "学习通要求重新登录", true)
                    return@evaluateJavascript
                }
                val result = HomeworkPortalCourses.normalize(observed)
                if (!readingHomework && result.has("courses")) {
                    if (ctx.explicitCredentials && submitted == 0L) {
                        ctx.finish(null, "官方页面沿用了已有会话，未能确认所选账号", true)
                        return@evaluateJavascript
                    }
                    readingHomework = true
                    if (ctx.sessionOnly || submitted != 0L || ctx.explicitCredentials) ctx.events.learningWorkUrls()?.clear()
                    ctx.completeCredentialSignIn(null)
                    ctx.account = ""
                    ctx.password = ""
                    hideVerification()
                    ctx.events.syncStage("open")
                    ctx.events.syncAuthenticated(null)
                    if (ctx.sessionOnly) {
                        ctx.finish(JSONObject().put("session", true), "", false)
                        return@evaluateJavascript
                    }
                    ctx.timers.deadline = SystemClock.elapsedRealtime() + HOMEWORK_LIMIT
                    ctx.timers.learningStepDeadline = 0L
                    ctx.armWatchdog()
                }
                val waiting = result.optString("waiting")
                waitingFor = waiting.takeIf { it == "entry" || it == "list" }
                if (courses != null && course != null && waitingFor != null) {
                    describeLearningStep(courseStep(if (waiting == "entry") "等待课程页出现作业入口" else "作业页已打开，等待读取列表"))
                }
                work(result)
            } catch (_: Exception) {
                val issue = learningStep + "时无法解析学习通页面"
                if (!skipFullCourse(issue)) ctx.finish(null, issue, false)
            }
        }
    }

    private fun showVerification() {
        if (ctx.isVerifying()) return
        val browser = ctx.web ?: return
        ctx.events.syncStage("verify")
        describeLearningStep("等待完成学习通官方验证")
        ctx.timers.deadline = ctx.loginStarted + VERIFICATION_LIMIT
        ctx.armWatchdog()
        ctx.verification.show(browser)
    }

    private fun hideVerification() {
        if (!ctx.isVerifying()) return
        val browser = ctx.web ?: return
        ctx.verification.hide(browser)
    }

    private fun inspectLogin(current: Int, value: String?) {
        if (current != ctx.generation || ctx.expired()) return
        try {
            val state = if (value == "null") JSONObject() else JSONObject(requireNotNull(value))
            if (state.optBoolean("verification")) {
                if (ctx.loadedSaved && !ctx.manualSaved) {
                    ctx.finish(null, "学习通需要人工验证，已停止自动重登", true)
                    return
                }
                if (submitted == 0L && ctx.password.isEmpty()) {
                    ctx.finish(null, "学习通会话需要重新登录验证", true)
                    return
                }
                showVerification()
            } else if (state.optString("error").isNotEmpty() && (!ctx.isVerifying() || !state.optBoolean("verificationError"))) {
                ctx.finish(null, state.optString("error"), true)
                return
            } else if (submitted == 0L && !ctx.isVerifying() && state.optBoolean("passwordForm")) {
                if (ctx.password.isEmpty() && !ctx.loadSaved()) ctx.finish(null, "请登录学习通", true)
                else submitCredentials(current)
                return
            }
            ctx.schedule()
        } catch (_: Exception) {
            ctx.finish(null, "暂时无法读取学习通登录状态", false)
        }
    }

    private fun submitCredentials(current: Int) {
        if (submitting) return
        val browser = ctx.web ?: return
        describeLearningStep("提交学习通登录表单")
        submitting = true
        try {
            val params = JSONObject().put("kind", "chaoxing")
                .put("account", ctx.account).put("password", ctx.password).put("fromVault", ctx.loadedSaved)
            browser.evaluateJavascript("(${ctx.submit})($params)") { value ->
                ctx.debug("accountForm submitted=" + (value == "true"))
                if (ctx.expired()) return@evaluateJavascript
                submitting = false
                if (value == "true") {
                    if (ctx.rememberPassword != null || (ctx.nativeSchedule && ctx.explicitCredentials)) ctx.rememberedSubmitted = true
                    submitted = SystemClock.elapsedRealtime()
                    ctx.account = ""
                    ctx.password = ""
                    describeLearningStep("等待学习通确认登录")
                }
                if (value != "true" && ctx.loadedSaved) {
                    ctx.finish(null, "官方登录页需要手动确认，已停止自动续登", true)
                    return@evaluateJavascript
                }
                if (ctx.generation == current) ctx.schedule()
            }
        } catch (_: Exception) {
            ctx.finish(null, "无法连接认证服务", false)
        }
    }

    private fun restartForLearningAuth(): Boolean {
        if (!ctx.canUseSaved || ctx.loadedSaved || restartedForAuth || ctx.password.isNotEmpty() || submitted != 0L) return false
        restartedForAuth = true
        readingHomework = false
        courses = null
        course = null
        try {
            val nativeUrls = ctx.events.learningWorkUrls()
            if (nativeUrls != null) nativeUrls.clear() else workUrlCache().edit().clear().apply()
        } catch (_: Exception) { }
        skippedNames = JSONArray()
        courseCatalog = JSONArray()
        readState.reset()
        waitingFor = null
        retriedWaitingCourse = null
        ctx.timers.learningStepDeadline = 0L
        ctx.timers.deadline = SystemClock.elapsedRealtime() + SyncContext.LOGIN_LIMIT
        describeLearningStep("学习通会话已失效，打开官方登录页")
        open(LEARNING_COURSES)
        ctx.armWatchdog()
        return true
    }

    private fun open(url: String) {
        if (!ctx.allowed(url.toUri())) { ctx.finish(null, "学习通链接无效", false); return }
        val browser = ctx.web ?: return
        ctx.timers.stopPolling()
        ctx.advanceGeneration()
        browser.loadUrl(url)
    }

    private fun courseStep(detail: String): String = readState.step(checkNotNull(courses).length(), detail)

    private fun work(observed: JSONObject) {
        val result = HomeworkPortalAssignments.normalize(observed)
        val selected = courses
        val active = course
        if (result.has("error")) {
            if (active != null) invalidateWorkUrl(courseId(active))
            val issue = result.getString("error")
            if (!skipFullCourse(issue)) ctx.finish(null, issue, false)
            return
        }
        waitingFor = null
        if (result.has("open")) {
            val target = result.getString("open")
            if (selected != null && active != null && officialWorkUrl(target)) cacheWorkUrl(courseId(active), target)
            val nextStep = if (selected == null) "打开学习通课程列表" else courseStep("加载作业列表")
            if (nextStep != learningStep) advanceLearningStep(nextStep)
            open(target)
            return
        }
        if (selected == null && result.has("courses")) {
            ctx.events.syncStage("read")
            val listed = result.getJSONArray("courses")
            if (catalogOnly || chosenCourses != null) courseCatalog = buildCourseCatalog(listed)
            if (catalogOnly) {
                ctx.finish(JSONObject().put("courseCatalog", courseCatalog), "", false)
                return
            }
            courses = selectHomeworkCourses(listed)
        } else if (selected != null && result.has("pending")) {
            val nextPage = HomeworkSyncReadback.acceptPage(
                readState, checkNotNull(active), result, chosenCourses, fullCourseScan, Companion::courseId)
            if (nextPage != null) {
                advanceLearningStep(courseStep("加载作业第 $nextPage 页"))
                val current = ctx.generation
                val browser = ctx.web ?: return
                browser.evaluateJavascript("(()=>{const next=document.querySelector('#page .xl-nextPage:not(.xl-disabled)');" +
                    "if(!next)return false;next.click();return true;})()") { value ->
                    if (current != ctx.generation || ctx.expired()) return@evaluateJavascript
                    if (value == "false") {
                        val issue = learningStep + "时未找到下一页按钮"
                        if (!skipFullCourse(issue)) ctx.finish(null, issue, false)
                    } else ctx.schedule()
                }
                return
            }
        } else {
            ctx.schedule()
            return
        }
        nextHomeworkCourse()
    }

    private fun skipFullCourse(issue: String): Boolean {
        if (!fullCourseScan || !readingHomework || courses == null || course == null) return false
        readState.skipCourse(issue)
        nextHomeworkCourse()
        return true
    }

    private fun nextHomeworkCourse() {
        val selected = checkNotNull(courses)
        if (readState.coursesComplete(selected.length())) {
            if (fullCourseScan) {
                learningStep = "全量查找结束"
                reportLearningStep()
            }
            val completion = HomeworkSyncReadback.completed(readState, fullCourseScan, selected.length())
            if (completion.status == HomeworkScanFinish.Status.FAILED) {
                ctx.finish(null, "未能读取任何课程：" + completion.issue, false)
            } else finishHomework(completion.status == HomeworkScanFinish.Status.PARTIAL, completion.issue)
            return
        }
        val item = selected.optJSONObject(readState.nextCourseIndex(selected.length()))
        course = item
        val active = checkNotNull(item)
        val cached = cachedWorkUrl(courseId(active))
        advanceLearningStep(courseStep(if (cached.isEmpty()) "打开课程作业入口" else "打开缓存的作业列表"))
        open(cached.ifEmpty { active.optString("url") })
    }

    private fun finishHomework(incomplete: Boolean, partialIssue: String) {
        try {
            ctx.finish(HomeworkSyncReadback.snapshot(readState, checkNotNull(courses), fullCourseScan, skippedNames,
                false, chosenCourses != null, incomplete, partialIssue, courseCatalog,
                System::currentTimeMillis, Companion::courseId), "", false)
        } catch (_: Exception) {
            ctx.finish(null, "无法保存作业同步结果，已保留上次数据", false)
        }
    }

    private fun workUrlCache() = ctx.host.getSharedPreferences("learning-work-cache", 0)
    private fun cachedWorkUrl(id: String): String = workCache.read(id)
    private fun cacheWorkUrl(id: String, url: String) = workCache.write(id, url)
    private fun invalidateWorkUrl(id: String) = workCache.invalidate(id)

    private fun buildCourseCatalog(list: JSONArray): JSONArray =
        HomeworkCourseSelection.buildCourseCatalog(list, homeworkScope, Companion::courseId)

    private fun selectHomeworkCourses(list: JSONArray): JSONArray {
        readState.catalogSize(list.length())
        val selection = HomeworkCourseSelection.selectHomeworkCourses(list, fullCourseScan, chosenCourses,
            homeworkScope, Companion::courseId)
        selection.skipped?.let { skippedNames = it }
        return selection.courses
    }

    companion object {
        private const val HOMEWORK_LIMIT: Long = 180_000
        private const val LEARNING_STEP_LIMIT: Long = 30_000
        private const val LEARNING_COURSES = "https://mooc1.chaoxing.com/visit/interaction"
        private const val LEARNING_LOGIN =
            "https://passport2.chaoxing.com/login?fid=-1&refer=https%3A%2F%2Fmooc1.chaoxing.com%2Fvisit%2Finteraction"
        private const val LEARNING_CATALOG_LIMIT: Long = 30_000
        private const val WORK_URL_TTL: Long = 8 * 60 * 60 * 1000L
        private const val LEARNING_CATALOG_PATH = "/visit/interaction"
        private const val WORK_LIST_PATH = "/work/list"
        private const val VERIFICATION_LIMIT: Long = 120_000
        private val LEARNING_AUTH_HOST = Regex("passport\\d*\\.chaoxing\\.com")

        private fun learningNetworkError(code: Int): String = when (code) {
            WebViewClient.ERROR_HOST_LOOKUP -> "无法解析学习通服务地址"
            WebViewClient.ERROR_TIMEOUT -> "网络响应超时"
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "HTTPS 校验失败"
            WebViewClient.ERROR_REDIRECT_LOOP -> "官方页面重复跳转"
            WebViewClient.ERROR_UNSUPPORTED_SCHEME -> "遇到无法打开的跳转方式"
            else -> "网络连接失败"
        }

        private fun officialWorkUrl(value: String?): Boolean = try {
            val uri = Uri.parse(value)
            uri.scheme == "https" && uri.host?.endsWith(SyncContext.LEARNING_ROOT_SUFFIX) == true && uri.userInfo == null &&
                (uri.port == -1 || uri.port == 443) && uri.path?.contains(WORK_LIST_PATH) == true
        } catch (_: Exception) { false }

        private fun courseId(entry: JSONObject): String {
            val u = (entry.optString("url")).toUri()
            return if (u.isHierarchical) HomeworkCourseKey.project(u.queryParameterNames, u::getQueryParameter) else ""
        }
    }
}
