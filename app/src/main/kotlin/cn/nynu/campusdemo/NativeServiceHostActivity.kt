package cn.nynu.campusdemo

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import java.util.function.Predicate
import java.util.concurrent.Executors
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONException

/** The services that start before the local view is mounted. No official request policy here. */
internal abstract class NativeServiceHostActivity<Bridge : Any> : HostViewActivity<Bridge>(), AccountSync.Host, LibrarySync.Host {
    @JvmField protected val reportExecutor = Executors.newSingleThreadExecutor()
    private val inboxHost = HostLearningInbox<WebView, LearningInbox>(Consumer(LearningInbox::close))
    @JvmField protected var clearingSession = false
    private var vaults: ServiceHostVaults? = null
    private val libraryRead = HostAccountReadLifetime(LibrarySync::start, LibrarySync::close)
    private val trajectoryRead = HostTrajectoryRead<WebView, TrajectorySync>(
        Consumer(TrajectorySync::start), Consumer(TrajectorySync::close),
    )
    private val pageReadReply = HostPageReadReply(
        Consumer(::runOnUiThread), BooleanSupplier { allowsServiceCallback() }, Supplier { screen },
        BooleanSupplier { !isDestroyed && !isFinishing }, BiConsumer<WebView, String> { page, script ->
            page.evaluateJavascript(script, null)
        },
    )
    @JvmField protected val dormPower = DormPowerBridge(pageReadReply)
    protected fun startHostedLibraryRead(read: LibrarySync) = libraryRead.start(read)
    protected fun hasHostedLibraryRead() = libraryRead.current != null
    protected fun closeHostedLibraryRead() = libraryRead.close()
    protected fun clearHostedLibraryRead() = libraryRead.clear()
    protected fun closeAndClearHostedLibraryRead() = libraryRead.closeAndClear()
    override fun libraryReadAbandoned(source: LibrarySync) {
        if (libraryRead.current === source) libraryRead.clear()
    }
    override fun allowsLibraryReadPrincipal(account: String?): Boolean = true
    override fun nativeLibraryLoanRead(reader: String): LibrarySync.LoanReadLoop? = null
    override fun nativeLibraryRenewAttempt(): BooleanSupplier? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        HostActivityStartup.beforeServices(
            BooleanSupplier { nativeHost() },
            Runnable { AccountSync.warmCampusProbe(this) },
            BooleanSupplier { (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 },
            Supplier { packageName },
            Runnable {
                WebView.setWebContentsDebuggingEnabled(true)
                AccountSync.debugLogging = true
                Log.d("NYNU-SYNC", "debug logging on (debuggable build)")
            },
            Runnable { HostWindowAppearance.restore(getPreferences(MODE_PRIVATE)) { window } },
        )
        startHostedCampusNetwork(CampusNetwork.Reply(::deliverHostedServiceResult))
        vaults = ServiceHostVaults(this)
        mountLocalHost(Runnable(::openMainPage))
    }

    public abstract override fun allowsServiceCallback(): Boolean
    abstract override fun schoolVault(): LearningVault

    protected abstract fun createHostedMainBridge(): Bridge
    protected open fun configureServiceView(view: WebView) = Unit
    protected open fun serviceReady(view: WebView) = Unit

    protected fun openMainPage() =
        openHostedMainPage(Supplier(::createHostedMainBridge), Consumer(::serviceReady),
            RendererExit(::restoreHostedMainPage), Runnable { configureServiceView(checkNotNull(screen)) })

    private fun restoreHostedMainPage(view: WebView, crashed: Boolean) =
        restoreLocalHost(view, crashed, Supplier(::hostedAccountReadKind),
            Runnable { releaseInterruptedHostedAccountRead(Runnable(::clearHostedTrajectory)) },
            Runnable(::openMainPage))

