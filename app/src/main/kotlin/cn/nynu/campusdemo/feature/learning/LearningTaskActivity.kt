package cn.nynu.campusdemo

import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import cn.nynu.campusdemo.feature.learning.LearningAccountHost
import cn.nynu.campusdemo.feature.learning.LearningAccountMachine
import cn.nynu.campusdemo.feature.learning.LearningAccountResult
import cn.nynu.campusdemo.feature.learning.LearningAccountScreen
import cn.nynu.campusdemo.feature.learning.LearningAccountScreenActions
import cn.nynu.campusdemo.feature.learning.LearningAccountState
import cn.nynu.campusdemo.feature.learning.LearningVaultCredentialStore
import cn.nynu.campusdemo.feature.learning.isLearningAccountCommand
import cn.nynu.campusdemo.feature.learning.learningAccountConnectedState
import cn.nynu.campusdemo.feature.learning.learningAccountLoginOptions
import cn.nynu.campusdemo.feature.learning.learningAccountSession
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.feature.learning.LEARNING_CACHE
import cn.nynu.campusdemo.feature.learning.LEARNING_IDENTITY_LEASE
import cn.nynu.campusdemo.feature.learning.LEARNING_PRINCIPAL
import cn.nynu.campusdemo.feature.learning.LearningCacheLease
import cn.nynu.campusdemo.feature.learning.LearningLocalResume
import cn.nynu.campusdemo.feature.learning.LearningManualMode
import cn.nynu.campusdemo.feature.learning.LearningManualRead
import cn.nynu.campusdemo.feature.learning.LearningManualReply
import cn.nynu.campusdemo.feature.learning.LearningPicker
import cn.nynu.campusdemo.feature.learning.LearningSnapshotVersion
import cn.nynu.campusdemo.feature.learning.LearningTerm
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.learning.NativeLearningLinks
import cn.nynu.campusdemo.common.NativeTasks
import cn.nynu.campusdemo.designsystem.ServiceTheme
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.feature.learning.renderTasks
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.feature.learning.activeLearningTerm
import cn.nynu.campusdemo.core.model.campusDay
import cn.nynu.campusdemo.feature.learning.learningLoginPending
import cn.nynu.campusdemo.feature.learning.scopedLearningState
import cn.nynu.campusdemo.feature.learning.learningCachePrincipalMatches
import cn.nynu.campusdemo.feature.learning.learningAuthRestored
import cn.nynu.campusdemo.feature.learning.launchLearningRefresh
import cn.nynu.campusdemo.feature.learning.checkLearningSession
import cn.nynu.campusdemo.feature.learning.markManualLearningLoginRequired
import cn.nynu.campusdemo.feature.learning.publishLearningCache
import cn.nynu.campusdemo.feature.learning.appLearningReads
import cn.nynu.campusdemo.feature.learning.fetchManualLearning
import cn.nynu.campusdemo.feature.learning.manualLearningNeedsLogin
import cn.nynu.campusdemo.feature.learning.learningChoices
import cn.nynu.campusdemo.feature.learning.learningPick
import cn.nynu.campusdemo.feature.learning.checkedLearningSelection
import cn.nynu.campusdemo.feature.learning.manualLearningResult
import cn.nynu.campusdemo.feature.learning.nativeLearningPick
import cn.nynu.campusdemo.feature.learning.commitLearningPick
import cn.nynu.campusdemo.feature.learning.nativeLearningDashboard
import cn.nynu.campusdemo.host.suppressCampusCloseTransition

internal const val LEARNING_ACCOUNT_DESTINATION = "account"

// A destination survives activity recreation; sync/full/scope are one-shot commands.
internal fun learningStartupCommand(command: String?, restored: Boolean): String? =
    command.takeIf { !restored || it == LEARNING_ACCOUNT_DESTINATION }

/** App-owned learning workflow; WebView is attached only for the official reader or challenge. */
internal class LearningTaskActivity : ComponentActivity() {
    private lateinit var session: LearningTaskSession

    override fun finish() {
        super.finish()
        suppressCampusCloseTransition()
    }

