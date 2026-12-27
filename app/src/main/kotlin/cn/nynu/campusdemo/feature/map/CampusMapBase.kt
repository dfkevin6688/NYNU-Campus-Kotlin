package cn.nynu.campusdemo.feature.map

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cn.nynu.campusdemo.RoomStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 基础校园地图包的协议解析（与高清扩展包共用下载/校验/安装管线，仅清单字段不同）。
 * 字节数 / SHA-256 / 下载路径必须来自服务端同源受控清单，客户端不接受任意主机或路径。
 */
internal object BaseMetadataParser {
    const val BASE_PATH_PREFIX = "/v1/campus-map/base"
    private val shaRegex = Regex("^[0-9a-fA-F]{64}$")
    private val fileRegex = Regex("^[A-Za-z0-9._-]{1,96}$")
    private val versionRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val downloadPathRegex = Regex("^/v1/campus-map/base/[A-Za-z0-9._-]{1,64}/[A-Za-z0-9._-]{1,96}$")
    private val requiresRegex = Regex("^(none|[A-Za-z0-9][A-Za-z0-9._-]{0,63})$")

    /**
     * 解析基础包清单并映射为通用 [HdPackMetadata]（baseVersion 固定为 "base"，无层级/瓦片字段）；
     * 走既有 [HdDownloadController] 状态机实现断点续传、校验与原子安装。
     */
    fun parse(text: String): HdMetaResult {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return HdMetaResult.Invalid("不是有效 JSON")
        if (root.optInt("schema", 0) != 1) return HdMetaResult.Invalid("schema 不受支持")
        if (root.optString("kind") != BASE_PACK_KIND) return HdMetaResult.Invalid("kind 不受支持")
        fun str(name: String): String? = root.optString(name).trim().takeIf { it.isNotEmpty() }
        when (str("distribution")?.lowercase(Locale.US)) {
            "restricted" -> Unit
            null -> return HdMetaResult.Disabled("地图包未声明分发方式，已关闭下载")
            else -> return HdMetaResult.Disabled("地图包分发方式不受支持，已关闭下载")
        }
        val version = str("version") ?: return HdMetaResult.Invalid("缺少 version")
        if (!versionRegex.matches(version)) return HdMetaResult.Invalid("version 不安全")
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion !in 1..100) return HdMetaResult.Invalid("schemaVersion 无效")
        val requires = str("requires") ?: return HdMetaResult.Invalid("缺少 requires")
        if (!requiresRegex.matches(requires)) return HdMetaResult.Invalid("requires 无效")
        val file = str("file") ?: return HdMetaResult.Invalid("缺少 file")
        if (!fileRegex.matches(file)) return HdMetaResult.Invalid("file 不安全")
        val sha = str("sha256") ?: return HdMetaResult.Invalid("缺少 sha256")
        if (!shaRegex.matches(sha)) return HdMetaResult.Invalid("sha256 格式错误")
        val bytes = root.optLong("bytes", -1L)
        if (bytes <= 0L || bytes > MAX_BASE_PACK_BYTES) return HdMetaResult.Invalid("bytes 超出范围")
        val minApp = root.optInt("minAppVersionCode", -1)
        if (minApp < 0) return HdMetaResult.Invalid("minAppVersionCode 无效")
        val builtAt = str("builtAt") ?: return HdMetaResult.Invalid("缺少 builtAt")
        val publishedAt = str("publishedAt") ?: return HdMetaResult.Invalid("缺少 publishedAt")
        val downloadUrl = str("downloadUrl") ?: return HdMetaResult.Invalid("缺少 downloadUrl")
        if (!downloadPathRegex.matches(downloadUrl) || downloadUrl != "$BASE_PATH_PREFIX/$version/$file") {
            return HdMetaResult.Invalid("downloadUrl 必须是同源受控路径")
        }
        return HdMetaResult.Valid(
            HdPackMetadata(
                version = version,
                baseVersion = "base",
                minAppVersionCode = minApp,
                file = file,
                bytes = bytes,
                sha256 = sha.lowercase(Locale.US),
                minZoom = 1,
                maxZoom = 1,
                tileCount = 1,
                builtAt = builtAt,
                publishedAt = publishedAt,
                downloadUrl = downloadUrl,
                distribution = HdDistribution.RESTRICTED,
            ),
        )
    }
}

/** 已安装基础地图快照：明确区分尚未读完、确认无安装与已安装版本，避免界面组合期直接读盘。 */
internal sealed interface BaseInstallSnapshot {
    data object Loading : BaseInstallSnapshot
    data object Missing : BaseInstallSnapshot
    data class Installed(val version: String) : BaseInstallSnapshot
}

