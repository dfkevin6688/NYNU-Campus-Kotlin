package cn.nynu.campusdemo.feature.map

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.RoomStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

internal enum class HdLocalLogin { Unknown, SignedOut, SignedIn, Expired }

/** 图层/高清管理页的展示状态（由 [MapHdController] 从下载控制器与本地登录状态派生）。 */
internal data class HdSheetState(
    val realAvailable: Boolean = false,
    val loggedIn: Boolean = false,
    val loginExpired: Boolean = false,
    val installed: HdPackInfo? = null,
    val metaAvailable: Boolean = false,
    val availableVersion: String? = null,
    val metaBytes: Long? = null,
    val updateAvailable: Boolean = false,
    val requiresAppUpdate: Boolean = false,
    val minAppVersionCode: Int? = null,
    val phase: HdDownloadPhase = HdDownloadPhase.IDLE,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val canResume: Boolean = false,
    val denied: HdDeniedReason = HdDeniedReason.NONE,
    val checking: Boolean = false,
    val message: String? = null,
) {
    val installedUpToDate: Boolean
        get() = installed != null && metaAvailable && !updateAvailable && !requiresAppUpdate
    val updateReady: Boolean
        get() = installed != null && metaAvailable && updateAvailable && !requiresAppUpdate
    val downloading: Boolean
        get() = phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.VERIFYING
    val paused: Boolean
        get() = phase == HdDownloadPhase.PAUSED
    val percent: Int
        get() {
            val total = totalBytes.takeIf { it > 0L } ?: metaBytes ?: return 0
            return ((downloadedBytes.toDouble() / total) * 100.0).toInt().coerceIn(0, 100)
        }
    val sizeLabel: String?
        get() = (metaBytes ?: installed?.fileBytes)?.takeIf { it > 0L }?.let(::formatPackSize)
}

