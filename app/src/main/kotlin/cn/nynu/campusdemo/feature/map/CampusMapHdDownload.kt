package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

/**
 * P0 1.6 高清扩展包客户端拉取准备（只提供本地模拟协议与状态机，正式界面不提供下载入口，不联网）。
 *
 * 接口约定（由调用方注入的 [HdDownloadTransport] 实现，测试用本地模拟响应）：
 *  - GET /v1/campus-map/oblique-hd/latest.json → 200/304/404/403/其他（其他/失败保留旧包）
 *  - GET /v1/campus-map/oblique-hd/{version}/{file} → Range + If-Range 续传（206/200/416/412）
 *
 * 安全约束：仅用户主动开始下载；无分发许可/无基础实景包/基础版本不匹配/应用版本过低时不请求文件；
 * 临时文件绑定 version + sha256 + 强 ETag；校验完整长度、SHA-256、zip 内清单/层级/瓦片后
 * 才原子替换安装，任何失败都保留旧包或基础底图。真实网络传输未接入。
 */
internal enum class HdDistribution { LOCAL, RESTRICTED, PUBLIC }

internal data class HdPackMetadata(
    val version: String,
    val baseVersion: String,
    val minAppVersionCode: Int,
    val file: String,
    val bytes: Long,
    val sha256: String,
    val minZoom: Int,
    val maxZoom: Int,
    val tileCount: Int,
    val builtAt: String,
    val publishedAt: String,
    val downloadUrl: String,
    val distribution: HdDistribution,
)

internal sealed interface HdMetaResult {
    data class Valid(val meta: HdPackMetadata) : HdMetaResult
    /** 缺少分发许可/未知分发方式：关闭下载（保留已安装版本）。 */
    data class Disabled(val reason: String) : HdMetaResult
    data class Invalid(val reason: String) : HdMetaResult
}

internal object HdMetadataParser {
    /** 允许基础包复用同一元数据解析约定（仅校验路径前缀不同）。 */
    const val HD_PATH_PREFIX = "/v1/campus-map/oblique-hd"
    private val shaRegex = Regex("^[0-9a-fA-F]{64}$")
    private val fileRegex = Regex("^[A-Za-z0-9._-]{1,96}$")
    private val versionRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val downloadPathRegex = Regex("^/v1/campus-map/[a-z][a-z-]{1,31}/[A-Za-z0-9._-]{1,64}/[A-Za-z0-9._-]{1,96}$")

    fun parse(text: String, expectedPathPrefix: String = HD_PATH_PREFIX): HdMetaResult {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return HdMetaResult.Invalid("不是有效 JSON")
        if (root.optInt("schema", 0) != 1) return HdMetaResult.Invalid("schema 不受支持")
        if (root.optString("kind") != "nynu-45deg-hd-pack") return HdMetaResult.Invalid("kind 不受支持")
        fun str(name: String): String? = root.optString(name).trim().takeIf { it.isNotEmpty() }
        val distributionRaw = str("distribution")
            ?: return HdMetaResult.Disabled("高清扩展包未声明分发方式，已关闭下载")
        val distribution = when (distributionRaw.lowercase(Locale.US)) {
            "local" -> HdDistribution.LOCAL
            "restricted" -> HdDistribution.RESTRICTED
            "public" -> HdDistribution.PUBLIC
            else -> return HdMetaResult.Disabled("高清扩展包分发方式不受支持，已关闭下载")
        }
        val version = str("version") ?: return HdMetaResult.Invalid("缺少 version")
        if (!versionRegex.matches(version)) return HdMetaResult.Invalid("version 不安全")
        val baseVersion = str("baseVersion") ?: return HdMetaResult.Invalid("缺少 baseVersion")
        if (!versionRegex.matches(baseVersion)) return HdMetaResult.Invalid("baseVersion 不安全")
        val file = str("file") ?: return HdMetaResult.Invalid("缺少 file")
        if (!fileRegex.matches(file)) return HdMetaResult.Invalid("file 不安全")
        val sha = str("sha256") ?: return HdMetaResult.Invalid("缺少 sha256")
        if (!shaRegex.matches(sha)) return HdMetaResult.Invalid("sha256 格式错误")
        val bytes = root.optLong("bytes", -1L)
        if (bytes <= 0L || bytes > MAX_HD_PACK_BYTES) return HdMetaResult.Invalid("bytes 超出范围")
        val minApp = root.optInt("minAppVersionCode", -1)
        if (minApp < 0) return HdMetaResult.Invalid("minAppVersionCode 无效")
        val minZoom = root.optInt("minZoom", -1)
        val maxZoom = root.optInt("maxZoom", -1)
        if (minZoom !in 1..24 || maxZoom !in 1..24 || maxZoom < minZoom) return HdMetaResult.Invalid("缩放层级无效")
        val tileCount = root.optInt("tileCount", -1)
        if (tileCount <= 0) return HdMetaResult.Invalid("tileCount 无效")
        val builtAt = str("builtAt") ?: return HdMetaResult.Invalid("缺少 builtAt")
        val publishedAt = str("publishedAt") ?: return HdMetaResult.Invalid("缺少 publishedAt")
        val downloadUrl = str("downloadUrl") ?: return HdMetaResult.Invalid("缺少 downloadUrl")
        // 只允许自有服务的同源受控相对路径；绝不跟随响应里给出的任意主机或跨域地址。
        if (!downloadPathRegex.matches(downloadUrl) || downloadUrl != "$expectedPathPrefix/$version/$file") {
            return HdMetaResult.Invalid("downloadUrl 必须是同源受控路径")
        }
        return HdMetaResult.Valid(
            HdPackMetadata(
                version, baseVersion, minApp, file, bytes, sha.lowercase(Locale.US),
                minZoom, maxZoom, tileCount, builtAt, publishedAt, downloadUrl, distribution,
            ),
        )
    }
}