    override fun onDestroy() {
        disposeLocalHost(Runnable(inboxHost::dispose), reportExecutor, Runnable {
                closeHostedAccountRead()
                closeHostedLibraryRead()
                clearHostedTrajectory()
                closeHostedCampusNetwork()
            })
        super.onDestroy()
    }

    protected fun checkHostedLearningInbox(bridge: Bridge, seenJson: String?) {
        inboxHost.request(seenJson, Consumer(::runOnUiThread), Supplier { screen },
            Predicate { page ->
                page === screen && mainBridge === bridge && !isDestroyed && !isFinishing &&
                    allowsServiceCallback() && isHostedMainPage(page)
            },
            Supplier { LearningInbox(this, checkNotNull(root)) },
            HostLearningInbox.Read { reader, result, seen -> reader.read(Consumer(result::accept), seen) },
            BiConsumer { page, script -> page.evaluateJavascript(script, null) })
    }

    final override fun legacyPowerDiagnosticMode(): Boolean = !nativeHost()

    @Throws(Exception::class)
    protected fun startDormRead(request: String, kind: String, requestParams: String, schoolAccount: String?) {
        val account = schoolAccount?.takeIf(schoolId::matches).orEmpty()
        startHostedAccountRead(AccountSync(this, checkNotNull(root), this, "power", account, "",
            SystemClock.elapsedRealtime(), "", false, false, kind, requestParams, request))
    }

    protected fun connectHostedAccount(
        kind: String?, account: String?, password: String?, homeworkScope: String?,
        remember: Boolean, manualSaved: Boolean,
    ) {
        val loginStarted = SystemClock.elapsedRealtime()
        runOnUiThread {
            val page = screen ?: return@runOnUiThread
            if (!isHostedMainPage(page)) return@runOnUiThread
            if (hasHostedAccountRead() || clearingSession) {
                if (kind == "curriculum" || kind == "classroom") {
                    page.evaluateJavascript("window.accountResult(null,\"其他校园数据正在同步，请稍后检索\",false)", null)
                }
                return@runOnUiThread
            }
            if (kind == null || kind !in accountKinds) return@runOnUiThread
            if (kind == "classroom" && (homeworkScope == null || homeworkScope.length > 1024)) {
                syncComplete(null, "空教室查询条件有误", false)
                return@runOnUiThread
            }
            try {
                pageRecovery.clearInterrupted()
                var user = account
                var secret = password
                if (kind == "account" && manualSaved) {
                    val pair = schoolVault().read()
                    if (pair == null || (account!!.isNotEmpty() && !account.equals(pair[0], ignoreCase = true))) {
                        if (pair != null) java.util.Arrays.fill(pair, null)
                        syncComplete(null, "当前学校账号没有匹配的已保存凭据，请手动登录", true)
                        return@runOnUiThread
                    }
                    user = pair[0]
                    secret = pair[1]
                    java.util.Arrays.fill(pair, null)
                }
                startHostedAccountRead(AccountSync(this, checkNotNull(root), this, kind, user!!, secret!!,
                    loginStarted, homeworkScope, remember, manualSaved))
            } catch (_: Exception) {
                closeHostedAccountRead()
                syncComplete(null, "暂时无法启动同步", false)
            }
        }
    }