internal fun baseInstallSnapshot(scanCompleted: Boolean, installedVersion: String?): BaseInstallSnapshot = when {
    !scanCompleted -> BaseInstallSnapshot.Loading
    installedVersion.isNullOrBlank() -> BaseInstallSnapshot.Missing
    else -> BaseInstallSnapshot.Installed(installedVersion)
}

/**
 * 高清包 baseVersion 的 UI 解析：未完成初始化前返回 null（推迟绑定，不把清单版本误当安装版本）；
 * 无安装时沿用原回退规则到地图内层版本，已安装时使用发布版本。
 */
internal fun hdBaseVersionForSnapshot(snapshot: BaseInstallSnapshot, mapDataVersion: String): String? =
    when (snapshot) {
        BaseInstallSnapshot.Loading -> null
        BaseInstallSnapshot.Missing -> hdBaseVersion(null, mapDataVersion)
        is BaseInstallSnapshot.Installed -> hdBaseVersion(snapshot.version, mapDataVersion)
    }

/** 基础地图资源管理的界面状态（仅非技术信息；不展示 SHA-256、内部路径、z19/z20 等参数）。 */
internal data class BaseMapUiState(
    val loginUnknown: Boolean = true,
    val loggedIn: Boolean = false,
    val loginExpired: Boolean = false,
    val installedVersion: String? = null,
    val installSnapshot: BaseInstallSnapshot = BaseInstallSnapshot.Loading,
    val installedSize: Long = 0L,
    val installedBuiltAt: String = "",
    val installedSource: String = "",
    val installedSchema: Int = 1,
    val installedAt: String = "",
    val checking: Boolean = false,
    val phase: HdDownloadPhase = HdDownloadPhase.IDLE,
    val denied: HdDeniedReason = HdDeniedReason.NONE,
    val availableVersion: String? = null,
    val updateAvailable: Boolean = false,
    val requiresAppUpdate: Boolean = false,
    val minAppVersionCode: Int? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val canResume: Boolean = false,
    val message: String? = null,
    val lastCheckedAt: Long = 0L,
    val lastStatus: Int? = null,
    val changeGeneration: Int = 0,
) {
    val installed: Boolean get() = installedVersion != null
    /** 清单检查因网络/服务异常失败（未得到 200/304，且不在下载/校验/限流/未发布等已归类状态）。 */
    val checkFailed: Boolean
        get() = !downloading && !checking && !installed && denied == HdDeniedReason.NONE &&
            phase == HdDownloadPhase.IDLE && availableVersion == null &&
            (lastStatus == 0 || (lastStatus != null && lastStatus >= 400))
    val downloading: Boolean get() = phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.VERIFYING
    val paused: Boolean get() = phase == HdDownloadPhase.PAUSED
    val failed: Boolean get() = phase == HdDownloadPhase.FAILED
    val percent: Int
        get() {
            val total = totalBytes.takeIf { it > 0L } ?: return 0
            return ((downloadedBytes.toDouble() / total) * 100.0).toInt().coerceIn(0, 100)
        }
    val sizeLabel: String?
        get() = (totalBytes.takeIf { it > 0L } ?: availableBytesOrNull())?.let(::formatPackSize)
    val installedSizeLabel: String?
        get() = installedSize.takeIf { it > 0L }?.let(::formatPackSize)

    private fun availableBytesOrNull(): Long? = if (installedSize > 0L) installedSize else null
}

/** 供下载页/资源管理页展示：真实已下载字节与总量（一位小数 MB）。 */
internal fun formatBaseProgress(downloaded: Long, total: Long): String {
    if (total <= 0L) return ""
    return String.format(Locale.US, "%.1f MB / %.1f MB", downloaded / 1048576.0, total / 1048576.0)
}

/**
 * 下载/校验失败原因 → 用户可读文案。绝不暴露技术堆栈、内部路径或无意义错误码。
 * 明确区分：登录、设备凭据、网络、服务器、资源未发布/不存在、限流、版本门槛、校验/安装/空间问题。
 */