/** 模拟/真实 HTTP 响应（只包含本状态机用到的字段）。 */
internal data class HdHttpResponse(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val etag: String? = null,
    val contentRangeStart: Long? = null,
    val contentRangeTotal: Long? = null,
)

/** G14 契约错误体 `{ "error": "..." }` 中的错误码（仅读取小体积元数据响应体）。 */
internal fun hdErrorCode(resp: HdHttpResponse): String = runCatching {
    val code = JSONObject(resp.body.toString(Charsets.UTF_8)).optString("error", "").trim()
    code.takeIf { it.length in 1..64 } ?: ""
}.getOrDefault("")

/** 426 upgrade_required 响应体中的最低 versionCode；缺失/非法返回 null。 */
internal fun hdErrorMinVersion(resp: HdHttpResponse): Int? = runCatching {
    JSONObject(resp.body.toString(Charsets.UTF_8)).optInt("minVersionCode", -1).takeIf { it >= 0 }
}.getOrNull()

internal interface HdDownloadTransport {
    /** GET latest.json；无权限/无基础包时调用方不应调用。 */
    fun fetchLatest(ifNoneMatch: String?): HdHttpResponse
    /** GET 分片；offset 为已下载字节数，totalBytes 为清单声明的整包大小，ifRange 仅在强 ETag 时传入。 */
    fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse
}

internal interface HdDownloadSink {
    fun availableBytes(): Long
    fun tempLength(): Long
    fun writeTemp(offset: Long, data: ByteArray, append: Boolean)
    fun truncateTemp()
    fun tempSha256(): String
    /** 复用现有 validateHdPackZip：通过返回 null，否则返回原因。 */
    fun validateTemp(): String?
    /** 复用现有 atomic import：成功才替换旧包；失败必须保留旧包。 */
    fun installTemp(meta: HdPackMetadata): HdImportResult
    fun discardTemp()
    fun removeInstalled(): Boolean
}

/** 跨进程重启保留的未完成下载绑定：仅在同一 version + sha256 + 强 ETag 时允许 Range 续传。 */
internal data class HdBinding(val version: String, val sha256: String, val etag: String)

internal interface HdBindingStore {
    fun load(): HdBinding?
    fun save(binding: HdBinding?)
}