    override fun finishAfterTransition() {
        super.finishAfterTransition()
        suppressCampusCloseTransition()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val overlay = ComposeView(this)
        val command = learningStartupCommand(intent.getStringExtra("command"), savedInstanceState != null)
        session = LearningTaskSession(this, root, overlay, { finish() },
            accountRoot = command == LEARNING_ACCOUNT_DESTINATION)
        overlay.setContent { ServiceTheme { CampusServiceEntrance { session.LearningScreen() } } }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { session.back() }
        lifecycle.addObserver(session)
        session.start(command)
    }
}

/** Shared by the standalone service and the main tab. The tab never starts another activity. */
internal class LearningTaskSession(
    private val activity: ComponentActivity,
    private val root: FrameLayout,
    private val overlay: ComposeView,
    private val finish: () -> Unit,
    private val accountRoot: Boolean = false,
) : androidx.lifecycle.DefaultLifecycleObserver {
    private val prefs by lazy { activity.services() }
    private val applicationContext get() = activity.applicationContext
    private val jobs = CoroutineScope(activity.lifecycleScope.coroutineContext +
        SupervisorJob(activity.lifecycleScope.coroutineContext[Job]))
    private var closed = false
    private var started by mutableStateOf(false)
    private var scope = ""
    private var revision = 0L
    private var term by mutableStateOf<LearningTerm?>(null)
    private var state by mutableStateOf<JSONObject?>(null)
    private var message by mutableStateOf("")
    private var progress by mutableStateOf("")
    private var busy by mutableStateOf(true)
    private var rows by mutableStateOf<JSONArray?>(null)
    private var reader: AccountSync? = null
    private var work: Job? = null
    private val localResume = LearningLocalResume()
    private val version = LearningSnapshotVersion()
    private var authenticationMessage = false
    private var verification by mutableStateOf(false)
    private var accountPage by mutableStateOf(false)
    private var accountState by mutableStateOf(LearningAccountState())
    private var accountProgress by mutableStateOf("")
    private var accountFeedback by mutableStateOf<String?>(null)
    private var accountMachine: LearningAccountMachine? = null
    private var accountHost: LearningAccountHost? = null
    private var accountChecking by mutableStateOf(false)
    private var accountRefresh: Job? = null
    private val accountActions by lazy {
        LearningAccountScreenActions(
            back = { closeAccountPage() },
            editPhone = { value -> accountFeedback = null; accountAct { it.editPhone(value) } },
            editPassword = { value -> accountFeedback = null; accountAct { it.editPassword(value) } },
            setFormRemember = { enabled -> accountFeedback = null; accountAct { it.setFormRemember(enabled) } },
            submit = { accountAct { it.submit() } },
            cancelVerification = { accountAct { it.cancelVerification() } },
            setRemember = { enabled -> accountAct { it.setRemember(enabled) } },
            setAutoRenew = { enabled -> accountAct { it.setAutoRenew(enabled) } },
            forgetPassword = { accountAct { it.forgetPassword() } },
            clearCredentials = { accountAct { it.clearCredentials() } },
            dismissError = { accountAct { it.dismissError() } },
            dismissNotice = { accountAct { it.dismissNotice() } },
            dismissFeedback = { accountFeedback = null },
            refreshStatus = { refreshAccountStatus() },
        )
    }
    private val watcher = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "scope" || key == LEARNING_CACHE || key == LEARNING_IDENTITY_LEASE || key == null) activity.runOnUiThread {
            if (scope.isNotEmpty() && !current()) finish()
            else if (key == LEARNING_CACHE || key == LEARNING_IDENTITY_LEASE || key == null) {
                if (key == LEARNING_IDENTITY_LEASE) {
                    rows = null
                    state = null
                    work?.cancel()
                    reload()
                }
                localResume.changed()
                restoreVisibleCache()
            }
        }
    }

    private fun current() = !closed && !activity.isFinishing && !activity.isDestroyed && scope.isNotEmpty() &&
        revision == NativeExit.gate.revision && prefs.getString("scope", null) == scope && !NativeExit.blocked(activity)

    fun back() {
        when {
            accountPage -> if (accountHost?.cancel() != true) closeAccountPage()
            reader?.cancelVerification() == true -> Unit
            rows != null -> rows = null
            else -> finish()
        }
    }

    fun start(command: String?) {
        if (started || closed) return
        started = true
        prefs.registerOnSharedPreferenceChangeListener(watcher)
        jobs.launch {
            try {
                revision = NativeExit.gate.revision
                val schedule = withContext(Dispatchers.IO) {
                    val store = RoomStore(applicationContext)
                    val owner = store.restore().owner
                    require(validOwner(owner))
                    check(NativeExit.gate.use(revision, { activity.identityPrefs().getBoolean("pendingLogout", false) }, false) {
                        val existing = prefs.getString("scope", null)
                        scope = existing ?: UUID.randomUUID().toString()
                        existing != null || commitInitialScope(scope)
                    })
                    store.cached(owner)
                }
                if (!current()) { finish(); return@launch }
                term = activeLearningTerm(schedule, campusDay())
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "请先登录校园账号，再打开学习通"
            } finally {
                busy = false
                restoreVisibleCache()
            }
            if (current()) when (command) {
                "sync" -> run(LearningManualMode.Sync)
                "full" -> run(LearningManualMode.Full)
                "scope" -> run(LearningManualMode.Courses)
                "login", "manage", "account" -> openAccountPage()
            }
        }
    }

    // The authentication/read lease may not start until the scope is durably written.
    @android.annotation.SuppressLint("UseKtx")
    private fun commitInitialScope(scope: String): Boolean = prefs.edit().putString("scope", scope).commit()

    override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
        localResume.resume()
        restoreVisibleCache()
    }

    override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
        localResume.stop()
        work?.cancel()
    }

    override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) = close()

    fun close() {
        if (closed) return
        closed = true
        jobs.cancel()
        if (!started) return
        prefs.unregisterOnSharedPreferenceChangeListener(watcher)
        work?.cancel()
        accountHost?.close()
        accountHost = null
        accountMachine = null
        reader?.close()
        reader = null
        overlay.visibility = View.VISIBLE
    }

    private fun restoreVisibleCache() {
        if (localResume.drain(current(), busy)) reload()
    }

    private fun reload() {
        val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
        val raw = if (learningLoginPending(identity)) null else prefs.getString(LEARNING_CACHE, null)
        if (!version.observe(raw) && (raw == null || state != null)) return
        val cached = scopedLearningState(raw, scope)?.takeIf {
            learningCachePrincipalMatches(it, prefs.getString(LEARNING_PRINCIPAL, null))
        }
        state = cached
        if (authenticationMessage && learningAuthRestored(cached, scope)) {
            authenticationMessage = false
            message = ""
        }
    }

    private fun action(id: String) {
        when {
            id == "sync" -> run(LearningManualMode.Sync)
            id == "full" -> run(LearningManualMode.Full)
            id == "scope" -> run(LearningManualMode.Courses)
            isLearningAccountCommand(id) -> openAccountPage()
            id == "automatic" -> saveChoices(null)
            id.startsWith("choose:") -> runCatching { JSONArray(id.substringAfter(':')) }.getOrNull()?.let(::saveChoices)

        }
    }

    /**
     * 打开原生学习通登录/管理页（入口：任务页 `login`/`manage` 或直达 `account`）。
     * 页面状态由 `LearningAccountMachine` 持有，官方登录/验证由 `LearningAccountHost` 挂载现有 `AccountSync`；
     * 本 Activity 只负责 native 缓存与生命周期回调（见 feature/learning/LearningAccountHost.kt）。
     */
    private fun openAccountPage() {
        if (!current() || accountPage) return
        if (busy) {
            message = "正在同步学习通，请稍后再试"
            return
        }
        val host = LearningAccountHost(
            activity = activity,
            root = root,
            scopeKey = { scope },
            options = { learningAccountLoginOptions(term?.start ?: campusDay()) },
            current = ::current,
            coroutineScope = jobs,
            onVerification = { visible -> overlay.visibility = if (visible) View.INVISIBLE else View.VISIBLE },
            onProgress = { step -> if (accountPage) accountProgress = step },
            onChanged = {
                if (accountPage) {
                    accountFeedback = null
                    accountState = accountMachine?.state ?: accountState
                }
            },
        )
        accountHost = host
        val machine = LearningAccountMachine(
            host,
            LearningVaultCredentialStore(LearningVault(applicationContext)),
            learningAccountSession(state),
        )
        accountMachine = machine
        accountState = machine.state
        accountProgress = ""
        accountFeedback = null
        accountPage = true
        overlay.visibility = View.VISIBLE
    }

    private fun closeAccountPage() {
        val host = accountHost
        accountHost = null
        accountMachine = null
        accountPage = false
        accountProgress = ""
        accountFeedback = null
        accountChecking = false
        accountRefresh?.cancel()
        accountRefresh = null
        accountState = LearningAccountState()
        overlay.visibility = View.VISIBLE
        runCatching { host?.close() }
        if (accountRoot) finish()
    }

    /** 「刷新登录状态」：轻量核对学习通会话是否仍连通（与「学校统一认证」的刷新按钮对应）。 */
    private fun refreshAccountStatus() {
        val active = accountMachine ?: return
        if (accountChecking || !accountPage || active.state.busy || busy) return
        val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
        if (learningLoginPending(identity)) { accountFeedback = "请重新登录以确认当前学习通账号"; return }
        val cached = scopedLearningState(prefs.getString(LEARNING_CACHE, null), scope)
        if (!learningCachePrincipalMatches(cached, prefs.getString(LEARNING_PRINCIPAL, null))) {
            accountFeedback = "请重新登录以确认当前学习通账号"
            return
        }
        accountChecking = true
        accountProgress = "正在核对学习通登录状态…"
        accountFeedback = null
        launchLearningRefresh(jobs, { accountRefresh = it }) {
            try {
                val result = checkLearningSession(activity, root, scope,
                    learningAccountLoginOptions(term?.start ?: campusDay())) {
                    current() && accountPage && currentLearningIdentity(identity)
                }
                if (!accountPage || accountMachine !== active || !currentLearningIdentity(identity)) return@launchLearningRefresh
                if (result.connected) {
                    markAccountConnected(identity)
                    active.updateSession(learningAccountSession(state))
                    active.showNotice(result.message)
                } else {
                    if (result.authRequired) {
                        save(identity) { base -> markManualLearningLoginRequired(base, scope) }
                        active.updateSession(active.state.session.copy(reauthRequired = true))
                    }
                    accountFeedback = result.message
                }
                accountState = active.state
            } finally {
                if (accountRefresh === currentCoroutineContext()[Job]) {
                    accountRefresh = null
                    accountChecking = false
                    if (accountPage) {
                        accountProgress = ""
                        accountState = accountMachine?.state ?: accountState
                    }
                }
            }
        }
    }

    private fun accountAct(run: (LearningAccountMachine) -> LearningAccountResult) {
        val machine = accountMachine ?: return
        val result = run(machine)
        accountFeedback = (result as? LearningAccountResult.Rejected)?.message
        accountState = machine.state
    }

    /**
     * 登录成功后（catalog 模式只确认登录、不读作业）把当前 scope 的 native 缓存标为 connected/authRequired=false；
     * 保留已有 homework/pick，返回待办后由现有同步流程刷新。CAS 失败时重试一次，仍失败也不改判登录失败。
     */
    private suspend fun markAccountConnected(identity: String?): Boolean {
        repeat(2) {
            if (!current()) return false
            val lease = LearningCacheLease(scope, revision, prefs.getString(LEARNING_CACHE, null), identity)
            val next = learningAccountConnectedState(scopedLearningState(lease.raw, lease.scope), scope)
            val rawNext = next.toString()
            if (activity.publishLearningCache(lease, "scope", rawNext, null)) {
                version.observe(rawNext)
                state = next
                if (learningAuthRestored(next, scope)) {
                    authenticationMessage = false
                    message = ""
                }
                return true
            }
        }
        return false
    }

    private fun run(mode: LearningManualMode) = launchTask { ctx, identity ->
        execute(ctx, mode, identity)
    }

    private fun currentLearningIdentity(identity: String?): Boolean =
        !learningLoginPending(identity) && prefs.getString(LEARNING_IDENTITY_LEASE, null) == identity

    private fun launchTask(action: suspend (LearningTerm, String?) -> Unit) {
        if (busy || !current()) return
        val ctx = term ?: run { message = "当前不在可同步的学期内"; return }
        val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
        if (learningLoginPending(identity)) { message = "请重新登录以确认当前学习通账号"; return }
        val cached = scopedLearningState(prefs.getString(LEARNING_CACHE, null), scope)
        if (!learningCachePrincipalMatches(cached, prefs.getString(LEARNING_PRINCIPAL, null))) {
            message = "请重新登录以确认当前学习通账号"
            return
        }
        busy = true
        message = ""
        authenticationMessage = false
        work = jobs.launch {
            try { appLearningReads.manual { if (current() && currentLearningIdentity(identity)) action(ctx, identity) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (current()) message = "数据暂不可用，已保留上次同步结果"
            } finally {
                busy = false
                progress = ""
                if (!closed && !activity.isDestroyed) overlay.visibility = View.VISIBLE
                restoreVisibleCache()
            }
        }
    }

    private suspend fun execute(ctx: LearningTerm, mode: LearningManualMode, identity: String?) {
        reload()
        val received = when (val fetched = fetchManualLearning(state, ctx, mode,
            { current() && currentLearningIdentity(identity) && CampusClock.week(ctx.start, campusDay()) != null }, ::read)) {
            LearningManualRead.Inactive -> return
            LearningManualRead.NoSelection -> { message = "未选课程，未发起作业查询"; return }
            is LearningManualRead.Received -> fetched
        }
        if (!currentLearningIdentity(identity)) return
        val result = received.result
        val data = result.data
        val resultError = result.error
        if (data == null || !resultError.isNullOrBlank() || result.auth) {
            val needsLogin = manualLearningNeedsLogin(result)
            if (needsLogin) save(identity) { base -> markManualLearningLoginRequired(base, scope) }
            authenticationMessage = needsLogin
            message = when {
                needsLogin -> "需要重新完成学习通认证；已保留上次同步结果"
                !resultError.isNullOrBlank() -> resultError
                else -> "学习通暂未返回数据，已保留上次同步结果"
            }
            return
        }
        if (mode == LearningManualMode.Courses) {
            val listing = data.getJSONArray("courseCatalog")
            learningChoices(listing, learningPick(state, ctx.start))
            save(identity) { base -> (base?.let { JSONObject(it.toString()) } ?: JSONObject())
                .put("scope", scope).put("connected", true).put("authRequired", false) }
            if (current()) rows = listing
        } else {
            if (!save(identity) { base ->
                    require(checkedLearningSelection(base, ctx) == received.selectedAtStart)
                    manualLearningResult(base, data, scope, ctx, mode)
                }) {
                if (current()) message = "检测到更近期的结果，已保留现有缓存"
                return
            }
            data.optJSONArray("courseCatalog")?.let { listing ->
                learningChoices(listing, learningPick(state, ctx.start))
                if (learningPick(state, ctx.start) == null && listing.length() > 0) rows = listing
            }
            message = if (data.optBoolean("partialFullScan")) "部分课程未读取，旧记录已保留" else "作业已同步"
        }
    }

    private fun saveChoices(selected: JSONArray?) = launchTask { ctx, identity ->
        val listing = rows ?: return@launchTask
        val choice = if (selected == null) null else nativeLearningPick(listing, selected, ctx)
        if (!save(identity) { old -> commitLearningPick(old, scope, choice).put("connected", true) }) {
            if (current()) message = "课程名单没有保存，请重试"
            return@launchTask
        }
        rows = null
        execute(ctx, LearningManualMode.Sync, identity)
    }

    private suspend fun save(identity: String?, transform: (JSONObject?) -> JSONObject): Boolean {
        repeat(2) {
            if (!current()) return false
            val lease = LearningCacheLease(scope, revision, prefs.getString(LEARNING_CACHE, null), identity)
            val next = withContext(Dispatchers.Default) {
                transform(scopedLearningState(lease.raw, lease.scope))
            }
            if (!current()) return false
            val rawNext = next.toString()
            if (activity.publishLearningCache(lease, "scope", rawNext, null)) {
                version.observe(rawNext)
                state = next
                return true
            }
        }
        return false
    }

    private suspend fun read(options: String): LearningManualReply {
        val vault = LearningVault(applicationContext)
        val links = NativeLearningLinks.handle(applicationContext, scope)
        try {
            return suspendCancellableCoroutine { next ->
                val host = object : AccountSync.Host {
                    override fun learningVault() = vault
                    override fun learningWorkUrls() = links
                    override fun schoolVault(): LearningVault = error("Not a school sync")
                    override fun clearSchoolPassword() = false
                    override fun syncStage(stage: String) = Unit
                    override fun syncStep(detail: String) { if (current()) progress = detail }
                    override fun syncAuthenticated(identity: JSONObject?) = Unit
                    override fun showLearningVerification(visible: Boolean) {
                        if (current()) {
                            verification = visible
                            overlay.visibility = if (visible) View.INVISIBLE else View.VISIBLE
                        }
                    }
                    override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                        if (next.isActive) next.resume(LearningManualReply(error = message))
                    }
                    override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                        if (next.isActive) next.resume(LearningManualReply(data, issue, auth))
                    }
                }
                check(current())
                reader = AccountSync.learning(activity, root, host, options)
                reader?.start()
            }
        } finally {
            reader?.close()
            reader = null
            verification = false
            if (!closed && !activity.isDestroyed) overlay.visibility = View.VISIBLE
        }
    }

    private fun shown() = renderTasks(nativeLearningDashboard(state, term, busy).toString(), campusDay())

    @Composable
    internal fun Tab(snapshot: JSONObject) {
        val listing = rows
        val ctx = term
        val pending = started && busy
        val data = remember(snapshot, pending) {
            if (pending) JSONObject(snapshot.toString()).put("busy", true) else snapshot
        }
        androidx.activity.compose.BackHandler(enabled = accountPage || listing != null || verification) { back() }
        Box(Modifier.fillMaxSize()) {
            NativeTasks(data, { id -> if (started) action(id) else start(id) }, primaryTab = true,
                syncIssue = message.isNotBlank() && message != "作业已同步",
                status = progress.ifBlank { message })
            if (accountPage || (listing != null && ctx != null)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().padding(bottom = 94.dp)) {
                        if (accountPage) {
                            LearningAccountScreen(accountState, accountProgress, accountFeedback, accountActions, accountChecking)
                        } else if (listing != null && ctx != null) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                                CampusServiceBar("课程范围", { rows = null })
                                if (message.isNotBlank()) Text(message, Modifier.padding(horizontal = 16.dp))
                                CoursePicker(listing, ctx)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun CoursePicker(listing: JSONArray, ctx: LearningTerm) {
        val snapshot = remember(listing, state, ctx) {
            val pick = learningPick(state, ctx.start)
            JSONObject().put("choices", learningChoices(listing, pick)).put("manual", pick != null)
        }
        LearningPicker(snapshot, ::action)
    }

    @Composable
    fun LearningScreen() {
        if (accountPage) {
            LearningAccountScreen(accountState, accountProgress, accountFeedback, accountActions, accountChecking)
            return
        }
        if (accountRoot) {
            // Never show the assignment list while resolving the account or if school login is missing.
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                CampusServiceBar("学习通账号", finish)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text(message.ifBlank { "请先登录校园账号，再管理学习通账号" }, Modifier.padding(16.dp))
            }
            return
        }
        val listing = rows
        val ctx = term
        val data = remember(state, term, busy) {
            shown().put("authRequired", state?.optBoolean("authRequired") == true)
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TextButton({ if (listing != null) rows = null else finish() }) { Text("返回") }
                val status = progress.ifEmpty { message.ifEmpty {
                    if (state?.optBoolean("authRequired") == true) "学习通需要重新认证，已保留缓存" else ""
                } }
                if (status.isNotBlank()) Text(status, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                if (busy && state == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (listing != null && ctx != null) {
                    CoursePicker(listing, ctx)
                } else NativeTasks(data, ::action, syncIssue = message.isNotBlank() && message != "作业已同步")
            }
        }

    }
}