    protected fun logoutHostedAccount(scope: String?) {
        runOnUiThread {
            if (!isHostedMainPage(screen) || clearingSession || (scope != "all" && scope != "school")) return@runOnUiThread
            if (hasHostedAccountRead()) {
                AccountSync.debug("logout cancels running sync " + hostedAccountReadKind())
                closeAndClearHostedAccountRead()
            }
            clearingSession = true
            AccountSync.debug("logout start scope=" + scope)
            val cookies = CookieManager.getInstance()
            val complete = Runnable {
                cookies.flush()
                getPreferences(MODE_PRIVATE).edit().remove("confirmedSchoolAccount").apply()
                clearingSession = false
                if (!isDestroyed && !isFinishing) screen?.evaluateJavascript("window.accountResult({cleared:true},'',false)", null)
            }
            Handler(Looper.getMainLooper()).postDelayed({
                if (clearingSession) {
                    AccountSync.debug("logout watchdog: clearing still true after 6s, unlocking")
                    clearingSession = false
                    complete.run()
                }
            }, 6000L)
            if (!schoolVault().forget()) {
                clearingSession = false
                syncComplete(null, "未能删除本机保存的学校凭据，请重试", false)
                return@runOnUiThread
            }
            AccountSync.debug("vault forgotten, clearing cookies")
            if (scope == "all") {
                AccountSync.debug("logout all: forgetting learning vault")
                if (!learningVault().forget()) {
                    clearingSession = false
                    syncComplete(null, "未能删除本机保存的学习通凭据，请重试", false)
                    return@runOnUiThread
                }
                cookies.removeAllCookies {
                    AccountSync.debug("logout all: cookies removed")
                    complete.run()
                }
            } else AccountSync.clearSchoolSession { AccountSync.clearCampusSession(complete) }
        }
    }

    protected fun allowsHostedReadBridge(bridge: Bridge): Boolean =
        !nativeHost() || (mainBridge === bridge && allowsServiceCallback())

    protected fun dormReadBusy(): Boolean = hasHostedAccountRead() || clearingSession

    protected fun requestNativeDormRefresh(id: String, params: String, owner: String, ownsRequest: BooleanSupplier) {
        val source = mainBridge
        if (!nativeHost() || source == null) {
            powerComplete(id, null, "upstream")
            return
        }
        dormPower.requestNativeRead(
            id, params, BooleanSupplier { allowsHostedReadBridge(source) && currentServicePage() },
            ownsRequest, BooleanSupplier(::dormReadBusy),
            DormPowerBridge.PowerStart { request, mode, body -> startDormRead(request, mode, body, owner) },
            Runnable(::releaseDormRead), DormPowerBridge.PowerProblem(::powerComplete),
        )
    }

    protected fun releaseDormRead() = clearHostedAccountRead()

    protected open fun consumeNativeDormResult(id: String, data: JSONObject?, issue: String?): Boolean = false

    override fun powerComplete(id: String, data: JSONObject?, issue: String?) =
        dormPower.complete(id, data, issue, Runnable(::releaseDormRead), DormPowerBridge.NativeResult(::consumeNativeDormResult))