/** 基于本机目录的临时文件/校验/安装回调实现；install/remove 由现有 ObliqueTileLoader 适配注入。 */
internal class DirectoryHdDownloadSink(
    private val dir: File,
    private val availableProvider: () -> Long,
    private val validate: (File) -> String? = { validateHdPackZip(it) },
    private val install: (File, HdPackMetadata) -> HdImportResult,
    private val remove: () -> Boolean,
    tempName: String = "oblique-hd.download.tmp",
    bindingName: String = "oblique-hd.download.json",
) : HdDownloadSink, HdBindingStore {
    private val temp = File(dir, tempName)
    private val bindingFile = File(dir, bindingName)

    override fun availableBytes(): Long = availableProvider()
    override fun tempLength(): Long = if (temp.isFile) temp.length() else 0L
    override fun writeTemp(offset: Long, data: ByteArray, append: Boolean) {
        dir.mkdirs()
        if (!append && offset == 0L) {
            temp.outputStream().use { it.write(data) }
            return
        }
        RandomAccessFile(temp, "rw").use { raf ->
            raf.seek(offset)
            raf.write(data)
            if (raf.length() > offset + data.size) raf.setLength(offset + data.size)
        }
    }
    override fun truncateTemp() {
        runCatching { temp.delete() }
        runCatching { bindingFile.delete() }
    }
    override fun tempSha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        temp.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    override fun validateTemp(): String? = validate(temp)
    override fun installTemp(meta: HdPackMetadata): HdImportResult = install(temp, meta)
    override fun discardTemp() {
        runCatching { temp.delete() }
        runCatching { bindingFile.delete() }
    }
    override fun removeInstalled(): Boolean = remove()

    override fun load(): HdBinding? = try {
        if (!bindingFile.isFile) null else {
            val o = JSONObject(bindingFile.readText(Charsets.UTF_8))
            val version = o.optString("version", "")
            val sha = o.optString("sha256", "")
            val etag = o.optString("etag", "")
            if (version.isEmpty() || sha.length != 64 || etag.length < 2) null else HdBinding(version, sha, etag)
        }
    } catch (_: Exception) {
        null
    }

    override fun save(binding: HdBinding?) {
        runCatching {
            if (binding == null) {
                bindingFile.delete()
            } else {
                dir.mkdirs()
                val tmp = File(dir, "oblique-hd.download.json.tmp")
                tmp.writeText(
                    JSONObject().put("version", binding.version).put("sha256", binding.sha256)
                        .put("etag", binding.etag).toString(),
                    Charsets.UTF_8,
                )
                if (!tmp.renameTo(bindingFile)) {
                    bindingFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }
}

internal enum class HdDownloadPhase { IDLE, DOWNLOADING, PAUSED, VERIFYING, FAILED }

/**
 * 服务端鉴权/分发状态（由服务端始终判定，客户端本地登录状态不能替代）：
 *  - LOGIN_REQUIRED：客户端本地校园账号登录门槛（未登录/登录过期时不发任何请求）；
 *  - DEVICE_TOKEN_REQUIRED：401 device_token_required（设备凭据未登记/失效，不是学校登录失效）；
 *  - DEVICE_BLOCKED：403 device_blocked（设备被限制，不自动重试）；
 *  - UNAVAILABLE：503 hd_download_disabled（下载开关关闭，不自动重试）；
 *  - TEMP_UNAVAILABLE：503 hd_store_unconfigured / hd_unavailable（稍后重试）；
 *  - UPGRADE_REQUIRED：426 upgrade_required（客户端版本低于门槛）；
 *  - RATE_LIMITED：429 rate_limited（按指数退避，不并发重试）；
 *  - NOT_PUBLISHED：404 not_published（暂无资源，不无限重试）。
 */
internal enum class HdDeniedReason {
    NONE, LOGIN_REQUIRED, DEVICE_TOKEN_REQUIRED, DEVICE_BLOCKED, NOT_ELIGIBLE,
    UNAVAILABLE, TEMP_UNAVAILABLE, RATE_LIMITED, UPGRADE_REQUIRED, NOT_PUBLISHED,
}

internal data class HdDownloadState(
    val phase: HdDownloadPhase = HdDownloadPhase.IDLE,
    val installedVersion: String? = null,
    val installedBaseVersion: String? = null,
    val available: HdPackMetadata? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadEnabled: Boolean = true,
    val updateAvailable: Boolean = false,
    val canResume: Boolean = false,
    val lastStatus: Int? = null,
    val message: String? = null,
    val denied: HdDeniedReason = HdDeniedReason.NONE,
    val minAppVersionCode: Int? = null,
)

/**
 * 高清扩展包模拟下载控制器（纯逻辑，可 JVM 单测）。每次 [pump] 只发一个请求、写一块数据，
 * 便于覆盖下载/暂停/续传/取消/重试/空间不足/校验失败/安装失败保留旧包等路径。
 */
internal class HdDownloadController(
    baseVersion: String,
    private val appVersionCode: Int,
    private val permissionGranted: Boolean,
    private val sink: HdDownloadSink,
    private val transport: HdDownloadTransport,
    private val safeMarginBytes: Long = 16L * 1024 * 1024,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    /** 元数据解析器：高清包默认 [HdMetadataParser]；基础包注入同一契约的基础包解析器。 */
    private val parseMeta: (String) -> HdMetaResult = HdMetadataParser::parse,
) {
    var state = HdDownloadState(installedBaseVersion = null)
        private set

    private var baseVersion: String = baseVersion
    private var permission: Boolean = permissionGranted
    private var latestMetaEtag: String? = null
    private var metaEtagMemo: String? = null
    private var boundEtag: String? = null
    private var boundVersion: String? = null
    private var boundSha: String? = null
    private var installedSha: String? = null
    private val bindingStore: HdBindingStore? = sink as? HdBindingStore
    private var rateLimitUntilMs = 0L
    private var rateLimitBackoffMs = 0L

    /** 记录当前已安装版本（由外部存储读取后注入）；[sha256] 用于旧版导入包无版本号时按内容判定是否最新。 */
    fun seedInstalled(version: String?, base: String?, sha256: String? = null) {
        installedSha = sha256?.lowercase(Locale.US)
        state = state.copy(installedVersion = version, installedBaseVersion = base)
    }

    fun checkForUpdate(forceRefresh: Boolean = false): HdDownloadState {
        if (state.phase == HdDownloadPhase.DOWNLOADING || state.phase == HdDownloadPhase.PAUSED || state.phase == HdDownloadPhase.VERIFYING) {
            return state
        }
        if (!permission) {
            state = state.copy(downloadEnabled = false, updateAvailable = false, message = "当前版本未开放高清扩展包下载（无分发许可）")
            return state
        }
        if (baseVersion.isBlank()) {
            state = state.copy(downloadEnabled = false, updateAvailable = false, message = "未安装基础实景包，暂不提供高清扩展包下载")
            return state
        }
        if (nowMs() < rateLimitUntilMs) {
            val waitSec = ((rateLimitUntilMs - nowMs()) / 1000L).coerceAtLeast(1L)
            state = state.copy(denied = HdDeniedReason.RATE_LIMITED, message = "请求过于频繁，请约 $waitSec 秒后重试")
            return state
        }
        val resp = transport.fetchLatest(if (forceRefresh) null else metaEtagMemo)
        state = state.copy(lastStatus = resp.status)
        return when (resp.status) {
            304 -> {
                clearRateLimit()
                state = state.copy(
                    denied = HdDeniedReason.NONE, minAppVersionCode = null,
                    message = if (state.installedVersion != null) "已是最新高清扩展包" else "暂无可用更新",
                )
                state
            }
            200 -> {
                clearRateLimit()
                handleMetadata(resp)
            }
            401 -> deviceTokenRequired()
            403 -> deviceBlocked()
            404 -> notPublished()
            426 -> upgradeRequired(resp)
            429 -> rateLimited("检查更新请求过于频繁，请稍后重试")
            503 -> serviceUnavailable(resp)
            0 -> {
                state = state.copy(message = "检查更新失败（网络不可用或超时），已保留当前底图或旧包", denied = HdDeniedReason.NONE)
                state
            }
            in 500..599 -> {
                state = state.copy(message = "检查更新失败（HTTP ${resp.status}，服务器暂时异常），已保留当前底图或旧包", denied = HdDeniedReason.NONE)
                state
            }
            else -> {
                state = state.copy(message = "检查更新失败（HTTP ${resp.status}），已保留当前底图或旧包", denied = HdDeniedReason.NONE)
                state
            }
        }
    }

    private fun clearRateLimit() {
        rateLimitUntilMs = 0L
        rateLimitBackoffMs = 0L
    }

    private fun noteRateLimited(): Long {
        rateLimitBackoffMs = if (rateLimitBackoffMs <= 0L) 2_000L else (rateLimitBackoffMs * 2L).coerceAtMost(60_000L)
        rateLimitUntilMs = nowMs() + rateLimitBackoffMs
        return rateLimitBackoffMs
    }

    private fun rateLimited(prefix: String): HdDownloadState {
        val waitMs = noteRateLimited()
        state = state.copy(
            denied = HdDeniedReason.RATE_LIMITED,
            message = "$prefix（约 ${(waitMs / 1000L).coerceAtLeast(1L)} 秒后可重试）",
        )
        return state
    }

    private fun deviceTokenRequired(): HdDownloadState {
        state = state.copy(
            downloadEnabled = false, available = null, updateAvailable = false,
            denied = HdDeniedReason.DEVICE_TOKEN_REQUIRED,
            message = "设备凭据尚未登记或已失效，请点击重试完成设备登记",
        )
        return state
    }

    private fun deviceBlocked(): HdDownloadState {
        state = state.copy(
            downloadEnabled = false, available = null, updateAvailable = false,
            denied = HdDeniedReason.DEVICE_BLOCKED,
            message = "当前设备已被限制下载地图资源，已保留当前底图或旧包",
        )
        return state
    }

    private fun notPublished(): HdDownloadState {
        state = state.copy(
            downloadEnabled = false, available = null, updateAvailable = false,
            denied = HdDeniedReason.NOT_PUBLISHED,
            message = "地图资源暂未发布，已保留当前底图",
        )
        return state
    }

    private fun upgradeRequired(resp: HdHttpResponse): HdDownloadState {
        val min = hdErrorMinVersion(resp)
        state = state.copy(
            downloadEnabled = false, available = null, updateAvailable = false,
            denied = HdDeniedReason.UPGRADE_REQUIRED, minAppVersionCode = min,
            message = if (min != null) "当前应用版本过低（需 versionCode 不低于 $min），请先更新南师一览后再下载高清扩展包"
            else "当前应用版本过低，请先更新南师一览后再下载高清扩展包",
        )
        return state
    }

    private fun serviceUnavailable(resp: HdHttpResponse): HdDownloadState {
        val error = hdErrorCode(resp)
        // 基础地图返回 base_download_disabled，高清返回 hd_download_disabled；两者都表示开关关闭。
        return if (error.endsWith("_download_disabled")) {
            state = state.copy(
                downloadEnabled = false, available = null, updateAvailable = false,
                denied = HdDeniedReason.UNAVAILABLE,
                message = "地图资源下载暂未开放，已保留当前底图或旧包",
            )
            state
        } else {
            state = state.copy(
                downloadEnabled = false, available = null, updateAvailable = false,
                denied = HdDeniedReason.TEMP_UNAVAILABLE,
                message = "地图服务暂时不可用，请稍后重试",
            )
            state
        }
    }

    private fun handleMetadata(resp: HdHttpResponse): HdDownloadState {
        metaEtagMemo = strongEtag(resp.etag)
        return when (val parsed = parseMeta(resp.body.toString(Charsets.UTF_8))) {
            is HdMetaResult.Disabled -> {
                state = state.copy(downloadEnabled = false, available = null, updateAvailable = false, message = parsed.reason)
                state
            }
            is HdMetaResult.Invalid -> {
                state = state.copy(available = null, updateAvailable = false, message = "高清扩展包元数据无效：${parsed.reason}")
                state
            }
            is HdMetaResult.Valid -> {
                val meta = parsed.meta
                latestMetaEtag = strongEtag(resp.etag)
                if (meta.baseVersion != baseVersion) {
                    state = state.copy(
                        downloadEnabled = false, available = null, updateAvailable = false,
                        message = "请先更新基础地图（高清包要求基础版本 ${meta.baseVersion}）",
                    )
                    return state
                }
                if (meta.minAppVersionCode > appVersionCode) {
                    state = state.copy(
                        downloadEnabled = false, available = null, updateAvailable = false,
                        message = "当前应用版本过低，请先更新南师一览后再下载高清扩展包",
                    )
                    return state
                }
                val upToDate = state.installedBaseVersion == baseVersion && (
                    state.installedVersion == meta.version ||
                        (installedSha != null && installedSha.equals(meta.sha256, ignoreCase = true))
                    )
                if (!upToDate && boundVersion == null) restoreBinding(meta)
                val resumed = sink.tempLength().takeIf {
                    it in 1 until meta.bytes && boundVersion == meta.version && boundSha == meta.sha256 && boundEtag != null
                }
                state = state.copy(
                    downloadEnabled = true, available = meta, updateAvailable = !upToDate,
                    totalBytes = meta.bytes, denied = HdDeniedReason.NONE, minAppVersionCode = null,
                    downloadedBytes = resumed ?: state.downloadedBytes,
                    canResume = resumed != null,
                    message = when {
                        upToDate -> "已是最新高清扩展包"
                        resumed != null -> "发现未完成的下载，可继续下载"
                        else -> "发现高清扩展包 ${meta.version}"
                    },
                )
                state
            }
        }
    }

    private fun strongEtag(etag: String?): String? =
        etag?.takeIf { it.length >= 2 && it.startsWith("\"") && it.endsWith("\"") }

    private fun requiredSpace(meta: HdPackMetadata, already: Long): Long {
        val remaining = (meta.bytes - already).coerceAtLeast(0L)
        return remaining + meta.bytes + safeMarginBytes
    }

    private fun fail(message: String, canResume: Boolean = false): HdDownloadState {
        state = state.copy(phase = HdDownloadPhase.FAILED, message = message, canResume = canResume)
        return state
    }

    private fun resetTemp() {
        sink.truncateTemp()
        boundEtag = null; boundVersion = null; boundSha = null
        bindingStore?.save(null)
    }

    private fun persistBinding() {
        val version = boundVersion; val sha = boundSha; val etag = boundEtag
        if (version != null && sha != null && strongEtag(etag) != null) {
            bindingStore?.save(HdBinding(version, sha, etag!!))
        }
    }

    /** 进程重启后：仅在临时文件存在且绑定与当前元数据完全一致时恢复续传资格。 */
    private fun restoreBinding(meta: HdPackMetadata) {
        val len = sink.tempLength()
        if (len <= 0L || len >= meta.bytes) return
        val binding = bindingStore?.load() ?: return
        if (binding.version != meta.version || !binding.sha256.equals(meta.sha256, ignoreCase = true)) return
        if (strongEtag(binding.etag) == null) return
        boundVersion = meta.version
        boundSha = meta.sha256
        boundEtag = binding.etag
    }

    private fun validateBeforeStart(meta: HdPackMetadata): Boolean {
        if (!permission) {
            state = state.copy(downloadEnabled = false, message = "当前版本未开放高清扩展包下载（无分发许可）")
            return false
        }
        if (meta.baseVersion != baseVersion) {
            latestMetaEtag = null
            state = state.copy(
                available = null, updateAvailable = false, downloadEnabled = false,
                message = "请先更新基础地图（高清包要求基础版本 ${meta.baseVersion}）",
            )
            return false
        }
        if (meta.minAppVersionCode > appVersionCode) {
            state = state.copy(available = null, updateAvailable = false, downloadEnabled = false, message = "当前应用版本过低，请先更新南师一览")
            return false
        }
        if (nowMs() < rateLimitUntilMs) {
            val waitSec = ((rateLimitUntilMs - nowMs()) / 1000L).coerceAtLeast(1L)
            state = state.copy(message = "请求过于频繁，请约 $waitSec 秒后重试", denied = HdDeniedReason.RATE_LIMITED)
            return false
        }
        return true
    }

    /** 用户主动开始/重试下载：只发一个分片请求后返回，后续由 [pump] 推进。force=true 用于“重新下载”。 */
    fun startDownload(force: Boolean = false): HdDownloadState {
        if (state.phase == HdDownloadPhase.DOWNLOADING || state.phase == HdDownloadPhase.VERIFYING) return state
        val meta = state.available ?: return state
        if (!validateBeforeStart(meta)) return state
        if (!force && state.installedVersion == meta.version && state.installedBaseVersion == baseVersion) {
            state = state.copy(updateAvailable = false, message = "已是最新高清扩展包")
            return state
        }
        // 临时文件只有同时绑定 version+sha256+文件响应强 ETag 时才允许续传；否则重下
        val trust = boundEtag != null && boundVersion == meta.version && boundSha == meta.sha256
        if (!trust) resetTemp()
        if (sink.tempLength() > meta.bytes) resetTemp()
        if (sink.availableBytes() < requiredSpace(meta, sink.tempLength())) {
            state = state.copy(
                phase = HdDownloadPhase.FAILED,
                updateAvailable = true,
                downloadedBytes = sink.tempLength(), totalBytes = meta.bytes,
                canResume = sink.tempLength() > 0,
                message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
            )
            return state
        }
        boundVersion = meta.version
        boundSha = meta.sha256
        state = state.copy(
            phase = HdDownloadPhase.DOWNLOADING, totalBytes = meta.bytes,
            downloadedBytes = sink.tempLength(), canResume = true, message = null, denied = HdDeniedReason.NONE,
        )
        return pump()
    }

    fun pause(): HdDownloadState {
        if (state.phase != HdDownloadPhase.DOWNLOADING) return state
        state = state.copy(phase = HdDownloadPhase.PAUSED, message = "已暂停下载")
        return state
    }

    fun resume(): HdDownloadState {
        if (state.phase != HdDownloadPhase.PAUSED) return state
        val meta = state.available ?: return state
        if (!validateBeforeStart(meta)) {
            state = state.copy(phase = HdDownloadPhase.PAUSED)
            return state
        }
        if (sink.availableBytes() < requiredSpace(meta, sink.tempLength())) {
            state = state.copy(
                phase = HdDownloadPhase.FAILED, canResume = sink.tempLength() > 0,
                message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
            )
            return state
        }
        state = state.copy(phase = HdDownloadPhase.DOWNLOADING, message = null, denied = HdDeniedReason.NONE)
        return pump()
    }

    fun cancel(): HdDownloadState {
        if (state.phase == HdDownloadPhase.IDLE || state.phase == HdDownloadPhase.VERIFYING) return state
        resetTemp()
        val available = state.available
        val stillUpdate = available != null && !(state.installedVersion == available.version && state.installedBaseVersion == baseVersion)
        state = state.copy(
            phase = HdDownloadPhase.IDLE, downloadedBytes = 0, canResume = false,
            updateAvailable = stillUpdate, message = "已取消下载，当前版本未改变",
        )
        return state
    }

    fun retry(): HdDownloadState = if (state.phase == HdDownloadPhase.FAILED) startDownload() else state

    /** 推进一个分片（Range 续传）。 */
    fun pump(): HdDownloadState {
        if (state.phase != HdDownloadPhase.DOWNLOADING) return state
        val meta = state.available ?: return fail("没有可下载的高清扩展包", false)
        if (!validateBeforeStart(meta)) {
            state = state.copy(phase = HdDownloadPhase.FAILED)
            return state
        }
        if (boundVersion != meta.version || boundSha != meta.sha256) {
            resetTemp()
            state = state.copy(downloadedBytes = 0, updateAvailable = true, message = "高清扩展包版本已变化，将重新下载")
            return state
        }
        var offset = sink.tempLength()
        if (offset > meta.bytes) {
            resetTemp(); offset = 0
        }
        if (offset > 0 && boundEtag == null) {
            resetTemp(); offset = 0
        }
        if (offset == meta.bytes) return verifyAndInstall(meta)
        if (sink.availableBytes() < requiredSpace(meta, offset)) {
            state = state.copy(
                phase = HdDownloadPhase.FAILED, downloadedBytes = offset, canResume = offset > 0,
                message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
            )
            return state
        }
        if (nowMs() < rateLimitUntilMs) {
            val waitSec = ((rateLimitUntilMs - nowMs()) / 1000L).coerceAtLeast(1L)
            state = state.copy(
                phase = HdDownloadPhase.FAILED, denied = HdDeniedReason.RATE_LIMITED,
                canResume = offset > 0, message = "下载请求过于频繁，请约 $waitSec 秒后重试",
            )
            return state
        }
        val resp = transport.fetchRange(meta.version, meta.file, offset, if (offset > 0) boundEtag else null, meta.bytes)
        state = state.copy(lastStatus = resp.status)
        return when (resp.status) {
            206 -> {
                val body = resp.body
                val total = resp.contentRangeTotal
                val start = resp.contentRangeStart
                if (start == null || start != offset || total == null || total != meta.bytes || body.isEmpty() || offset + body.size > meta.bytes) {
                    resetTemp()
                    state = state.copy(downloadedBytes = 0)
                    return fail("续传响应与本地进度不匹配，已重置临时文件", true)
                }
                val strong = strongEtag(resp.etag)
                if (strong != null) {
                    boundEtag = strong
                    persistBinding()
                } else if (boundEtag == null) {
                    resetTemp()
                    state = state.copy(downloadedBytes = 0)
                    return fail("服务器未提供强 ETag，无法安全续传，已重置临时文件", true)
                }
                clearRateLimit()
                sink.writeTemp(offset, body, append = true)
                val len = sink.tempLength()
                state = state.copy(downloadedBytes = len, totalBytes = meta.bytes, message = null)
                if (len >= meta.bytes) verifyAndInstall(meta) else state.copy(message = "正在下载（$len/${meta.bytes}）")
            }
            200 -> {
                val body = resp.body
                if (body.isEmpty() || body.size > meta.bytes) {
                    resetTemp()
                    return fail("高清扩展包响应为空或大小不符，已丢弃", false)
                }
                clearRateLimit()
                sink.writeTemp(0, body, append = false)
                boundEtag = strongEtag(resp.etag)
                persistBinding()
                val len = sink.tempLength()
                state = state.copy(downloadedBytes = len, totalBytes = meta.bytes, message = null)
                if (len >= meta.bytes) verifyAndInstall(meta) else state.copy(message = "正在下载（$len/${meta.bytes}）")
            }
            416 -> {
                if (offset == meta.bytes) {
                    verifyAndInstall(meta)
                } else {
                    resetTemp()
                    state = state.copy(downloadedBytes = 0)
                    fail("续传位置失效（416），已重置临时文件并保留原高清包/基础底图", true)
                }
            }
            412 -> {
                resetTemp()
                latestMetaEtag = null
                state = state.copy(downloadedBytes = 0)
                fail("远端高清包已更新（412），已重置临时文件，可重新下载", true)
            }
            401 -> {
                // device_token_required：设备凭据未登记/失效；保留临时文件与绑定，完成设备初始化后可续传。
                state = state.copy(denied = HdDeniedReason.DEVICE_TOKEN_REQUIRED, canResume = sink.tempLength() > 0)
                fail("设备凭据尚未登记或已失效，请点击重试完成设备登记后继续下载", sink.tempLength() > 0)
            }
            403 -> {
                resetTemp()
                state = state.copy(downloadEnabled = false, downloadedBytes = 0, denied = HdDeniedReason.DEVICE_BLOCKED)
                fail("当前设备已被限制下载地图资源，已保留当前版本")
            }
            426 -> {
                val min = hdErrorMinVersion(resp)
                state = state.copy(
                    downloadEnabled = false, denied = HdDeniedReason.UPGRADE_REQUIRED, minAppVersionCode = min,
                    canResume = sink.tempLength() > 0,
                )
                fail(
                    if (min != null) "当前应用版本过低（需 versionCode 不低于 $min），请先更新南师一览" else "当前应用版本过低，请先更新南师一览",
                    sink.tempLength() > 0,
                )
            }
            429 -> {
                val waitMs = noteRateLimited()
                state = state.copy(denied = HdDeniedReason.RATE_LIMITED, canResume = sink.tempLength() > 0)
                fail("下载请求过于频繁，约 ${(waitMs / 1000L).coerceAtLeast(1L)} 秒后可重试", sink.tempLength() > 0)
            }
            503 -> {
                val code = hdErrorCode(resp)
                val disabled = code.endsWith("_download_disabled")
                state = state.copy(
                    downloadEnabled = if (disabled) false else state.downloadEnabled,
                    denied = if (disabled) HdDeniedReason.UNAVAILABLE else HdDeniedReason.TEMP_UNAVAILABLE,
                    canResume = sink.tempLength() > 0,
                )
                fail(
                    if (disabled) "地图资源下载暂未开放，已保留当前版本" else "地图服务暂时不可用，请稍后重试，已保留当前版本",
                    sink.tempLength() > 0,
                )
            }
            404 -> {
                val code = hdErrorCode(resp)
                resetTemp()
                state = state.copy(
                    downloadedBytes = 0,
                    denied = if (code == "not_published") HdDeniedReason.NOT_PUBLISHED else HdDeniedReason.NONE,
                )
                fail(if (code == "not_published") "地图资源暂未发布，已保留当前版本" else "地图文件不存在（404），已保留当前版本")
            }
            0 -> fail("网络连接失败或超时，已保留当前版本，请检查网络后重试", sink.tempLength() > 0)
            in 500..599 -> fail("服务器暂时异常（HTTP ${resp.status}），已保留当前版本，请稍后重试", sink.tempLength() > 0)
            else -> fail("下载失败（HTTP ${resp.status}），已保留当前版本", sink.tempLength() > 0)
        }
    }

    private fun verifyAndInstall(meta: HdPackMetadata): HdDownloadState {
        state = state.copy(phase = HdDownloadPhase.VERIFYING, downloadedBytes = sink.tempLength(), totalBytes = meta.bytes)
        if (sink.tempLength() != meta.bytes) return verifyFailed("文件大小不符")
        if (!sink.tempSha256().equals(meta.sha256, ignoreCase = true)) return verifyFailed("SHA-256 校验失败")
        sink.validateTemp()?.let { return verifyFailed(it) }
        val result = sink.installTemp(meta)
        if (!result.ok) {
            resetTemp()
            state = state.copy(downloadedBytes = 0)
            return fail(result.message.ifBlank { "安装失败，已保留原高清包或基础底图" })
        }
        resetTemp()
        installedSha = meta.sha256
        state = state.copy(
            phase = HdDownloadPhase.IDLE, installedVersion = meta.version, installedBaseVersion = baseVersion,
            available = meta, updateAvailable = false, downloadedBytes = 0, totalBytes = meta.bytes,
            canResume = false, message = "高清扩展包 ${meta.version} 已安装",
        )
        return state
    }

    private fun verifyFailed(reason: String): HdDownloadState {
        resetTemp()
        state = state.copy(downloadedBytes = 0)
        return fail("校验失败：$reason；已丢弃损坏文件并保留原高清包/基础底图")
    }

    /** 删除已安装高清包：停止任务、清除临时文件、保留基础地图，不自动重新下载。 */
    fun removeInstalled(): HdDownloadState {
        resetTemp()
        val ok = sink.removeInstalled()
        if (ok) installedSha = null
        state = if (ok) {
            state.copy(
                phase = HdDownloadPhase.IDLE, installedVersion = null, installedBaseVersion = null,
                downloadedBytes = 0, canResume = false, denied = HdDeniedReason.NONE,
                updateAvailable = state.available != null,
                message = "已删除高清扩展包，基础地图仍可离线使用",
            )
        } else {
            state.copy(message = "删除高清扩展包失败，已保留当前版本")
        }
        return state
    }

    /** 重新登录/授权恢复后：保留已下载临时分片，清除“登录过期”标记并回到可继续/下载状态。 */
    fun onAuthRefreshed(): HdDownloadState {
        if (state.denied == HdDeniedReason.LOGIN_REQUIRED || state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED) {
            val resumable = state.phase == HdDownloadPhase.FAILED && sink.tempLength() > 0
            state = state.copy(
                denied = HdDeniedReason.NONE, downloadEnabled = permission, minAppVersionCode = null,
                phase = if (resumable) HdDownloadPhase.PAUSED else HdDownloadPhase.IDLE,
                canResume = resumable, message = if (resumable) "登录状态已恢复，可继续下载" else null,
            )
        }
        return state
    }

    /** 退出登录或切换账号：停止旧任务、丢弃临时分片/续传绑定与授权状态，不让新账号接续旧会话。 */
    fun onAccountChanged(): HdDownloadState {
        resetTemp()
        clearRateLimit()
        latestMetaEtag = null; metaEtagMemo = null
        state = state.copy(
            minAppVersionCode = null, downloadEnabled = permission,
            phase = HdDownloadPhase.IDLE, available = null, downloadedBytes = 0, totalBytes = 0,
            canResume = false, updateAvailable = false, denied = HdDeniedReason.NONE,
            lastStatus = null, message = null,
        )
        return state
    }

    /** 基础数据版本变化：旧包停用但保留文件，清除可用意图，不自动联网。 */
    fun onBaseVersionChanged(newBaseVersion: String): HdDownloadState {
        baseVersion = newBaseVersion
        val mismatch = state.installedBaseVersion != null && state.installedBaseVersion != newBaseVersion
        resetTemp()
        clearRateLimit()
        latestMetaEtag = null; metaEtagMemo = null
        state = state.copy(
            phase = HdDownloadPhase.IDLE, minAppVersionCode = null,
            installedVersion = if (mismatch) null else state.installedVersion,
            installedBaseVersion = if (mismatch) null else state.installedBaseVersion,
            available = null, updateAvailable = false, downloadedBytes = 0, canResume = false,
            denied = HdDeniedReason.NONE,
            message = if (mismatch) "基础地图已更新，旧高清扩展包已停用并保留；请重新检查更新"
            else "基础地图版本已更新，请重新检查高清扩展包",
        )
        return state
    }

    /** 分发权限关闭：立即停止下载并禁止继续请求文件，保留已安装版本/基础底图。 */
    fun onPermissionRevoked(): HdDownloadState {
        permission = false
        if (state.phase == HdDownloadPhase.DOWNLOADING || state.phase == HdDownloadPhase.PAUSED) {
            state = state.copy(phase = HdDownloadPhase.PAUSED, downloadEnabled = false, message = "下载权限已关闭，已暂停下载")
        } else {
            state = state.copy(downloadEnabled = false, updateAvailable = false, message = "下载权限已关闭，已保留当前版本")
        }
        return state
    }
}
