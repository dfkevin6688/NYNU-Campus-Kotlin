package cn.nynu.campusdemo

import android.net.Uri
import android.os.SystemClock
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import cn.nynu.campusdemo.feature.power.PowerReadContract

/** Electricity sync: official power page, school ticket renewal, and the power reader. */
internal class PowerSyncFlow(
    private val ctx: SyncContext,
    requestedPowerMode: String,
    requestedPowerParams: String
) : SyncFlow {
    private val powerMode = requestedPowerMode
    private val powerParams = PowerReadContract.normalize(requestedPowerMode, requestedPowerParams)
    private val powerReader = ctx.asset("power-reader.js")

    private var powerInjected = false
    private var powerAuthTried = false
    private var powerLoggingIn = false
    private var powerSubmitTries = 0
    private var powerLastUrl = ""
    private var originalPowerTicket: String? = null
    private var submitted = 0L
    private var submitting = false

    override fun start() {
        val browser = ctx.web ?: return
        ctx.timers.deadline = SystemClock.elapsedRealtime() + POWER_LIMIT
        browser.loadUrl(SyncContext.POWER_ENTRY)
        ctx.armWatchdog()
    }

    override fun onPageStarted(url: String) {
        powerInjected = false
        ctx.timers.stopPolling()
    }

    override fun onPageFinished(url: String) {
        ctx.schedule(50)
    }

    override fun onRead(uri: Uri, path: String, current: Int) {
        readPowerPage(uri, path, current)
    }

    override fun onNavigate(target: Uri): Boolean? {
        ctx.powerLog("nav " + target.host + target.path + if (powerLoggingIn) " [login]" else "")
        val view = ctx.web
        if (powerLoggingIn && submitted != 0L && newPowerTicket()) {
            goToPowerPage()
            return true
        }
        if (ctx.allowed(target) && target.host == SyncContext.SCHOOL_AUTH_HOST) {
            if (powerLoggingIn || hasSchoolTicket()) return false
            if (beginPowerLogin()) return true
            val need = "请先在「我的」登录学校账号并勾选记住密码，电费才能自动查询"
            ctx.callbacks.post { if (view != null && ctx.web === view) ctx.finish(issueJson("login_required", need), need, true) }
            return true
        }
        val name = target.host.orEmpty()
        if (name.endsWith(POWER_COMPANION_DOMAIN) || name.endsWith(POWER_COMPANION_WORK_DOMAIN)) {
            if (!powerLoggingIn && beginPowerLogin()) return true
            val need = "学校认证要求微信环境，App 内无法完成；请先在「我的」登录学校账号并勾选记住密码"
            ctx.callbacks.post { if (view != null && ctx.web === view) ctx.finish(issueJson("login_required", need), need, true) }
            return true
        }
        if (ctx.allowed(target)) return false
        val blocked = (target.scheme?.plus("://") ?: "") + target.host.orEmpty()
        ctx.callbacks.post { if (view != null && ctx.web === view) ctx.finish(null,
            "电费页面跳转到了无法打开的地址（$blocked）", false) }
        return true
    }

    override fun onHttpError(request: WebResourceRequest, status: Int) {
        if (powerLoggingIn) { ctx.schedule(); return }
        ctx.finish(null, if (status == 403) "电费页面拒绝了本次访问（HTTP 403），请稍后重试"
            else "电费页面加载失败（HTTP $status）", false)
    }

    override fun onReceivedError(request: WebResourceRequest, error: WebResourceError) {
        val where = request.url?.let { it.host.toString() }.orEmpty()
        if (powerLoggingIn && error.errorCode == WebViewClient.ERROR_UNKNOWN) return
        val detail = "无法连接电费服务（" + where + "，" + networkErrorText(error.errorCode) + "）"
        ctx.finish(null, detail, false)
    }

    override fun onRendererGone(detail: RenderProcessGoneDetail): String = "电费页面已中断，请重试"

    override fun onExpired(browser: WebView, due: Long): Boolean {
        val issue = if (powerLoggingIn) "自动登录未完成，请手动登录学校账号后重试" else "电费查询超时，请稍后重试"
        ctx.finish(null, issue, false)
        ctx.debug("watchdog expired kind=${ctx.kind}")
        return true
    }

    override fun onClosed() = Unit

    override fun submittedForFinish(): Long = submitted

    private fun readPowerPage(u: Uri, path: String, current: Int) {
        val browser = ctx.web ?: return
        val full = u.toString()
        if (full != powerLastUrl) {
            powerLastUrl = full
            ctx.powerLog("page " + u.host + path)
        }
        val site = u.host
        if (site == SyncContext.SCHOOL_AUTH_HOST) {
            if (maintainPowerLogin(current)) return
            val need = "请先在「我的」登录学校账号并勾选记住密码，电费才能自动查询"
            ctx.finish(issueJson("login_required", need), need, true)
            return
        }
        if (site != SyncContext.POWER_HOST || !path.endsWith(POWER_READ_SUFFIX)) { ctx.schedule(); return }
        if (!powerInjected) {
            powerInjected = true
            browser.evaluateJavascript("window.__nynuPower=null;(" + powerReader + ")(" + powerParams + ")" +
                ".then(function(v){window.__nynuPower=v})" +
                ".catch(function(){window.__nynuPower={code:'upstream',error:'读取电费失败'}});void 0") {
                if (current == ctx.generation) ctx.schedule()
            }
            return
        }
        browser.evaluateJavascript("window.__nynuPower") { value ->
            if (current != ctx.generation || ctx.expired()) return@evaluateJavascript
            val reply = PowerReadContract.decodeOfficial(powerMode, powerParams, value)
            if (reply.waiting) { ctx.schedule(); return@evaluateJavascript }
            if (!reply.auth || !beginPowerLogin()) ctx.finish(reply.data, reply.issue, reply.auth)
        }
    }

    private fun maintainPowerLogin(current: Int): Boolean {
        if (!powerLoggingIn) {
            if (hasSchoolTicket()) { ctx.schedule(); return true }
            return beginPowerLogin()
        }
        if (submitted != 0L && newPowerTicket()) {
            goToPowerPage()
            return true
        }
        if (submitted == 0L) {
            submitPowerCredentials(current)
            return true
        }
        ctx.schedule()
        return true
    }

    private fun newPowerTicket(): Boolean =
        schoolTicket()?.let { it != originalPowerTicket } ?: false

    private fun goToPowerPage() {
        if (!powerLoggingIn) return
        val loading = ctx.web ?: return
        powerLoggingIn = false
        originalPowerTicket = null
        submitted = 0L
        powerSubmitTries = 0
        ctx.powerLog("ticket ready → back to power page")
        loading.settings.userAgentString = SyncContext.POWER_UA
        ctx.callbacks.post { if (ctx.web === loading) loading.loadUrl(SyncContext.POWER_ENTRY) }
    }

    private fun beginPowerLogin(): Boolean {
        if (powerLoggingIn) return true
        if (powerAuthTried) return false
        powerAuthTried = true
        val loading = ctx.web ?: return false
        val vault = ctx.events.schoolVault()
        if ((vault.status() and 2) == 0) return false
        val pair = vault.read() ?: return false
        try {
            val savedOwner = pair.getOrNull(0) ?: return false
            val savedSecret = pair.getOrNull(1).orEmpty()
            if (PowerLoginReusePolicy.source(
                    hasWebViewSession = false,
                    requestedAccount = ctx.requestedAccount,
                    savedOwner = savedOwner,
                    savedSecret = savedSecret,
                ) != PowerLoginReusePolicy.Source.SavedAccount
            ) return false
            ctx.account = savedOwner
            ctx.password = savedSecret
        } finally {
            java.util.Arrays.fill(pair, null)
        }
        if (ctx.account.isEmpty() || ctx.password.isEmpty()) return false
        powerLoggingIn = true
        originalPowerTicket = schoolTicket()
        ctx.timers.deadline = SystemClock.elapsedRealtime() + POWER_LOGIN_LIMIT
        ctx.armWatchdog()
        loading.settings.userAgentString = SyncContext.DESKTOP_UA
        ctx.callbacks.post { if (ctx.web === loading) loading.loadUrl(SyncContext.SCHOOL_LOGIN + "?renew=true") }
        return true
    }

    private fun submitPowerCredentials(current: Int) {
        if (submitting) return
        val browser = ctx.web ?: return
        if (++powerSubmitTries > 12) {
            ctx.finish(null, "自动登录未完成，请手动登录学校账号后重试", true)
            return
        }
        try {
            val params = JSONObject().put("kind", "account")
                .put("account", ctx.account).put("password", ctx.password).put("fromVault", true)
            submitting = true
            browser.evaluateJavascript("(${ctx.submit})($params)") { value ->
                ctx.debug("accountForm submitted=" + (value == "true"))
                submitting = false
                if (ctx.expired()) return@evaluateJavascript
                if (value == "true") {
                    submitted = SystemClock.elapsedRealtime()
                    ctx.account = ""
                    ctx.password = ""
                }
                if (current == ctx.generation) ctx.schedule()
            }
        } catch (_: Exception) {
            ctx.finish(null, "无法连接认证服务", false)
        }
    }

    companion object {
        private const val POWER_LIMIT: Long = 60_000
        private const val POWER_LOGIN_LIMIT: Long = 90_000
        private const val POWER_READ_SUFFIX = "/member/power"
        private const val POWER_COMPANION_DOMAIN = "weixin.qq.com"
        private const val POWER_COMPANION_WORK_DOMAIN = "work.weixin.qq.com"
        private val schoolTicketSources = arrayOf("https://authserver.nynu.edu.cn/authserver/",
                "https://authserver.nynu.edu.cn/")
        private const val schoolTicketPrefix = "CASTGC="

        private fun hasSchoolTicket() = schoolTicket() != null

        private fun schoolTicket(): String? {
            val cookies = android.webkit.CookieManager.getInstance()
            for (url in schoolTicketSources) {
                val value = cookies.getCookie(url) ?: continue
                for (cookie in value.split(';')) {
                    val entry = cookie.trim { it <= ' ' }
                    if (entry.startsWith(schoolTicketPrefix) && entry.length > schoolTicketPrefix.length) return entry
                }
            }
            return null
        }

        private fun networkErrorText(code: Int): String = when (code) {
            WebViewClient.ERROR_HOST_LOOKUP -> "域名解析失败"
            WebViewClient.ERROR_CONNECT -> "连接被拒绝"
            WebViewClient.ERROR_TIMEOUT -> "连接超时"
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "HTTPS 握手失败"
            WebViewClient.ERROR_UNSUPPORTED_SCHEME -> "不支持的协议"
            WebViewClient.ERROR_REDIRECT_LOOP -> "重定向循环"
            WebViewClient.ERROR_IO -> "读写中断"
            WebViewClient.ERROR_UNKNOWN -> "网络中断"
            else -> "网络错误 $code"
        }

        private fun issueJson(code: String, message: String): JSONObject? = try {
            JSONObject().put("code", code).put("error", message)
        } catch (_: Exception) { null }
    }
}