    override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) =
        finishHostedAccount(Runnable(::clearHostedAccountRead), data, issue, auth)

    override fun syncStage(stage: String) = showHostedAccountStage(stage)

    override fun syncStep(detail: String) = showHostedAccountStep(detail)

    override fun syncAuthenticated(identity: JSONObject?) = publishHostedAccountIdentity(identity)

    override fun showLearningVerification(visible: Boolean) = showHostedVerification(visible)

    override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
        val power = kind == "power"
        recoverSiblingRenderer(BooleanSupplier { ownsHostedAccountRead(sender) }, kind, power, Runnable {
            if (power) {
                val id = dormPower.currentPower()
                clearHostedAccountRead()
                powerComplete(id, ReadOnlyWebReply.dormIssue("upstream", message), message)
            } else {
                syncComplete(null, message, false)
            }
        }, BooleanSupplier(::hasHostedAccountRead))
    }

    @Throws(Exception::class)
    protected open fun readDailyWaterSpend(session: String): JSONObject = IlifeReadApi.live.todaySpend(session)

    protected open fun usesNativeReadBacklog(module: String, operation: String): Boolean = false
    protected open fun dispatchNativeRead(
        module: String, operation: String, source: BooleanSupplier, task: Runnable, busy: Runnable,
    ): Boolean = false
    final override fun cancelServiceVerification(): Boolean = cancelHostedAccountVerification()

    override fun resolveApprovedCameraFallback(): Array<Uri>? =
        HostExternalIntents.cameraFallbackUri(this)?.let { arrayOf(it) }

    override fun ownsPickerPage(origin: WebView): Boolean =
        origin === screen && !isDestroyed && !isFinishing && isHostedMainPage(origin)

    protected fun requestDormReading(id: String, params: String, owner: String) {
        val bridge = mainBridge
        if (nativeHost() && bridge != null) requestHostedDormReading(bridge, id, "read", params, owner)
        else powerComplete(id, null, "upstream")
    }

    private fun requestHostedDormReading(bridge: Bridge, id: String?, mode: String?, params: String?, schoolAccount: String?) {
        dormPower.request(id, mode, params, BooleanSupplier { allowsHostedReadBridge(bridge) && currentServicePage() },
            BooleanSupplier(::dormReadBusy),
            DormPowerBridge.PowerStart { request, kind, body -> startDormRead(request, kind, body, schoolAccount) },
            Runnable(::releaseDormRead), DormPowerBridge.PowerProblem(::powerComplete))
    }

    protected fun currentServicePage(): Boolean = !isDestroyed && isHostedMainPage(screen)

    /** Generic local-page service routes; Mimi no longer uses this JavaScript channel. */
    protected fun enqueueHostedServiceRequest(bridge: Bridge, id: String?, operation: String?, body: String?) {
        if (id == null || body == null || operation == null ||
            !CompatibilityServiceCommands.allowed(operation)) return
        val source = screen ?: return
        runOnUiThread {
            if (mainBridge !== bridge || source !== screen || !currentServicePage() ||
                !allowsServiceCallback()) return@runOnUiThread
            hostedCampusNetwork()?.request(id, operation, body)
        }
    }

    protected fun requestHostedTrajectory(id: String?, account: String?, ownsBridge: BooleanSupplier) {
        if (id == null || !readId.matches(id) || account == null || !schoolId.matches(account)) return
        runOnUiThread {
            val page = screen ?: return@runOnUiThread
            if (isDestroyed || isFinishing || !ownsBridge.asBoolean || !isHostedMainPage(page)) return@runOnUiThread
            trajectoryRead.open(page, id,
                { completion -> TrajectorySync(this, checkNotNull(root), hostedSchoolVault(), account,
                    BiConsumer(completion::completed)) },
                ::deliverHostedTrajectory)
        }
    }

    protected fun cancelHostedTrajectory(id: String?, ownsBridge: BooleanSupplier) {
        if (id.isNullOrEmpty()) return
        runOnUiThread { if (ownsBridge.asBoolean) trajectoryRead.cancel(id) }
    }

    protected fun clearHostedTrajectory() = trajectoryRead.clear()

    private fun deliverHostedTrajectory(origin: WebView, id: String, rows: String?, error: String?) {
        if (!allowsServiceCallback() || origin !== screen || isDestroyed || isFinishing ||
            !isHostedMainPage(origin)) return
        origin.evaluateJavascript(HostTrajectoryRead.script(id, rows, error), null)
    }

    protected fun deliverHostedServiceResult(id: String?, data: JSONObject?, error: String?) {
        runOnUiThread {
            val page = screen ?: return@runOnUiThread
            if (!isDestroyed && isHostedMainPage(page)) {
                page.evaluateJavascript("window.serviceResult(${JSONObject.quote(id)},${data ?: "null"},${JSONObject.quote(error)})", null)
            }
        }
    }

    override fun librarySilentResult(id: String, renew: Boolean, data: JSONObject?, issue: String?) {
        closeAndClearHostedLibraryRead()
        runOnUiThread {
            if (!allowsServiceCallback() || isDestroyed || isFinishing) return@runOnUiThread
            val page = screen ?: return@runOnUiThread
            val script = if (renew) "window.libraryPersonalRenewResult?.(${JSONObject.quote(id)},${data ?: "null"})"
                else HostLibraryReadReply.silentRead(id, data, issue)
            page.evaluateJavascript(script, null)
        }
    }

    protected fun requestHostedLibraryPersonalRead(bridge: Bridge, id: String?) {
        if (id == null || !readId.matches(id)) return
        runOnUiThread {
            if (!allowsHostedReadBridge(bridge) || isDestroyed || isFinishing || screen == null ||
                hasHostedLibraryRead()) return@runOnUiThread
            try {
                val ownership = if (nativeHost()) BooleanSupplier { allowsHostedReadBridge(bridge) } else null
                startHostedLibraryRead(LibrarySync(this, this, checkNotNull(root), id, "", false, ownership))
            } catch (_: Exception) {
                clearHostedLibraryRead()
                librarySilentResult(id, false, null, "response")
            }
        }
    }

    protected fun requestHostedLibraryPersonalRenewal(id: String?, idsJson: String?) {
        if (id == null || !readId.matches(id) || idsJson == null || idsJson.length > 4096) return
        val parsed = try { JSONArray(idsJson) } catch (_: JSONException) { return }
        if (parsed.length() !in 1..20) return
        for (index in 0 until parsed.length()) {
            val item = parsed.opt(index)
            if (item !is String || item.isEmpty() || item.length > 128) return
        }
        val ids = parsed.toString()
        runOnUiThread {
            if (isDestroyed || isFinishing || screen == null || hasHostedLibraryRead()) return@runOnUiThread
            try {
                startHostedLibraryRead(LibrarySync(this, this, checkNotNull(root), id, ids, true))
            } catch (_: Exception) {
                clearHostedLibraryRead()
                librarySilentResult(id, true, null, "response")
            }
        }
    }

    protected fun openHostedLibraryLogin(bridge: Bridge) {
        runOnUiThread {
            if (allowsHostedReadBridge(bridge) && !isDestroyed && !isFinishing && isHostedMainPage(screen)) {
                startActivity(Intent(this, LibraryLoginActivity::class.java))
            }
        }
    }



    protected fun setHostedBarTheme(light: Boolean) =
        HostBrowserUi.changeBarTheme(this, light, BooleanSupplier { isHostedMainPage(screen) })

    protected fun openHostedProjectRepository() =
        HostViewPresentation.openProjectRepository(this, BooleanSupplier { !isDestroyed && isHostedMainPage(screen) })

    protected fun pinHostedScheduleWidget(bridge: Bridge, kind: String?) {
        HostWidgetEvents.pin(Consumer(::runOnUiThread),
            BooleanSupplier { mainBridge === bridge && !isDestroyed && isHostedMainPage(screen) },
            BooleanSupplier { CampusWidget.requestPin(this, kind) },
            Runnable { Toast.makeText(this, "请长按桌面空白处，在小组件列表中选择南师一览", Toast.LENGTH_LONG).show() })
    }

    private fun hostedVaultFor(bridge: Bridge, provider: String?): LearningVault? {
        if (mainBridge !== bridge) return null
        return when (provider) {
            "learning" -> hostedLearningVault()
            "school" -> hostedSchoolVault()
            else -> null
        }
    }

    protected fun hostedCredentialStatus(bridge: Bridge, provider: String) =
        hostedVaultFor(bridge, provider)?.status() ?: 0

    protected fun forgetHostedCredentials(bridge: Bridge, provider: String): Boolean =
        hostedVaultFor(bridge, provider)?.forget() == true

    protected fun resumeHostedSavedLogin(bridge: Bridge, provider: String?): Boolean =
        hostedVaultFor(bridge, provider)?.setAuto(true) == true

    protected fun enableHostedCredentialRemember(bridge: Bridge, provider: String?): Boolean =
        hostedVaultFor(bridge, provider)?.enableRemember() == true

    protected fun confirmedHostedSchoolAccount(bridge: Bridge): String? =
        if (mainBridge === bridge) getPreferences(MODE_PRIVATE).getString("confirmedSchoolAccount", "") else ""

    protected fun hostedLearningVault(): LearningVault? = vaults?.learning
    protected fun hostedSchoolVault(): LearningVault? = vaults?.school
    protected fun hostedIlifeVault(): LearningVault? = vaults?.ilife
    protected fun hostedUjingVault(): LearningVault? = vaults?.ujing
    override fun clearSchoolPassword(): Boolean = vaults?.clearSchoolPassword() == true

    /** Existing JavaScript names for already-migrated actions; no extra bridge is registered. */
    internal class KotlinPageBridge(private val host: NativeServiceHostActivity<KotlinPageBridge>) :
        LocalPageBridge<KotlinPageBridge>(host) {
        override fun identity() = this

        @android.webkit.JavascriptInterface
        fun openAlipay(link: String?): Boolean {
            if (link == null || link.length > 8192 || !link.startsWith("alipays://")) return false
            return try {
                val uri = android.net.Uri.parse(link)
                val appId = uri.getQueryParameter("appId")
                val page = uri.getQueryParameter("page")
                val h5 = uri.getQueryParameter("url")
                val said = uri.getQueryParameter("saId")
                val qr = uri.getQueryParameter("qrcode")
                fun allowedH5(value: String?): Boolean {
                    if (value == null) return false
                    val target = android.net.Uri.parse(value)
                    return "https".equals(target.scheme, ignoreCase = true) &&
                        "h5.qiekj.com".equals(target.host, ignoreCase = true) && target.path == "/skip"
                }
                val miniProgram = appId == "2021006136615166" && page == "pages/skip/skip"
                val h5Page = appId == "20000067" && allowedH5(h5)
                val scannedQr = said == "10000007" && allowedH5(qr)
                val scanner = appId == "10000007" && page == null && qr == null && said == null
                if (!"alipays".equals(uri.scheme, ignoreCase = true) ||
                    !"platformapi".equals(uri.host, ignoreCase = true) || uri.path != "/startapp" ||
                    !(miniProgram || h5Page || scannedQr || scanner)) return false
                host.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    .setPackage("com.eg.android.AlipayGphone")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (failure: RuntimeException) {
                if (failure !is android.content.ActivityNotFoundException &&
                    failure !is SecurityException && failure !is IllegalArgumentException) throw failure
                android.widget.Toast.makeText(host, "未安装支付宝或无法打开", android.widget.Toast.LENGTH_SHORT).show()
                false
            }
        }

        @android.webkit.JavascriptInterface
        fun installUpdate(id: String?) {
            HostMainCallbacks.postPageAction(!host.nativeHost(), host::runOnUiThread, host::currentServicePage) {
                if (id != null) host.existingHostedCampusNetwork()?.install(id)
            }
        }

        @android.webkit.JavascriptInterface
        fun cancelStatistics() {
            host.runOnUiThread { host.existingHostedCampusNetwork()?.cancelStats() }
        }

        @Suppress("DEPRECATION")
        @android.webkit.JavascriptInterface
        fun reportError(payload: String?) {
            if (host.mainBridge !== this) return
            host.reportExecutor.execute {
                try {
                    val origin = host.getString(R.string.campus_service_origin)
                    if (origin.trim { it <= ' ' }.isEmpty()) return@execute
                    val info = host.packageManager.getPackageInfo(host.packageName, 0)
                    val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                    val body = JSONObject(payload ?: "{}")
                    body.put("version", info.versionName ?: "null")
                    body.put("version_code", code)
                    body.put("device", android.provider.Settings.Secure.getString(
                        host.contentResolver, android.provider.Settings.Secure.ANDROID_ID))
                    if (body.toString().toByteArray(Charsets.UTF_8).size > 30000) return@execute
                    val connection = Http.open("POST", origin + "/v1/error-report", 8000, 12000,
                        mapOf("X-NYNU-Version" to code.toString()))
                    try {
                        Http.writeJson(connection, body.toString())
                        connection.responseCode
                    } finally {
                        connection.disconnect()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    internal abstract class LocalPageBridge<Bridge : Any>(
        private val owner: NativeServiceHostActivity<Bridge>,
    ) {
        protected abstract fun identity(): Bridge

        // Suggestions still use this existing installation token; no media action accompanies it.
        @JavascriptInterface fun bindingToken(): String = CatInstallationBinding.from(owner)

        @JavascriptInterface fun homeworkForegroundOpenedAt(): Long = owner.homeworkForeground.opened()
        @JavascriptInterface fun claimHomeworkSweepForOpen(openedAt: Long): Boolean = owner.homeworkForeground.claim(openedAt)
        @JavascriptInterface fun restoringAfterRendererExit(): Boolean = owner.pageRecovery.isRestoring()
        @JavascriptInterface fun systemDark(): Boolean =
            HostWindowAppearance.systemDark(owner.resources.configuration.uiMode)
        @JavascriptInterface fun appVersion(): String = owner.hostedCampusNetwork()?.version().orEmpty()
        @JavascriptInterface fun serviceConfigured(): Boolean = owner.hostedCampusNetwork()?.configured() == true
        @JavascriptInterface fun powerQuery(id: String?, mode: String?, params: String?, schoolAccount: String?) =
            owner.requestHostedDormReading(identity(), id, mode, params, schoolAccount)

        @JavascriptInterface fun checkLearningInbox(seenJson: String?) = owner.checkHostedLearningInbox(identity(), seenJson)
        @JavascriptInterface fun setBarTheme(light: Boolean) = owner.setHostedBarTheme(light)
        @JavascriptInterface fun openProjectRepository() = owner.openHostedProjectRepository()
        @JavascriptInterface fun serviceRequest(id: String?, operation: String?, body: String?) =
            owner.enqueueHostedServiceRequest(identity(), id, operation, body)

        @JavascriptInterface fun pinScheduleWidget(kind: String?) = owner.pinHostedScheduleWidget(identity(), kind)
        @JavascriptInterface fun learningCredentialStatus(): Int = owner.hostedCredentialStatus(identity(), "learning")
        @JavascriptInterface fun forgetLearningCredentials(): Boolean = owner.forgetHostedCredentials(identity(), "learning")
        @JavascriptInterface fun confirmedSchoolAccount(): String? = owner.confirmedHostedSchoolAccount(identity())
        @JavascriptInterface fun schoolCredentialStatus(): Int = owner.hostedCredentialStatus(identity(), "school")
        @JavascriptInterface fun resumeSavedLogin(provider: String?): Boolean = owner.resumeHostedSavedLogin(identity(), provider)
        @JavascriptInterface fun enableCredentialRemember(provider: String?): Boolean =
            owner.enableHostedCredentialRemember(identity(), provider)
        @JavascriptInterface fun forgetSchoolCredentials(): Boolean = owner.forgetHostedCredentials(identity(), "school")

        @JavascriptInterface
        fun connect(kind: String?, account: String?, password: String?, homeworkScope: String?, remember: Boolean, manualSaved: Boolean) =
            owner.connectHostedAccount(kind, account, password, homeworkScope, remember, manualSaved)
        @JavascriptInterface fun libraryPersonalSync(id: String?) = owner.requestHostedLibraryPersonalRead(identity(), id)
        @JavascriptInterface fun libraryPersonalRenew(id: String?, idsJson: String?) = owner.requestHostedLibraryPersonalRenewal(id, idsJson)
        @JavascriptInterface fun verifyLibraryLogin() = owner.openHostedLibraryLogin(identity())
        @JavascriptInterface fun logout(scope: String?) = owner.logoutHostedAccount(scope)
    }

    private companion object {
        val readId = Regex("[A-Za-z0-9_-]{1,64}")
        val schoolId = Regex("[A-Za-z0-9-]{4,40}")
        val accountKinds = setOf("account", "chaoxing", "grades", "curriculum", "school-cookie", "learning-cookie", "classroom")
    }
}

internal typealias LegacyServicePageBridge = NativeServiceHostActivity.KotlinPageBridge
