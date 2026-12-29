package cn.nynu.campusdemo

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import java.time.Instant
import org.json.JSONObject
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleCalendar
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleParseException
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleParser
import cn.nynu.campusdemo.common.ShapeGate
import cn.nynu.campusdemo.feature.academic.WebViewSyncBase
import cn.nynu.campusdemo.feature.academic.standalonePageReader

/** School sync: campus/portal entry, CAS credentials, session renewal, and academic reads. */
internal class SchoolSyncFlow(
    private val ctx: SyncContext
) : SyncFlow {
    private var submitted = 0L
    private var submitting = false
    private var campusLoginOpened = false
    private var schoolRenewRequested = false
    private var schoolRouteChosen = false
    private var schoolPortalNoticeChecked = false
    private var schoolPortalNoticePending = false
    private var schoolCasSubmission: SchoolCasSubmission? = null
    private var schoolCasDenied = false
    private var schoolCasRejectionReading = false
    private val academicDocument = SchoolAcademicDocument()
    private var academicPoll: Runnable? = null
    private var portalEntryAttempt: SchoolDocument? = null
    private var scheduleCalendar: SchoolScheduleCalendar? = null
    private var decodedTimetable: JSONObject? = null
    private var schoolAuthenticated = false
    private var reusedSession = false
    private var sessionRetried = false
    private var schoolRecoveryPending = false
    private var forceSchoolRenew = false
    private val portalFallback = SchoolPortalFallback(
        { ctx.callbacks.post(it) },
        { action, delay -> ctx.callbacks.postDelayed(action, delay) },
        { ctx.callbacks.removeCallbacks(it) },
    )
    private val academicEntry = ctx.asset("academic-entry.js")
    private val schoolPortalNotice = ctx.asset("school-portal-notice.js")
    private val academicParsers by lazy { ctx.asset("parsers.js") }
    private val academicReader by lazy {
        "(function(){" + academicParsers + "\nreturn (" +
            WebViewSyncBase.body(ctx.asset("academic-reader.js")) + ");})()"
    }
    private val portalReader by lazy { standalonePageReader(ctx.asset("portal-reader.js")) }

    override fun start() {
        val browser = ctx.web ?: return
        if (ctx.password.isEmpty() && !ctx.canUseSaved && !(ctx.nativeSchedule && hasSchoolSession())) {
            ctx.debug("no usable credential -> ask the user to sign in")
            ctx.finish(null, "请先在「我的」登录一次校园账号", true)
            return
        }
        ctx.timers.deadline = ctx.loginStarted + 120_000L
        schoolRouteChosen = false
        SchoolSyncFlow.warmCampusProbe(ctx.host)
        chooseSchoolEntry(browser, SystemClock.elapsedRealtime() + SchoolLoginPolicy.WAIT_MS)
        ctx.armWatchdog()
    }

    override fun onPageStarted(url: String) {
        cancelAcademicPoll()
        academicDocument.onStarted(ctx.generation, url)
        portalEntryAttempt = null
        scheduleCalendar = null
        decodedTimetable = null
    }

    override fun onPageFinished(url: String) {
        if (isAcademicHome(Uri.parse(url)) && !schoolCasDenied) {
            onAcademicHomeReady(url, committed = false)
        } else ctx.schedule(50)
    }

    fun onPageCommitVisible(url: String) {
        if (isAcademicHome(Uri.parse(url))) onAcademicHomeReady(url, committed = true)
    }

    private fun isAcademicHome(uri: Uri): Boolean =
        uri.path?.endsWith(SCHOOL_ACADEMIC_HOME_SUFFIX) == true && ctx.allowed(uri) &&
            (uri.host == SyncContext.SCHOOL_PORTAL_HOST || uri.host == SyncContext.SCHOOL_CAMPUS_HOST)

    private fun onAcademicHomeReady(url: String, committed: Boolean) {
        val browser = ctx.web ?: return
        if (browser.url != url || schoolCasDenied || schoolRecoveryPending || ctx.expired()) return
        val needsCampusLogin = ctx.campusEntry && ctx.explicitCredentials && !campusLoginOpened
        if (committed && needsCampusLogin) return
        val document = SchoolDocument(ctx.generation, url.substringBefore('#'))
        if (!academicDocument.begin(document, committed)) return
        ctx.timers.stopPolling()
        if (needsCampusLogin) {
            openSchoolCampusLogin()
            return
        }
        portalFallback.cancel()
        readAcademicHome(browser, document, committed)
    }

    override fun onRead(uri: Uri, path: String, current: Int) {
        val browser = ctx.web ?: return
        if (schoolCasDenied) {
            val rejection = schoolCasSubmission
            if (!sameSchoolCasDocument(uri) || rejection == null || !rejection.sameGeneration(current)) {
                ctx.finish(null, "校园认证未完成，请稍后重试或检查官方验证要求", false)
            } else if (SystemClock.elapsedRealtime() - rejection.startedAt < 6_500) {
                ctx.schedule()
            } else if (!schoolCasRejectionReading) {
                schoolCasRejectionReading = true
                checkSchoolRejection(current)
            }
            return
        }
        when {
            path.endsWith(SCHOOL_AUTH_LOGIN_SUFFIX) -> {
                if (!schoolAuthenticated) ctx.events.syncStage("login")
                if (ctx.campusEntry && (uri.host != SyncContext.SCHOOL_AUTH_HOST ||
                        uri.getQueryParameter("service") != SCHOOL_CAMPUS_CAS)) {
                    ctx.finish(null, "校内教务的统一认证入口发生变化，请重试", false)
                    return
                }
                if (retrySchoolPortal()) return
                if ((ctx.explicitCredentials || forceSchoolRenew) && !schoolRenewRequested && submitted == 0L &&
                    uri.getQueryParameter("renew") != "true") {
                    schoolRenewRequested = true
                    browser.loadUrl(uri.buildUpon().appendQueryParameter("renew", "true").build().toString())
                    return
                }
                if (reusedSession && restartSavedSchoolSession()) return
                authenticate(current)
            }
            !ctx.campusEntry && path.endsWith(SCHOOL_ACADEMIC_CAS_SUFFIX) -> {
                ctx.debug("academic cas login page (session expired)")
                if (restartSavedSchoolSession()) return
                ctx.finish(null, "教务会话已过期，请在「我的」重新登录校园账号", true)
            }
            isAcademicHome(uri) -> Unit // The committed/finished document owns its reader.
            else -> {
                if (retrySchoolPortal()) return
                ctx.events.syncStage("open")
                readSchoolEntry(uri, current)
            }
        }
    }

    override fun onNavigate(target: Uri): Boolean? = if (ctx.allowed(target)) false else null

    override fun onHttpError(request: WebResourceRequest, status: Int) {
        val submission = schoolCasSubmission
        if (submission != null && !schoolAuthenticated &&
            SchoolLoginPolicy.casSubmissionDenied(status, request.isForMainFrame, request.method,
                sameSchoolCasDocument(request.url), submission.generation, ctx.generation)) {
            schoolCasDenied = true
            ctx.debug("campus CAS submission rejected (HTTP 401)")
            if (!schoolCasRejectionReading) ctx.schedule()
            return
        }
        val h = request.url.host
        val where = h.toString() + request.url.path.orEmpty()
        ctx.events.schoolTransportIssue(h, status, false)
        ctx.debug("http error $status")
        ctx.finish(null, "教务页面加载失败（HTTP $status $where）", false)
    }

    override fun onReceivedError(request: WebResourceRequest, error: WebResourceError) {
        if (retrySchoolTransportEntry(request, error.errorCode)) return
        val where = request.url?.let { it.host.toString() }.orEmpty()
        ctx.events.schoolTransportIssue(where, 0, error.errorCode == WebViewClient.ERROR_TIMEOUT)
        val detail = "无法连接学校（" + where + " " + error.errorCode + "），请检查网络后重试"
        ctx.finish(null, detail, false)
    }

    override fun onRendererGone(detail: RenderProcessGoneDetail): String = "教务页面已中断，请重试"

    override fun onExpired(browser: WebView, due: Long): Boolean {
        ctx.events.schoolTransportIssue(browser.url?.let { Uri.parse(it).host }, 0, true)
        val issue = "同步超时，请稍后重试"
        ctx.finish(null, issue, false)
        ctx.debug("watchdog expired kind=${ctx.kind}")
        return true
    }

    override fun onClosed() {
        portalFallback.cancel()
        cancelAcademicPoll()
        academicDocument.clear()
        portalEntryAttempt = null
        scheduleCalendar = null
        decodedTimetable = null
    }

    override fun readBlocked(): Boolean = schoolRecoveryPending

    override fun submittedForFinish(): Long = submitted

    private fun chooseSchoolEntry(view: WebView, chooseBy: Long) {
        if (view !== ctx.web || ctx.expired() || schoolRouteChosen) return
        val host = ctx.host
        val callbacks = ctx.callbacks
        val password = ctx.password
        val now = SystemClock.elapsedRealtime()
        val route = campusProbe.route(host, now, now >= chooseBy)
        if (route == SchoolLoginPolicy.Route.WAIT) {
            callbacks.postDelayed({ chooseSchoolEntry(view, chooseBy) }, minOf(100L, chooseBy - now))
            return
        }
        schoolRouteChosen = true
        ctx.debug("school entry $route")
        when (route) {
            SchoolLoginPolicy.Route.CAMPUS_UNAVAILABLE -> {
                ctx.finish(null, "当前无法使用校内教务入口，请检查校园网后重试", false)
                return
            }
            SchoolLoginPolicy.Route.UNKNOWN -> {
                ctx.finish(null, "无法确认当前网络是否为校园网，请检查网络连接后重试", false)
                return
            }
            SchoolLoginPolicy.Route.CAMPUS -> {
                ctx.campusEntry = true
                view.loadUrl(SCHOOL_CAMPUS_ROOT)
                return
            }
            else -> Unit
        }
        val enter = Runnable { if (view === ctx.web && !ctx.expired()) view.loadUrl(SCHOOL_PORTAL) }
        reusedSession = password.isEmpty() && hasSchoolSession()
        if (reusedSession) {
            ctx.events.syncStage("open")
            portalFallback.arm { if (view === ctx.web) retrySchoolPortal() }
            view.loadUrl(SCHOOL_ACADEMIC_HOME)
        } else if (password.isEmpty()) enter.run()
        else clearSchoolSession(enter)
    }

    private fun beforeSchoolLogin(): Boolean =
        schoolRouteChosen && !schoolAuthenticated && !schoolCasDenied && schoolCasSubmission == null &&
            !submitting && submitted == 0L && !campusLoginOpened

    private fun retrySchoolTransportEntry(request: WebResourceRequest, error: Int): Boolean {
        if (error != WebViewClient.ERROR_HOST_LOOKUP && error != WebViewClient.ERROR_CONNECT) return false
        val entry = request.url ?: return false
        val campusEntry = ctx.campusEntry
        val allowed = ctx::allowed
        if (campusEntry || !allowed(entry)) return false
        return SchoolLoginPolicy.mayRetryEntry(request.method, SCHOOL_ACADEMIC_HOME == entry.toString(),
            beforeSchoolLogin(), portalFallback.directEntryPending) && retrySchoolPortal()
    }

    private fun retrySchoolPortal(): Boolean {
        val view = ctx.web ?: return false
        val current = ctx.generation
        fun isCurrent() = view === ctx.web && current == ctx.generation && academicDocument.read == null &&
            !schoolRecoveryPending && beforeSchoolLogin() && !ctx.expired()
        return portalFallback.retry(::isCurrent) {
            ctx.events.syncStage("login")
            if (isCurrent()) view.loadUrl(SCHOOL_PORTAL)
        }
    }

    private fun readSchoolEntry(uri: Uri, current: Int) {
        if (ctx.campusEntry && uri.host == SyncContext.SCHOOL_CAMPUS_HOST) {
            if (!campusLoginOpened && uri.path == SCHOOL_ACADEMIC_CAS_SUFFIX) {
                openSchoolCampusLogin()
            } else if (uri.path == SCHOOL_ACADEMIC_CAS_SUFFIX) {
                if (!restartSavedSchoolSession()) ctx.finish(null, "校内教务未建立会话，请重试", true)
            } else ctx.schedule()
            return
        }
        if (ctx.campusEntry) {
            ctx.finish(null, "校内教务未建立会话，请检查校园网后重试", false)
            return
        }
        if (schoolPortalNoticePending) return
        val browser = ctx.web ?: return
        if (SchoolLoginPolicy.mayReadCampusNotice(SCHOOL_PORTAL == uri.toString(),
                beforeSchoolLogin(), schoolPortalNoticeChecked)) {
            browser.evaluateJavascript(schoolPortalNotice) { result ->
                if (!sameSchoolPortalDocument(browser, current) || schoolPortalNoticeChecked) return@evaluateJavascript
                if (result == "null") { ctx.schedule(); return@evaluateJavascript }
                schoolPortalNoticeChecked = true
                if (result == "true") {
                    tryCampusFromOfficialNotice(browser, current)
                    return@evaluateJavascript
                }
                openAcademicTile(browser, current)
            }
            return
        }
        openAcademicTile(browser, current)
    }

    private fun openAcademicTile(browser: WebView, current: Int) {
        val url = browser.url ?: return
        val document = SchoolDocument(current, url.substringBefore('#'))
        if (portalEntryAttempt == document) return
        portalEntryAttempt = document
        browser.evaluateJavascript(academicEntry) { opened ->
            if (browser !== ctx.web || !document.matches(ctx.generation, browser.url) || ctx.expired()) {
                return@evaluateJavascript
            }
            // After a click the page script only returns its existing marker. Navigation callbacks
            // or the watchdog own the next step.
            if (opened != "true") {
                portalEntryAttempt = null
                ctx.schedule()
            }
        }
    }

    private fun sameSchoolPortalDocument(view: WebView, current: Int): Boolean =
        view === ctx.web && !ctx.expired() && current == ctx.generation && beforeSchoolLogin() && SCHOOL_PORTAL == view.url

    private fun tryCampusFromOfficialNotice(portal: WebView, current: Int) {
        schoolPortalNoticePending = true
        Thread(Runnable {
            val reachable = try { campusProbe.anonymous() } catch (_: Exception) { false }
            ctx.callbacks.post {
                schoolPortalNoticePending = false
                if (sameSchoolPortalDocument(portal, current)) ctx.finish(null,
                    if (reachable) "学校门户提示校内无需 VPN；校内入口可达，请确认连着校园网后重新登录"
                    else "学校门户提示校内无需 VPN，但当前无法使用校内教务入口，请检查校园网后重试", false)
            }
        }, "nynu-campus-notice-probe").start()
    }

    private fun openSchoolCampusLogin() {
        val browser = ctx.web ?: return
        ctx.debug("campus CAS login")
        campusLoginOpened = true
        val login = Uri.parse(SyncContext.SCHOOL_LOGIN).buildUpon().appendQueryParameter("service", SCHOOL_CAMPUS_CAS)
        if (ctx.explicitCredentials || forceSchoolRenew) login.appendQueryParameter("renew", "true")
        browser.loadUrl(login.build().toString())
    }

    private fun restartSavedSchoolSession(): Boolean {
        if (!SchoolLoginPolicy.mayRenewSavedSession(
                ctx.canUseSaved, sessionRetried, ctx.loadedSaved, submitted != 0L || submitting,
            )) return false
        val browser = ctx.web ?: return false
        val current = ctx.generation
        sessionRetried = true
        schoolRecoveryPending = true
        forceSchoolRenew = true
        reusedSession = false
        portalFallback.cancel()
        schoolAuthenticated = false
        schoolRenewRequested = false
        val reopen = Runnable {
            schoolRecoveryPending = false
            if (browser !== ctx.web || current != ctx.generation || ctx.expired()) return@Runnable
            if (ctx.campusEntry) openSchoolCampusLogin()
            else browser.loadUrl(SCHOOL_PORTAL)
        }
        if (ctx.campusEntry) clearCampusSession(reopen) else clearSchoolSession(reopen)
        return true
    }

    private fun readAcademicHome(browser: WebView, document: SchoolDocument, committed: Boolean) {
        ctx.events.syncStage("open")
        ctx.events.syncStage("verify")
        if (!isCurrentAcademicRead(browser, document)) return
        val started = SystemClock.elapsedRealtime()
        ctx.debug("academic home commit=$committed elapsedMs=${started - ctx.loginStarted}")
        val script = AcademicReadScripts.build(academicReader, {
            val calendar = SchoolScheduleCalendar.at(Instant.now())
            scheduleCalendar = calendar
            portalReader + "(" + (calendar?.readerConfig()?.toString() ?: "null") + ")"
        }, ctx.requestedAccount, ctx.kind, ctx.nativeSchedule, ctx.sessionOnly, ctx.grades,
            ctx.curriculum, ctx.classroomQuery, AccountSync.debugLogging)
        val poll = SchoolResultPoll()
        browser.evaluateJavascript(AcademicReadScripts.forDocument(document, script)) {
            if (isCurrentAcademicRead(browser, document)) {
                scheduleAcademicPoll(browser, document, poll, started)
            }
        }
    }

    private fun isCurrentAcademicRead(browser: WebView, document: SchoolDocument): Boolean =
        browser === ctx.web && academicDocument.isCurrent(document, ctx.generation, browser.url) && !ctx.expired()

    private fun cancelAcademicPoll() {
        academicPoll?.let(ctx.callbacks::removeCallbacks)
        academicPoll = null
    }

    private fun scheduleAcademicPoll(browser: WebView, document: SchoolDocument, poll: SchoolResultPoll,
                                     started: Long, madeProgress: Boolean = false) {
        val next = object : Runnable {
            override fun run() {
                if (academicPoll !== this) return
                academicPoll = null
                if (isCurrentAcademicRead(browser, document)) {
                    readAcademicResult(browser, document, poll, started)
                }
            }
        }
        academicPoll = next
        ctx.callbacks.postDelayed(next, poll.nextDelay(madeProgress))
    }

    private fun readAcademicResult(browser: WebView, document: SchoolDocument, poll: SchoolResultPoll, started: Long) {
        val nativeSchedule = ctx.nativeSchedule
        val sessionOnly = ctx.sessionOnly
        val grades = ctx.grades
        val curriculum = ctx.curriculum
        val classroomQuery = ctx.classroomQuery
        poll.checked()
        browser.evaluateJavascript(AcademicReadScripts.observe(document, !schoolAuthenticated)) { value ->
            if (!isCurrentAcademicRead(browser, document)) return@evaluateJavascript
            try {
                val envelope = AcademicResultEnvelope.parse(value)
                val identity = envelope?.document?.optJSONObject("identity")
                if (!schoolAuthenticated && identity != null) {
                    schoolAuthenticated = true
                    ctx.completeCredentialSignIn(identity.optString("schoolAccount"))
                    ctx.events.syncAuthenticated(identity)
                    if (!sessionOnly) ctx.events.syncStage("read")
                    if (!isCurrentAcademicRead(browser, document)) return@evaluateJavascript
                }
                var data = envelope?.result()
                if (data == null) {
                    scheduleAcademicPoll(browser, document, poll, started, identity != null)
                    return@evaluateJavascript
                }
                val expected = AcademicResultEnvelope.expectedField(classroomQuery != null, curriculum, grades)
                if (!sessionOnly && expected == "courses" && data.optString("error").isEmpty()) {
                    if (data.has("cells")) {
                        check(decodedTimetable == null && schoolAuthenticated)
                        val schedule = checkNotNull(scheduleCalendar).parseTimetable(data)
                        decodedTimetable = schedule
                        val input = SchoolScheduleParser.assessmentInput(schedule, nativeSchedule)
                        browser.evaluateJavascript(AcademicReadScripts.resumeTimetable(document, input)) resumed@{ ready ->
                            if (!isCurrentAcademicRead(browser, document)) return@resumed
                            if (ready == "true") scheduleAcademicPoll(browser, document, poll, started, madeProgress = true)
                            else ctx.finish(null, "教务数据格式异常", false)
                        }
                        return@evaluateJavascript
                    }
                    if (!nativeSchedule) storeFixture(data)
                    data = SchoolScheduleParser.attachAssessment(checkNotNull(decodedTimetable), data)
                } else if (!nativeSchedule) storeFixture(data)
                ctx.debug("academic result checks=${poll.checks} elapsedMs=${SystemClock.elapsedRealtime() - started}")
                val sessionRequired = data.optString("code") == "login_required"
                val issue = data.optString("error", "读取教务数据失败")
                val canRecover = sessionRequired && !issue.contains("无法核对")
                val success = !sessionRequired && (if (sessionOnly) data.optBoolean("session") else data.has(expected))
                if (canRecover && restartSavedSchoolSession()) return@evaluateJavascript
                if (success) {
                    if (nativeSchedule && !sessionOnly && !grades && classroomQuery == null &&
                        !ShapeGate.accepts(data, expected, !curriculum)) {
                        ctx.finish(null, "教务数据格式异常", false)
                        return@evaluateJavascript
                    }
                    ctx.events.syncStage("read")
                    ctx.finish(data, "", false)
                } else {
                    if (!ctx.campusEntry && canRecover && !sessionRetried && !ctx.loadedSaved && submitted == 0L) {
                        sessionRetried = true
                        ctx.debug("academic session expired -> back to portal for the tile CAS")
                        reusedSession = false
                        portalFallback.cancel()
                        val live = ctx.web
                        if (live != null && !ctx.expired()) live.loadUrl(SCHOOL_PORTAL)
                        return@evaluateJavascript
                    }
                    ctx.finish(null, issue, sessionRequired)
                }
            } catch (error: SchoolScheduleParseException) {
                ctx.finish(null, error.message, false)
            } catch (_: Exception) {
                ctx.finish(null, "教务数据格式异常", false)
            }
        }
    }

    private fun storeFixture(data: JSONObject?) {
        if (!AccountSync.debugLogging || data == null || !data.has("fixture")) return
        val blob = data.optString("fixture", "")
        data.remove("fixture")
        val cut = blob.indexOf('\n')
        val name = if (cut > 0) blob.substring(0, cut) else ctx.kind
        val html = if (cut > 0) blob.substring(cut + 1) else blob
        if (!name.matches(Regex("[a-z0-9-]{1,20}")) || html.length < 200) return
        try {
            val dir = java.io.File(ctx.host.filesDir, "fixtures")
            if (!dir.exists() && !dir.mkdirs()) return
            java.io.File(dir, "$name.html").outputStream().writer(Charsets.UTF_8).use { it.write(html) }
            ctx.debug("fixture saved " + name + " " + html.length + "B")
        } catch (error: Exception) {
            ctx.debug("fixture failed " + error.message)
        }
    }

    private class SchoolCasSubmission(document: Uri, val generation: Int) {
        val host = document.host
        val path = document.path
        val startedAt = SystemClock.elapsedRealtime()
        fun sameGeneration(current: Int) = SchoolLoginPolicy.sameSubmissionGeneration(generation, current)
    }

    private fun sameSchoolCasDocument(uri: Uri?): Boolean {
        val submission = schoolCasSubmission ?: return false
        return uri != null && uri.scheme == "https" && ctx.allowed(uri) &&
            submission.host == uri.host && submission.path == uri.path
    }

    private fun checkSchoolRejection(current: Int) {
        val browser = ctx.web ?: return
        val events = ctx.events
        browser.evaluateJavascript("(${ctx.submit})({kind:'account',checkRejection:true})") { result ->
            if (current != ctx.generation || ctx.expired()) return@evaluateJavascript
            if (result != "true") {
                ctx.finish(null, "校园认证未完成，请稍后重试或检查官方验证要求", false)
                return@evaluateJavascript
            }
            if (ctx.loadedSaved || ctx.manualSaved) events.clearSchoolPassword()
            ctx.finish(null, "校园账号或密码有误，请重新输入", true)
        }
    }

    private fun authenticate(current: Int) {
        ctx.debug("authenticate submitted=$submitted reused=$reusedSession")
        if (submitted != 0L) {
            if (SystemClock.elapsedRealtime() - submitted < 6_500L) ctx.schedule()
            else checkSchoolRejection(current)
            return
        }
        if (ctx.password.isEmpty() && !ctx.loadSaved()) { ctx.finish(null, "请登录账号", true); return }
        submitCredentials(current)
    }

    private fun submitCredentials(current: Int) {
        if (submitting) return
        val browser = ctx.web ?: return
        browser.url?.let { url ->
            val document = Uri.parse(url)
            val path = document.path
            if (document.scheme == "https" && ctx.allowed(document) && path?.endsWith(SCHOOL_AUTH_LOGIN_SUFFIX) == true)
                schoolCasSubmission = SchoolCasSubmission(document, current)
        }
        submitting = true
        try {
            val params = JSONObject().put("kind", "account")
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
                }
                if (schoolCasDenied) {
                    if (!schoolCasRejectionReading) ctx.schedule()
                    return@evaluateJavascript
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

    private fun hasSchoolSession(): Boolean = try {
        CookieManager.getInstance().getCookie(schoolSessionRoot)?.contains(schoolSessionPrefix) == true
    } catch (_: Exception) { false }

    companion object {
        private const val SCHOOL_PORTAL = "https://vpn.nynu.edu.cn/"
        private const val SCHOOL_ACADEMIC_HOME = SCHOOL_PORTAL + "http/77726476706e69737468656265737421feee52852d27265e67069ce29d51367b58d2/nysfjw/frame/homes.action"
        private const val SCHOOL_CAMPUS_ROOT = "http://nysyjw.nynu.edu.cn/nysfjw/"
        private const val SCHOOL_CAMPUS_CAS = SCHOOL_CAMPUS_ROOT + "caslogin"
        private const val SCHOOL_AUTH_LOGIN_SUFFIX = "/authserver/login"
        private const val SCHOOL_ACADEMIC_CAS_SUFFIX = "/nysfjw/cas/login.action"
        private const val SCHOOL_ACADEMIC_HOME_SUFFIX = "/nysfjw/frame/homes.action"
        private val campusProbe = SchoolCampusProbe(SCHOOL_CAMPUS_ROOT)
        private val schoolCookies = arrayOf("wengine_vpn_ticketvpn_nynu_edu_cn=; Domain=vpn.nynu.edu.cn",
            "wengine_vpn_ticketvpn_nynu_edu_cn=", "refresh=", "heartbeat=")
        private const val schoolSessionRoot = "https://vpn.nynu.edu.cn/"
        private const val schoolSessionPrefix = "wengine_vpn_ticketvpn_nynu_edu_cn="
        private const val schoolCookieTarget = "https://vpn.nynu.edu.cn/"

        fun warmCampusProbe(context: Context) = campusProbe.warm(context)

        fun clearSchoolSession(complete: Runnable) {
            AccountSync.debug("clearSchoolSession start")
            clearSchoolCookie(0) {
                AccountSync.debug("clearSchoolSession done")
                complete.run()
            }
        }

        fun clearCampusSession(complete: Runnable) {
            AccountSync.debug("clearCampusSession start")
            val cookies = CookieManager.getInstance()
            cookies.setCookie(SCHOOL_CAMPUS_ROOT, "JSESSIONID=; Path=/nysfjw; Max-Age=0") {
                cookies.setCookie(SCHOOL_CAMPUS_ROOT, "JSESSIONID=; Path=/; Max-Age=0") {
                    AccountSync.debug("clearCampusSession done")
                    complete.run()
                }
            }
        }

        private fun clearSchoolCookie(index: Int, complete: Runnable) {
            if (index == schoolCookies.size) {
                complete.run()
                return
            }
            CookieManager.getInstance().setCookie(schoolCookieTarget, schoolCookies[index] +
                "; Path=/; Max-Age=0; Secure") {
                AccountSync.debug("cleared cookie #$index")
                clearSchoolCookie(index + 1, complete)
            }
        }
    }
}