/**
 * 高清实景下载页控制器：把真实 HTTPS 传输、文件校验/原子安装与 UI 状态分离。
 *  - 所有下载控制器操作串行在一个专用后台线程，天然互斥；网络/校验/复制不占主线程。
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
    private val recordFile = File(dir, "oblique-hd.installed.json")
    private val tokenProvider = HdAuthTokenProvider(app)
    private val transport: HdDownloadTransport =
        HdHooks.test.fixtureTransport(app, baseVersion) ?: HdHttpTransport(app, tokenProvider)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NynuHdDownload").apply { isDaemon = true }
    }
    private val workerScope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())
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
        install = { temp, meta ->
            val result = loader.installValidatedHdTemp(temp)
            if (result.ok) writeRecord(meta)
            result
        },
        remove = {
            val ok = runBlocking { loader.removeHdPack() }
            if (ok) runCatching { recordFile.delete() }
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

    var ui by mutableStateOf(HdSheetState())
        private set

    private var lastKnownBytes: Long? = app.getSharedPreferences("hd_display", Context.MODE_PRIVATE)
        .getLong("last_bytes", 0L).takeIf { it > 0L }
    private var login: HdLocalLogin = HdLocalLogin.Unknown
    private var boundOwner: String? = null
    private var accountInitialized = false
    private var checking = false
    private var pumpJob: Job? = null
    private var disposed = false
    // 正式版入口暂不显示且不发起高清联网检查；Debug 源码集注入的测试钩子开启内部验证。
    private val realEnvironment: Boolean
        get() = !demo && hasObliqueBase() && HdHooks.test.onlineHdDownloadEntryEnabled()

    init {
        workerScope.launch {
            val record = readRecord()
            val installed = File(dir, "oblique-hd.zip").isFile
            if (installed) {
                val sha = record?.sha256 ?: runCatching { sha256File(File(dir, "oblique-hd.zip")) }.getOrNull()
                controller.seedInstalled(record?.version, record?.baseVersion ?: baseVersion, sha)
            }
            publish()
        }
    }

    private fun debugLoginOverride(): HdLocalLogin? = HdHooks.test.loginOverride(app)

    /** 由页面在恢复/登录变化时同步本地登录状态（仅用于界面门槛；服务端始终独立鉴权）。 */
    fun syncLogin(state: HdLocalLogin, owner: String?) {
        val effective = debugLoginOverride() ?: state
        val effectiveOwner = if (effective == HdLocalLogin.SignedIn || effective == HdLocalLogin.Expired) {
            owner?.takeIf { it.isNotBlank() } ?: "local-owner"
        } else null
        val previous = login
        workerScope.launch {
            if (accountInitialized && (effectiveOwner != boundOwner || effective != HdLocalLogin.SignedIn && previous == HdLocalLogin.SignedIn)) {
                stopPump()
                controller.cancel()
                controller.onAccountChanged()
                tokenProvider.invalidate()
            }
            if (effective == HdLocalLogin.SignedIn) {
                // 回到页面/重新登录后允许读取最新授权；服务端仍逐次校验。
                tokenProvider.reauthorize()
                controller.onAuthRefreshed()
            }
            login = effective
            boundOwner = effectiveOwner
            accountInitialized = true
            publish()
        }
    }

    /** 页面恢复时触发：同步本地登录状态（Room 会话在 IO 读取）。 */
    fun refreshLogin(scope: CoroutineScope) {
        scope.launch {
            val probe = debugLoginOverride()
            if (probe != null) {
                syncLogin(probe, "debug-owner")
                return@launch
            }
            val session = withContext(Dispatchers.IO) { runCatching { RoomStore(app).restore() }.getOrNull() }
            val owner = session?.owner.orEmpty()
            val state = when {
                owner.isEmpty() -> HdLocalLogin.SignedOut
                session?.expired == true -> HdLocalLogin.Expired
                else -> HdLocalLogin.SignedIn
            }
            syncLogin(state, owner)
        }
    }

    /**
     * 用户主动进入高清管理页 / 轻点重试：仅本地校园账号已登录且真实地图可用时检查最新清单。
     * 是否开放由服务端实际响应决定（默认部署返回 503 hd_download_disabled → 界面显示暂未开放，不伪造成功）。
     */
    fun refresh() {
        if (!realEnvironment || checking || disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
        val current = controller.state.phase
        if (current == HdDownloadPhase.DOWNLOADING || current == HdDownloadPhase.PAUSED || current == HdDownloadPhase.VERIFYING) return
        checking = true
        publish()
        workerScope.launch {
            try {
                checkForUpdateWithRegistration()
            } finally {
                checking = false
                publish()
            }
        }
    }

    /** 清单检查返回 401 时，独立完成设备登记后重试一次（不依赖用户先进入咪咪模块）。 */
    private fun checkForUpdateWithRegistration() {
        controller.checkForUpdate()
        if (controller.state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED && tokenProvider.ensureRegistered(force = true)) {
            controller.onAuthRefreshed()
            controller.checkForUpdate(forceRefresh = true)
        }
    }

    /** 驱动下载状态机；分片请求 401 时自动完成设备登记并从原偏移续传一次。 */
    private suspend fun drive(first: () -> HdDownloadState) {
        var state = first()
        var authRetried = false
        publish()
        while (!disposed) {
            if (state.phase == HdDownloadPhase.DOWNLOADING) {
                state = controller.pump()
                publish()
                continue
            }
            if (!authRetried && state.phase == HdDownloadPhase.FAILED && state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED &&
                tokenProvider.ensureRegistered(force = true)) {
                authRetried = true
                controller.onAuthRefreshed()
                state = controller.retry()
                publish()
                continue
            }
            break
        }
    }

    /** 用户点下载/重试/继续：同一时刻只有一个 pump 循环（worker 单线程 + pumpJob 互斥）。 */
    fun startOrResume() {
        if (!realEnvironment || disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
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
        if (pumpJob?.isActive == true) return
        pumpJob = workerScope.launch {
            drive {
                when (phase) {
                    HdDownloadPhase.PAUSED -> controller.resume()
                    HdDownloadPhase.FAILED -> controller.retry()
                    else -> controller.startDownload()
                }
            }
        }
    }

    fun pause() {
        if (!realEnvironment) return
        workerScope.launch {
            if (controller.state.phase == HdDownloadPhase.DOWNLOADING) controller.pause()
            publish()
        }
    }

    fun deleteInstalled() {
        if (!realEnvironment) return
        workerScope.launch {
            stopPump()
            controller.removeInstalled()
            publish()
        }
    }

    /** 内部版手动导入完成后刷新已安装状态与界面。 */
    fun onLocalImportFinished(ok: Boolean) {
        workerScope.launch {
            if (ok) {
                runCatching { recordFile.delete() }
                val installedFile = File(dir, "oblique-hd.zip")
                val sha = runCatching { sha256File(installedFile) }.getOrNull()
                controller.onAccountChanged()
                controller.seedInstalled(null, baseVersion, sha)
            } else if (loader.hdInfo == null) {
                controller.seedInstalled(null, baseVersion, null)
            }
            publish()
        }
    }

    fun onBaseVersionChanged(newVersion: String) {
        workerScope.launch {
            stopPump()
            controller.onBaseVersionChanged(newVersion)
            publish()
        }
    }

    private fun stopPump() {
        pumpJob?.cancel()
        pumpJob = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopPump()
        if (controller.state.phase == HdDownloadPhase.DOWNLOADING) {
            runCatching { controller.pause() }
        }
        worker.shutdownNow()
        workerScope.cancel()
    }

    private fun publish() {
        if (disposed) return
        val s = controller.state
        val info = loader.hdInfo
        s.available?.bytes?.takeIf { it > 0L }?.let { bytes ->
            if (lastKnownBytes != bytes) {
                lastKnownBytes = bytes
                app.getSharedPreferences("hd_display", Context.MODE_PRIVATE).edit().putLong("last_bytes", bytes).apply()
            }
        }
        val snapshot = HdSheetState(
            realAvailable = realEnvironment,
            loggedIn = login == HdLocalLogin.SignedIn,
            loginExpired = login == HdLocalLogin.Expired,
            installed = info,
            metaAvailable = s.available != null,
            availableVersion = s.available?.version,
            metaBytes = s.available?.bytes ?: lastKnownBytes,
            updateAvailable = s.updateAvailable,
            requiresAppUpdate = s.denied == HdDeniedReason.UPGRADE_REQUIRED ||
                (s.available != null && s.available.minAppVersionCode > appVersionCode),
            minAppVersionCode = s.minAppVersionCode,
            phase = s.phase,
            downloadedBytes = s.downloadedBytes,
            totalBytes = if (s.totalBytes > 0L) s.totalBytes else (s.available?.bytes ?: 0L),
            canResume = s.canResume,
            denied = s.denied,
            checking = checking,
            message = s.message,
        )
        uiScope.launch(Dispatchers.Main) { ui = snapshot }
    }

    private data class InstalledRecord(val version: String?, val baseVersion: String?, val sha256: String?)

    private fun readRecord(): InstalledRecord? = runCatching {
        if (!recordFile.isFile) null else {
            val o = JSONObject(recordFile.readText(Charsets.UTF_8))
            InstalledRecord(
                o.optString("version", "").takeIf { it.isNotEmpty() },
                o.optString("baseVersion", "").takeIf { it.isNotEmpty() },
                o.optString("sha256", "").takeIf { it.length == 64 },
            )
        }
    }.getOrNull()

    private fun writeRecord(meta: HdPackMetadata) {
        runCatching {
            dir.mkdirs()
            recordFile.writeText(
                JSONObject().put("version", meta.version).put("baseVersion", meta.baseVersion)
                    .put("sha256", meta.sha256).toString(),
                Charsets.UTF_8,
            )
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}

/** 高清实景二级管理页（面板内切换；本地登录只控界面门槛，下载权限由服务端按设备凭据逐次校验）。 */
@Composable
internal fun HdManageContent(
    state: HdSheetState,
    onLogin: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onViewRaster: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var confirmDelete by remember { mutableStateOf(false) }
    val installed = state.installed
    val retryable = state.denied == HdDeniedReason.TEMP_UNAVAILABLE ||
        state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED || state.denied == HdDeniedReason.RATE_LIMITED
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "放大后能看清更多建筑细节，仅用于 45° 实景。下载后可离线查看。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("文件大小", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(
                state.sizeLabel ?: "11.6 MB",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }

        if (!state.loggedIn || state.denied == HdDeniedReason.LOGIN_REQUIRED) {
            val expired = state.loginExpired || state.denied == HdDeniedReason.LOGIN_REQUIRED
            if (expired) {
                Text(
                    "校内登录已过期，请重新登录校内账号后下载。",
                    style = MaterialTheme.typography.bodySmall, color = colors.error,
                )
            } else {
                Text(
                    "使用当前已登录的校园账号即可下载高清实景；下载权限由服务端按设备凭据校验，不上传学校密码或 Cookie。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = onLogin,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
            ) { Text(if (expired) "重新登录" else "登录后下载", fontWeight = FontWeight.Bold) }
        } else {
            when {
                state.denied == HdDeniedReason.UNAVAILABLE -> {
                    Text(
                        "暂未开放：高清实景下载服务尚未开启。当前不会发起下载，也不会模拟下载成功。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂未开放") }
                }
                state.denied == HdDeniedReason.TEMP_UNAVAILABLE -> {
                    Text(
                        state.message ?: "高清实景暂不可用，请稍后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.DEVICE_BLOCKED -> {
                    Text(
                        state.message ?: "当前设备已被限制下载高清实景，已保留当前底图/旧包。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("设备受限") }
                }
                state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED -> {
                    Text(
                        state.message ?: "设备凭据未登记或已失效，请完成设备初始化后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.RATE_LIMITED -> {
                    Text(
                        state.message ?: "请求过于频繁，请稍后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.requiresAppUpdate -> {
                    Text(
                        state.message ?: "当前应用版本过低，请先更新南师一览后再下载高清实景。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("请先更新应用") }
                }
                state.denied == HdDeniedReason.NOT_PUBLISHED -> {
                    Text(
                        state.message ?: "高清实景暂未发布，已保留当前底图。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂无资源") }
                }
                state.phase == HdDownloadPhase.VERIFYING -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    Text(
                        "正在校验并安装高清实景…",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onPause,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("正在校验") }
                }
                state.phase == HdDownloadPhase.DOWNLOADING -> {
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Text(
                        "正在下载 ${state.percent}% · ${formatPackSize(state.downloadedBytes)} / ${formatPackSize(state.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onPause,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂停下载") }
                }
                state.phase == HdDownloadPhase.PAUSED -> {
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                    )
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("继续下载 ${state.percent}%", fontWeight = FontWeight.Bold) }
                    if (installed != null) {
                        TextButton(
                            onClick = { confirmDelete = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) { Text("删除高清包", color = colors.error) }
                    }
                }
                state.phase == HdDownloadPhase.FAILED -> {
                    val resumable = state.canResume && state.downloadedBytes > 0L
                    if (resumable) {
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                        )
                    }
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(if (resumable) "继续下载 ${state.percent}%" else "重试下载", fontWeight = FontWeight.Bold)
                    }
                    if (installed != null) {
                        TextButton(
                            onClick = { confirmDelete = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) { Text("删除高清包", color = colors.error) }
                    }
                }
                installed != null && state.updateReady -> {
                    Text(
                        "发现高清实景新版本 ${state.availableVersion.orEmpty()}，可更新。",
                        style = MaterialTheme.typography.bodySmall, color = colors.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("更新高清实景", fontWeight = FontWeight.Bold) }
                    TextButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { Text("删除高清包", color = colors.error) }
                }
                installed != null && (state.checking || !state.updateAvailable) -> {
                    Text(
                        "已安装高清实景，45° 实景放大后生效。",
                        style = MaterialTheme.typography.bodySmall, color = colors.primary,
                    )
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onViewRaster,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("查看实景", fontWeight = FontWeight.Bold) }
                    TextButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { Text("删除高清包", color = colors.error) }
                }
                else -> {
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "下载高清实景 · 11.6 MB", fontWeight = FontWeight.Bold) }
                }
            }
            // 临时错误/受限状态下，若本机仍装有旧高清包，保留删除入口（不影响离线使用）。
            if (installed != null && (retryable || state.denied == HdDeniedReason.UNAVAILABLE ||
                    state.denied == HdDeniedReason.DEVICE_BLOCKED || state.denied == HdDeniedReason.NOT_PUBLISHED ||
                    state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.requiresAppUpdate) &&
                state.phase != HdDownloadPhase.PAUSED && state.phase != HdDownloadPhase.FAILED
            ) {
                TextButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                ) { Text("删除高清包", color = colors.error) }
            }
        }
        if (state.denied == HdDeniedReason.NONE && state.message != null && installed != null &&
            state.phase != HdDownloadPhase.FAILED && state.phase != HdDownloadPhase.PAUSED && !state.checking
        ) {
            Text(
                state.message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp), textAlign = TextAlign.Center,
            )
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除高清包？") },
            text = { Text("删除后将回到基础实景底图，2.5D 示意与已下载数据不受影响。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("删除", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
            },
        )
    }
}