internal fun baseFailureMessage(state: BaseMapUiState): String = when (state.denied) {
    HdDeniedReason.LOGIN_REQUIRED -> "登录状态已失效，请重新登录校园账号后重试。"
    HdDeniedReason.DEVICE_TOKEN_REQUIRED -> "设备凭据尚未登记或已失效，请点击重试完成设备登记。"
    HdDeniedReason.DEVICE_BLOCKED -> "当前设备已被限制下载校园地图，请联系维护者。"
    HdDeniedReason.UNAVAILABLE -> "校园地图下载暂未开放，请稍后再试。"
    HdDeniedReason.TEMP_UNAVAILABLE -> "地图服务暂时不可用，请稍后重试。"
    HdDeniedReason.RATE_LIMITED -> "请求过于频繁，请稍等片刻后重试。"
    HdDeniedReason.UPGRADE_REQUIRED -> "当前应用版本过低，请先更新南师一览后再下载地图。"
    HdDeniedReason.NOT_PUBLISHED -> "地图资源暂未发布，请稍后再试。"
    HdDeniedReason.NOT_ELIGIBLE -> "当前账号暂不可下载校园地图。"
    HdDeniedReason.NONE -> when {
        state.phase == HdDownloadPhase.VERIFYING -> "正在校验地图文件，请稍候…"
        state.canResume -> "下载中断，已保存进度，重试后可继续。"
        state.message?.contains("校验") == true -> "地图文件校验失败，已保留原有地图，请重新下载。"
        state.message?.contains("安装失败") == true -> "地图安装失败，已保留原有地图，请重试。"
        state.message?.contains("存储空间不足") == true -> "存储空间不足，请清理空间后重试。"
        state.lastStatus == 0 -> "网络连接失败或超时，请检查网络后重试。"
        state.lastStatus != null && state.lastStatus >= 500 -> "地图服务器暂时异常，请稍后重试。"
        state.lastStatus == 404 -> "地图资源不存在或暂未发布，请稍后重试。"
        state.lastStatus != null && state.lastStatus >= 400 -> "地图请求失败，请稍后重试。"
        else -> "下载失败，请检查网络连接后重试。"
    }
}

/**
 * 基础校园地图下载/更新/删除控制器：
 *  - 复用 [HdDownloadController] 的断点续传、ETag/If-Range、磁盘预检、SHA-256、原子安装状态机；
 *  - 复用 [HdHttpTransport]（packSegment="base"）、[HdAuthTokenProvider] 设备凭据与 [DirectoryHdDownloadSink]；
 *  - 复用 [BaseMapStore] 私有持久化目录、ZIP 安全校验与 [CampusMapRepository] 数据读取；
 *  - 登录状态只作客户端入口门槛，服务端按设备凭据逐次鉴权；退出账号立即取消在途任务并清理授权状态；
 *  - 已安装地图直接使用，更新只在新包完整校验后原子切换 current.json，失败保留旧版本；删除仅在用户确认后执行。
 */
