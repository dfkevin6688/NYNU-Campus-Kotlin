package cn.nynu.campusdemo.feature.map

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.RoomStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 高清实景下载页控制器：把真实 HTTPS 传输、文件校验/原子安装与 UI 状态分离。
 *  - 所有下载控制器操作串行在一个专用后台线程（由 [HdHostDownloadRunner] 持有），天然互斥；网络/校验/复制不占主线程。
 *  - 只在用户主动打开管理页/点下载时联网；普通打开图层面板不请求任何接口。
 *  - 退出登录或切换账号立即停止任务、丢弃临时分片/续传绑定与旧授权。
 *  - 关闭图层面板不销毁本控制器，重开恢复真实进度。
 */
internal class MapHdController(
    context: Context,
    private val uiScope: CoroutineScope,
    private val loader: ObliqueTileLoader,
    private val baseVersion: String,
    private val demo: Boolean,
    private val hasObliqueBase: () -> Boolean,
) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "campus-map")
    private val records = HdInstalledRecordStore(dir)
    private val tokenProvider = HdAuthTokenProvider(app)
    private val transport: HdDownloadTransport =
        HdHooks.test.fixtureTransport(app, baseVersion) ?: HdHttpTransport(app, tokenProvider)
    private val appVersionCode: Int = runCatching {
        @Suppress("DEPRECATION")
        app.packageManager.getPackageInfo(app.packageName, 0).versionCode
    }.getOrDefault(0)

    private val sink = DirectoryHdDownloadSink(
        dir = dir,
        availableProvider = {
            val probe = if (dir.exists()) dir else app.filesDir
            runCatching { probe.usableSpace }.getOrDefault(0L)
        },
        validate = { file -> validateHdPackZip(file) },
        install = install@{ temp, meta, operationLease ->
            if (operationLease == null) return@install HdImportResult(false, "安装任务已结束")
            val result = loader.installValidatedHdTemp(temp, operationLease)
            if (result.ok) records.write(meta)
            result
        },
        remove = {
            val ok = runBlocking { loader.removeHdPack() }
            if (ok) records.clear()
            ok
        },
    )
    private val controller = HdDownloadController(
        baseVersion = baseVersion,
        appVersionCode = appVersionCode,
        permissionGranted = true,
        sink = sink,
        transport = transport,
    )
    private val auth = object : HdHostAuth {
        override fun ensureRegistered(force: Boolean): Boolean = tokenProvider.ensureRegistered(force)
        override fun invalidate() = tokenProvider.invalidate()
        override fun reauthorize() = tokenProvider.reauthorize()
    }
    private val ownership = MapResourceCoordinator.forDirectory(dir)
    private val runner = HdHostDownloadRunner(controller, auth, ownership) { publish() }

    var ui by mutableStateOf(HdSheetState())
        private set

    private var lastKnownBytes: Long? = app.getSharedPreferences("hd_display", Context.MODE_PRIVATE)
        .getLong("last_bytes", 0L).takeIf { it > 0L }
    private var checking = false
    // 正式版入口暂不显示且不发起高清联网检查；Debug 源码集注入的测试钩子开启内部验证。
    private val realEnvironment: Boolean
        get() = !demo && hasObliqueBase() && HdHooks.test.onlineHdDownloadEntryEnabled()

    init {
        runner.launch {
            val record = records.read()
            val installedFile = File(dir, "oblique-hd.zip")
            if (installedFile.isFile) {
                val sha = record?.sha256 ?: records.installedSha256(installedFile)
                controller.seedInstalled(record?.version, record?.baseVersion ?: baseVersion, sha)
            }
            publish()
        }
    }

    private fun debugLoginOverride(): HdLocalLogin? = HdHooks.test.loginOverride(app)

    private val loginRefresh = MapLoginRefreshDriver(
        isDisposed = { runner.isDisposed },
        readSession = { readLoginSession() },
        apply = { token, state, owner -> syncLoginFor(token, state, owner) },
    )

    /** 由页面在恢复/登录变化时同步本地登录状态（仅用于界面门槛；服务端始终独立鉴权）。 */
    fun syncLogin(state: HdLocalLogin, owner: String?) {
        loginRefresh.syncLogin(state, owner)
    }

    private suspend fun readLoginSession(): Pair<HdLocalLogin, String?> {
        val probe = debugLoginOverride()
        if (probe != null) return probe to if (probe == HdLocalLogin.SignedIn) "debug-owner" else null
        val session = withContext(Dispatchers.IO) { RoomStore(app).restore() }
        val owner = session?.owner.orEmpty()
        val state = when {
            owner.isEmpty() -> HdLocalLogin.SignedOut
            session?.expired == true -> HdLocalLogin.Expired
            else -> HdLocalLogin.SignedIn
        }
        return state to owner
    }

    private fun syncLoginFor(token: Long, state: HdLocalLogin, owner: String?) {
        if (runner.isDisposed || !loginRefresh.isCurrent(token)) return
        val effective = debugLoginOverride() ?: state
        val effectiveOwner = if (effective == HdLocalLogin.SignedIn || effective == HdLocalLogin.Expired) {
            owner?.takeIf { it.isNotBlank() } ?: "local-owner"
        } else null
        if (!loginRefresh.isCurrent(token)) return
        runner.syncAccount(effective, effectiveOwner)
    }

    /** 页面恢复时触发：同步本地登录状态（Room 会话在 IO 读取）。 */
    fun refreshLogin(scope: CoroutineScope) {
        loginRefresh.refresh(scope)
    }

    /**
     * 用户主动进入高清管理页 / 轻点重试：仅本地校园账号已登录且真实地图可用时检查最新清单。
     * 是否开放由服务端实际响应决定（默认部署返回 503 hd_download_disabled → 界面显示暂未开放，不伪造成功）。
     */
    fun refresh() {
        if (!realEnvironment || checking || runner.isDisposed) return
        if (runner.login != HdLocalLogin.SignedIn) { publish(); return }
        val current = controller.state.phase
        if (current == HdDownloadPhase.DOWNLOADING || current == HdDownloadPhase.PAUSED || current == HdDownloadPhase.VERIFYING) return
        checking = true
        publish()
        runner.launch {
            try {
                runner.checkForUpdateWithRegistration()
            } finally {
                checking = false
                publish()
            }
        }
    }

    /** 用户点下载/重试/继续：同一时刻只有一个 pump 循环（worker 单线程 + pumpJob 互斥）。 */
    fun startOrResume() {
        if (!realEnvironment || runner.isDisposed) return
        if (runner.login != HdLocalLogin.SignedIn) { publish(); return }
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.VERIFYING) return
        // 设备受限 / 服务开关关闭 / 版本门槛 / 暂无资源：只展示原因，不触发请求风暴；用户需手动返回或等待新版本。
        when (controller.state.denied) {
            HdDeniedReason.UNAVAILABLE, HdDeniedReason.DEVICE_BLOCKED,
            HdDeniedReason.UPGRADE_REQUIRED, HdDeniedReason.NOT_PUBLISHED -> { publish(); return }
            else -> Unit
        }
        if (phase == HdDownloadPhase.IDLE && controller.state.available == null) {
            refresh()
            return
        }
        runner.launchPump {
            when (phase) {
                HdDownloadPhase.PAUSED -> controller.resume()
                HdDownloadPhase.FAILED -> controller.retry()
                else -> controller.startDownload()
            }
        }
    }

    fun pause() {
        if (!realEnvironment) return
        runner.pause()
    }

    fun deleteInstalled() {
        if (!realEnvironment) return
        runner.deleteInstalled()
    }

    /** 内部版手动导入完成后刷新已安装状态与界面。 */
    fun onLocalImportFinished(ok: Boolean) {
        runner.launch {
            controller.bindLease(runner.activeLease())
            if (ok) {
                records.clear()
                val installedFile = File(dir, "oblique-hd.zip")
                val sha = records.installedSha256(installedFile)
                controller.onAccountChanged(runner.activeLease())
                controller.seedInstalled(null, baseVersion, sha)
            } else if (loader.hdInfo == null) {
                controller.seedInstalled(null, baseVersion, null)
            }
            publish()
        }
    }

    fun onBaseVersionChanged(newVersion: String) {
        runner.onBaseVersionChanged(newVersion)
    }

    fun dispose() {
        runner.dispose()
    }

    private fun publish() {
        if (runner.isDisposed) return
        val s = controller.state
        val info = loader.hdInfo
        s.available?.bytes?.takeIf { it > 0L }?.let { bytes ->
            if (lastKnownBytes != bytes) {
                lastKnownBytes = bytes
                app.getSharedPreferences("hd_display", Context.MODE_PRIVATE).edit().putLong("last_bytes", bytes).apply()
            }
        }
        val snapshot = hdSheetStateFor(
            state = s,
            realAvailable = realEnvironment,
            login = runner.login,
            installed = info,
            lastKnownBytes = lastKnownBytes,
            appVersionCode = appVersionCode,
            checking = checking,
        )
        uiScope.launch(Dispatchers.Main) { ui = snapshot }
    }
}