internal class BaseMapController(
    context: Context,
    private val uiScope: CoroutineScope,
) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "campus-map/base")
    private val ownership = MapResourceCoordinator.forDirectory(dir)
    private val leaseLock = Any()
    @Volatile private var lease: MapResourceLease? = ownership.acquire()
    private val store = BaseMapStore(app.filesDir)
    private val tokenProvider = HdAuthTokenProvider(app)
    private val transport: HdDownloadTransport =
        HdHooks.test.fixtureTransport(app, "base") ?: HdHttpTransport(app, tokenProvider, packSegment = "base")
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NynuBaseMapDownload").apply { isDaemon = true }
    }
    private val workerScope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())
    private val prefs = app.getSharedPreferences("map_base_meta", Context.MODE_PRIVATE)
    private val appVersionCode: Int = runCatching {
        @Suppress("DEPRECATION")
        app.packageManager.getPackageInfo(app.packageName, 0).versionCode
    }.getOrDefault(0)

    @Volatile private var installedInfo: InstalledBaseMap? = null
    @Volatile private var installScanCompleted = false
    @Volatile private var lastCheckedAt: Long = prefs.getLong("last_check_ms", 0L)
    private val changeTick = AtomicInteger(0)
    private val sink = DirectoryHdDownloadSink(
        dir = dir,
        availableProvider = {
            val probe = if (app.filesDir.exists()) app.filesDir else dir
            runCatching { probe.usableSpace }.getOrDefault(0L)
        },
        validate = { file -> validateBasePackZip(file) },
        install = install@{ temp, meta, operationLease ->
            if (operationLease == null) return@install HdImportResult(false, "安装任务已结束")
            val result = store.installValidated(temp, meta.version, meta.bytes, meta.sha256, operationLease)
            if (result.ok) {
                installedInfo = store.installed()
                changeTick.incrementAndGet()
            }
            HdImportResult(result.ok, result.message)
        },
        remove = {
            val ok = store.removeInstalled()
            if (ok) {
                installedInfo = null
                changeTick.incrementAndGet()
            }
            ok
        },
        tempName = "base.download.tmp",
        bindingName = "base.download.json",
    )
    private val controller = HdDownloadController(
        baseVersion = BASE_BASE_VERSION,
        appVersionCode = appVersionCode,
        permissionGranted = true,
        sink = sink,
        transport = transport,
        parseMeta = BaseMetadataParser::parse,
    )

    var ui by mutableStateOf(BaseMapUiState())
        private set

    @Volatile private var login: HdLocalLogin = HdLocalLogin.Unknown
    @Volatile private var boundOwner: String? = null
    private val loginRefresh = MapLoginRefreshDriver(
        isDisposed = { disposed },
        readSession = { readLoginSession() },
        apply = { token, state, owner -> syncLoginFor(token, state, owner) },
    )
    private var accountInitialized = false
    @Volatile private var checking = false
    private var pumpJob: Job? = null
    private val pumpToken = AtomicInteger(0)
    private var disposed = false
    private var pendingRemove = false

    init {
        workerScope.launch {
            runCatching { store.reconcile() }
            installedInfo = store.installed()
            installScanCompleted = true
            installedInfo?.let { controller.seedInstalled(it.version, BASE_BASE_VERSION, it.sha256) }
            publish()
        }
    }

    private fun debugLoginOverride(): HdLocalLogin? = HdHooks.test.loginOverride(app)

    private fun currentLease(): MapResourceLease? = synchronized(leaseLock) { lease }

    /** 新的下载/删除会话接管资源目录：旧租约立即失效，旧任务迟到回包不得再写临时文件或切指针。 */
    private fun renewLease(): MapResourceLease {
        val next = ownership.acquire()
        synchronized(leaseLock) { lease = next }
        return next
    }

    /** 页面恢复/启动时读取本地校园登录会话（Room 在 IO 读取）；仅作界面入口门槛。 */
    fun refreshLogin(scope: CoroutineScope) {
        loginRefresh.refresh(scope)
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

    fun syncLogin(state: HdLocalLogin, owner: String?) {
        loginRefresh.syncLogin(state, owner)
    }

    private fun syncLoginFor(token: Long, state: HdLocalLogin, owner: String?) {
        if (disposed || !loginRefresh.isCurrent(token)) return
        val effective = debugLoginOverride() ?: state
        val effectiveOwner = if (effective == HdLocalLogin.SignedIn || effective == HdLocalLogin.Expired) {
            owner?.takeIf { it.isNotBlank() } ?: "local-owner"
        } else null
        val previous = login
        val resetAccount = accountInitialized &&
            (effectiveOwner != boundOwner || (effective != HdLocalLogin.SignedIn && previous == HdLocalLogin.SignedIn))
        val resetLease = if (resetAccount) {
            pumpToken.incrementAndGet()
            renewLease()
        } else null
        workerScope.launch {
            if (disposed || !loginRefresh.isCurrent(token)) return@launch
            val operationLease = resetLease ?: currentLease()
            if (accountInitialized && (effectiveOwner != boundOwner || effective != HdLocalLogin.SignedIn && previous == HdLocalLogin.SignedIn)) {
                stopPump()
                controller.cancel(operationLease)
                controller.onAccountChanged(operationLease)
                tokenProvider.invalidate()
            }
            if (effective == HdLocalLogin.SignedIn) {
                tokenProvider.reauthorize()
                controller.onAuthRefreshed()
            }
            if (disposed || !loginRefresh.isCurrent(token)) return@launch
            login = effective
            boundOwner = effectiveOwner
            accountInitialized = true
            publish()
        }
    }

    /**
     * 自动检查更新：每 24 小时最多一次；只查清单，不自动覆盖已安装地图。已安装地图直接使用。
     * 没有已安装地图时不自动触发（首次准备由下载页显式发起）。
     */
    fun autoCheckIfDue() {
        if (disposed || checking) return
        if (installedInfo == null) return
        if (login != HdLocalLogin.SignedIn) return
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.PAUSED || phase == HdDownloadPhase.VERIFYING) return
        if (System.currentTimeMillis() - lastCheckedAt < CHECK_INTERVAL_MS) return
        launchCheck(forceRefresh = false, thenStart = false)
    }

    /** 用户手动“检查更新”：总是发起请求，不自动开始下载。 */
    fun checkNow() {
        if (disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.PAUSED || phase == HdDownloadPhase.VERIFYING) return
        launchCheck(forceRefresh = true, thenStart = false)
    }

    private fun launchCheck(forceRefresh: Boolean, thenStart: Boolean) {
        if (checking || pumpJob?.isActive == true) return
        checking = true
        publish()
        pumpJob = workerScope.launch {
            try {
                checkForUpdateWithRegistration(forceRefresh)
                lastCheckedAt = System.currentTimeMillis()
                prefs.edit().putLong("last_check_ms", lastCheckedAt).apply()
                if (thenStart && !disposed && controller.state.available != null) {
                    runPump(currentLease())
                }
            } finally {
                checking = false
                publish()
            }
        }
    }

    /**
     * 检查清单；若服务端返回 401（设备凭据尚未登记，例如从未打开过咪咪模块），
     * 先通过 /v2/mimi/device 独立完成设备登记，再重试一次（服务端已登记的旧设备不会触发）。
     */
    private fun checkForUpdateWithRegistration(forceRefresh: Boolean) {
        controller.checkForUpdate(forceRefresh = forceRefresh)
        if (controller.state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED && tokenProvider.ensureRegistered(force = true)) {
            controller.onAuthRefreshed()
            controller.checkForUpdate(forceRefresh = true)
        }
    }

    /**
     * 驱动下载状态机直到完成/失败/暂停/销毁；若分片请求因设备凭据未登记返回 401，
     * 自动完成设备登记后从已下载偏移续传一次（不丢弃临时分片）。
     */
    private suspend fun drive(operationLease: MapResourceLease?, first: () -> HdDownloadState) {
        val token = pumpToken.get()
        controller.bindLease(operationLease)
        var s = try {
            first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            controller.failLocalIo()
        }
        var authRetried = false
        publish()
        while (!disposed && currentCoroutineContext().isActive && pumpToken.get() == token) {
            if (s.phase == HdDownloadPhase.DOWNLOADING) {
                s = try {
                    controller.pump()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    controller.failLocalIo()
                }
                publish()
                // Give queued cancel/account-switch tasks on this single worker thread a chance
                // to run between chunks, then stop before issuing another request if cancelled.
                yield()
                continue
            }
            if (!authRetried && s.phase == HdDownloadPhase.FAILED && s.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED &&
                tokenProvider.ensureRegistered(force = true) && pumpToken.get() == token) {
                authRetried = true
                controller.onAuthRefreshed()
                controller.bindLease(operationLease)
                s = controller.retry()
                publish()
                continue
            }
            break
        }
    }

    /**
     * 首次准备 / 用户重试：未登录不发起网络请求；若清单未取到或被拒绝则先重新检查，
     * 取到后开始/继续下载。下载与校验都在专用后台线程完成，不阻塞主线程。
     */
    fun prepareOrRetry() {
        if (disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.VERIFYING) return
        if (phase == HdDownloadPhase.PAUSED) { resumeExisting(); return }
        val available = controller.state.available
        val denied = controller.state.denied
        if (available != null && denied == HdDeniedReason.NONE) {
            if (phase == HdDownloadPhase.FAILED) pumpExisting { controller.retry() } else pumpExisting { controller.startDownload() }
            return
        }
        launchCheck(forceRefresh = true, thenStart = true)
    }

    /** 新版本提示中的“立即更新”：旧地图继续使用，新包校验成功后原子切换。 */
    fun startUpdate() {
        if (disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.VERIFYING) return
        if (phase == HdDownloadPhase.PAUSED) { resumeExisting(); return }
        if (controller.state.available == null) {
            launchCheck(forceRefresh = true, thenStart = true)
            return
        }
        pumpExisting { if (phase == HdDownloadPhase.FAILED) controller.retry() else controller.startDownload() }
    }

    /** 资源管理页“重新下载基础地图”：强制重新校验最新包并重新安装，当前地图在安装成功前保持可用。 */
    fun redownload() {
        if (disposed) return
        if (login != HdLocalLogin.SignedIn) { publish(); return }
        val phase = controller.state.phase
        if (phase == HdDownloadPhase.DOWNLOADING || phase == HdDownloadPhase.PAUSED || phase == HdDownloadPhase.VERIFYING) return
        if (checking || pumpJob?.isActive == true) return
        checking = true
        publish()
        pumpJob = workerScope.launch {
            try {
                checkForUpdateWithRegistration(forceRefresh = true)
                lastCheckedAt = System.currentTimeMillis()
                prefs.edit().putLong("last_check_ms", lastCheckedAt).apply()
                if (!disposed && controller.state.available != null) {
                    drive(currentLease()) { controller.startDownload(force = true) }
                }
            } finally {
                checking = false
                publish()
            }
        }
    }

    private fun pumpExisting(first: () -> HdDownloadState) {
        if (pumpJob?.isActive == true) return
        val operationLease = currentLease()
        pumpJob = workerScope.launch { drive(operationLease, first) }
    }

    private fun resumeExisting() {
        if (pumpJob?.isActive == true) return
        val operationLease = currentLease()
        pumpJob = workerScope.launch { drive(operationLease) { controller.resume() } }
    }

    /** 在已持有 worker 协程时推进一步循环（由 launchCheck 内部在 thenStart 时调用）。 */
    private suspend fun runPump(operationLease: MapResourceLease?) {
        drive(operationLease) {
            when (controller.state.phase) {
                HdDownloadPhase.PAUSED -> controller.resume()
                HdDownloadPhase.FAILED -> controller.retry()
                else -> controller.startDownload()
            }
        }
    }

    /** 下载页“取消/暂停”：停止任务但保留临时分片与续传绑定，不改变已安装版本。 */
    fun cancel() {
        if (disposed) return
        // Bump synchronously so the download loop stops before issuing another chunk request.
        pumpToken.incrementAndGet()
        workerScope.launch {
            if (controller.state.phase == HdDownloadPhase.DOWNLOADING) {
                controller.pause()
            } else if (controller.state.phase != HdDownloadPhase.FAILED) {
                // 非下载中（例如等待/校验前）取消时也回到可重新开始的状态，保留分片。
                stopPump()
            }
            publish()
        }
    }

    /** 显式删除基础地图（界面必须二次确认）：取消在途任务并移除已安装数据版本。 */
    fun deleteBase() {
        if (disposed || pendingRemove) return
        pendingRemove = true
        pumpToken.incrementAndGet()
        val deleteLease = renewLease()
        workerScope.launch {
            try {
                stopPump()
                controller.removeInstalled(deleteLease)
                if (deleteLease.isActive()) {
                    installedInfo = store.installed()
                    installScanCompleted = true
                }
            } finally {
                pendingRemove = false
                publish()
            }
        }
    }

    private fun stopPump() {
        pumpToken.incrementAndGet()
        pumpJob?.cancel()
        pumpJob = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopPump()
        val oldLease = synchronized(leaseLock) {
            val current = lease
            lease = null
            current
        }
        ownership.revoke(oldLease)
        if (controller.state.phase == HdDownloadPhase.DOWNLOADING) {
            runCatching { controller.pause() }
        }
        worker.shutdownNow()
        workerScope.cancel()
    }

    private fun publish() {
        if (disposed) return
        val s = controller.state
        val inst = installedInfo
        val snapshot = BaseMapUiState(
            loginUnknown = login == HdLocalLogin.Unknown,
            loggedIn = login == HdLocalLogin.SignedIn,
            loginExpired = login == HdLocalLogin.Expired,
            installedVersion = inst?.version,
            installSnapshot = baseInstallSnapshot(installScanCompleted, inst?.version),
            installedSize = inst?.bytes ?: 0L,
            installedBuiltAt = inst?.builtAt.orEmpty(),
            installedSource = inst?.source.orEmpty(),
            installedSchema = inst?.schemaVersion ?: 1,
            installedAt = inst?.installedAt.orEmpty(),
            checking = checking,
            phase = s.phase,
            denied = s.denied,
            availableVersion = s.available?.version,
            updateAvailable = s.updateAvailable && inst != null && s.available?.version != inst.version,
            requiresAppUpdate = s.denied == HdDeniedReason.UPGRADE_REQUIRED ||
                (s.available != null && s.available.minAppVersionCode > appVersionCode),
            minAppVersionCode = s.minAppVersionCode,
            downloadedBytes = s.downloadedBytes,
            totalBytes = if (s.totalBytes > 0L) s.totalBytes else (s.available?.bytes ?: 0L),
            canResume = s.canResume,
            message = s.message,
            lastCheckedAt = lastCheckedAt,
            lastStatus = s.lastStatus,
            changeGeneration = changeTick.get(),
        )
        uiScope.launch(Dispatchers.Main) { ui = snapshot }
    }

    companion object {
        /** 复用下载状态机时基础包不依赖其他资源，使用固定内部占位版本。 */
        const val BASE_BASE_VERSION = "base"
        const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
