package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CancellationException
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

private sealed interface HdPumpStep {
    data class Done(val state: HdDownloadState) : HdPumpStep
    data class Fetch(val offset: Long, val ifRange: String?) : HdPumpStep
}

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
    /** 当前下载任务在资源目录协调器中的租约；为空时保持旧单实例测试/调用兼容。 */
    @Volatile private var activeLease: MapResourceLease? = null

    internal fun bindLease(lease: MapResourceLease?) {
        activeLease = lease
    }

    /** 旧任务被销毁、切号、删除或新宿主接管后，租约失效，迟到回包不得再写文件或切指针。 */
    private fun leaseCurrent(lease: MapResourceLease?): Boolean = lease == null || lease.isActive()

    private fun <T> guardedBy(lease: MapResourceLease?, block: () -> T): T? =
        if (lease == null) block() else lease.runIfActive(block)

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
        val resp = try {
            transport.fetchLatest(if (forceRefresh) null else metaEtagMemo)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state = state.copy(
                lastStatus = 0, denied = HdDeniedReason.NONE,
                message = "检查更新失败（网络不可用或超时），已保留当前底图或旧包",
            )
            return state
        }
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
                val resumed = tempLength().takeIf {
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

    private fun tempLength(): Long = try {
        sink.tempLength()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0L
    }

    private fun tempLengthOrNull(): Long? = try {
        sink.tempLength()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun availableBytes(): Long = try {
        sink.availableBytes()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0L
    }

    private fun truncateTempSafely() {
        try {
            sink.truncateTemp()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 清理失败不掩盖已有失败状态；旧包/基础底图不受影响。
        }
    }

    /** 宿主工作线程兜底：把本地文件 I/O 异常收敛为可重试的 FAILED，保留旧包与已写分片。 */
    internal fun failLocalIo(
        message: String = "下载失败：本地文件读写异常，已保留原高清包或基础底图，可重试",
    ): HdDownloadState {
        val len = tempLength()
        val total = state.available?.bytes ?: state.totalBytes
        val resumable = len in 1 until (if (total > 0) total else Long.MAX_VALUE) &&
            boundEtag != null && boundVersion == state.available?.version && boundSha == state.available?.sha256
        state = state.copy(
            phase = HdDownloadPhase.FAILED,
            downloadedBytes = if (total > 0 && len > total) 0 else len,
            totalBytes = if (total > 0) total else state.totalBytes,
            canResume = resumable,
            message = message,
        )
        return state
    }

    private fun writeFailed(meta: HdPackMetadata, lease: MapResourceLease?): HdDownloadState {
        var len = tempLength()
        if (len > meta.bytes) {
            resetTemp(lease)
            len = 0
        }
        val resumable = len in 1 until meta.bytes && boundEtag != null &&
            boundVersion == meta.version && boundSha == meta.sha256
        state = state.copy(
            phase = HdDownloadPhase.FAILED,
            downloadedBytes = len,
            totalBytes = meta.bytes,
            canResume = resumable,
            message = if (len > 0) {
                "写入临时文件失败，已保存 $len/${meta.bytes} 字节并保留原高清包/基础底图，可重试"
            } else {
                "写入临时文件失败，已保留原高清包/基础底图，请检查存储空间后重试"
            },
        )
        return state
    }

    private fun verifyReadFailed(meta: HdPackMetadata): HdDownloadState {
        val len = tempLength().let { if (it in 0..meta.bytes) it else 0 }
        val resumable = len in 1..meta.bytes && boundEtag != null &&
            boundVersion == meta.version && boundSha == meta.sha256
        state = state.copy(
            phase = HdDownloadPhase.FAILED,
            downloadedBytes = len,
            totalBytes = meta.bytes,
            canResume = resumable,
            message = "校验失败：读取临时文件异常，已保留原高清包/基础底图，可重试",
        )
        return state
    }

    private fun resetTemp(lease: MapResourceLease? = null) {
        val apply = {
            truncateTempSafely()
            boundEtag = null; boundVersion = null; boundSha = null
            try {
                bindingStore?.save(null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 绑定清理失败不掩盖当前失败状态；下次绑定不一致时不会续传。
            }
        }
        if (lease == null) {
            apply()
        } else {
            // 旧租约已失效时不得清理新任务正在使用的临时分片与绑定。
            lease.runIfActive(apply)
        }
    }

    private fun persistBinding() {
        val version = boundVersion; val sha = boundSha; val etag = boundEtag
        if (version != null && sha != null && strongEtag(etag) != null) {
            try {
                bindingStore?.save(HdBinding(version, sha, etag!!))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 绑定写入失败只影响后续续传资格，不影响已写入分片。
            }
        }
    }

    /** 进程重启后：仅在临时文件存在且绑定与当前元数据完全一致时恢复续传资格。 */
    private fun restoreBinding(meta: HdPackMetadata) {
        val len = tempLength()
        if (len <= 0L || len >= meta.bytes) return
        val binding = try {
            bindingStore?.load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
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
    fun startDownload(force: Boolean = false, lease: MapResourceLease? = activeLease): HdDownloadState {
        activeLease = lease
        if (!leaseCurrent(lease)) return state
        if (state.phase == HdDownloadPhase.DOWNLOADING || state.phase == HdDownloadPhase.VERIFYING) return state
        val prepared = guardedBy(lease) {
            if (state.phase == HdDownloadPhase.DOWNLOADING || state.phase == HdDownloadPhase.VERIFYING) {
                return@guardedBy state
            }
            val meta = state.available ?: return@guardedBy state
            if (!validateBeforeStart(meta)) return@guardedBy state
            if (!force && state.installedVersion == meta.version && state.installedBaseVersion == baseVersion) {
                state = state.copy(updateAvailable = false, message = "已是最新高清扩展包")
                return@guardedBy state
            }
            // 临时文件只有同时绑定 version+sha256+文件响应强 ETag 时才允许续传；否则重下
            val trust = boundEtag != null && boundVersion == meta.version && boundSha == meta.sha256
            if (!trust) resetTemp(lease)
            if (tempLength() > meta.bytes) resetTemp(lease)
            if (availableBytes() < requiredSpace(meta, tempLength())) {
                state = state.copy(
                    phase = HdDownloadPhase.FAILED,
                    updateAvailable = true,
                    downloadedBytes = tempLength(), totalBytes = meta.bytes,
                    canResume = tempLength() > 0,
                    message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
                )
                return@guardedBy state
            }
            boundVersion = meta.version
            boundSha = meta.sha256
            state = state.copy(
                phase = HdDownloadPhase.DOWNLOADING, totalBytes = meta.bytes,
                downloadedBytes = tempLength(), canResume = true, message = null, denied = HdDeniedReason.NONE,
            )
            state
        } ?: return state
        return if (prepared.phase == HdDownloadPhase.DOWNLOADING) pump() else prepared
    }

    fun pause(): HdDownloadState {
        if (state.phase != HdDownloadPhase.DOWNLOADING) return state
        state = state.copy(phase = HdDownloadPhase.PAUSED, message = "已暂停下载")
        return state
    }

    fun resume(lease: MapResourceLease? = activeLease): HdDownloadState {
        activeLease = lease
        if (!leaseCurrent(lease)) return state
        if (state.phase != HdDownloadPhase.PAUSED) return state
        val prepared = guardedBy(lease) {
            if (state.phase != HdDownloadPhase.PAUSED) return@guardedBy state
            val meta = state.available ?: return@guardedBy state
            if (!validateBeforeStart(meta)) {
                state = state.copy(phase = HdDownloadPhase.PAUSED)
                return@guardedBy state
            }
            if (availableBytes() < requiredSpace(meta, tempLength())) {
                state = state.copy(
                    phase = HdDownloadPhase.FAILED, canResume = tempLength() > 0,
                    message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
                )
                return@guardedBy state
            }
            state = state.copy(phase = HdDownloadPhase.DOWNLOADING, message = null, denied = HdDeniedReason.NONE)
            state
        } ?: return state
        return if (prepared.phase == HdDownloadPhase.DOWNLOADING) pump() else prepared
    }

    fun cancel(lease: MapResourceLease? = activeLease): HdDownloadState {
        return guardedBy(lease) {
            if (state.phase == HdDownloadPhase.IDLE || state.phase == HdDownloadPhase.VERIFYING) return@guardedBy state
            resetTemp(lease)
            val available = state.available
            val stillUpdate = available != null && !(state.installedVersion == available.version && state.installedBaseVersion == baseVersion)
            state = state.copy(
                phase = HdDownloadPhase.IDLE, downloadedBytes = 0, canResume = false,
                updateAvailable = stillUpdate, message = "已取消下载，当前版本未改变",
            )
            state
        } ?: state
    }

    fun retry(lease: MapResourceLease? = activeLease): HdDownloadState =
        if (state.phase == HdDownloadPhase.FAILED) startDownload(lease = lease) else state

    /** 推进一个分片（Range 续传）。网络请求在锁外；本地写文件、校验、安装与提交都在租约串行区内。 */
    fun pump(): HdDownloadState {
        val lease = activeLease
        if (!leaseCurrent(lease)) return state
        val step = guardedBy(lease) {
            if (state.phase != HdDownloadPhase.DOWNLOADING) return@guardedBy HdPumpStep.Done(state)
            val meta = state.available ?: return@guardedBy HdPumpStep.Done(fail("没有可下载的高清扩展包", false))
            if (!validateBeforeStart(meta)) {
                state = state.copy(phase = HdDownloadPhase.FAILED)
                return@guardedBy HdPumpStep.Done(state)
            }
            if (boundVersion != meta.version || boundSha != meta.sha256) {
                resetTemp(lease)
                state = state.copy(downloadedBytes = 0, updateAvailable = true, message = "高清扩展包版本已变化，将重新下载")
                return@guardedBy HdPumpStep.Done(state)
            }
            var offset = tempLength()
            if (offset > meta.bytes) {
                resetTemp(lease); offset = 0
            }
            if (offset > 0 && boundEtag == null) {
                resetTemp(lease); offset = 0
            }
            if (offset == meta.bytes) return@guardedBy HdPumpStep.Done(verifyAndInstallLocked(meta, lease))
            if (availableBytes() < requiredSpace(meta, offset)) {
                state = state.copy(
                    phase = HdDownloadPhase.FAILED, downloadedBytes = offset, canResume = offset > 0,
                    message = "存储空间不足：需预留下载量、安装副本与 16MB 余量，已保留原高清包/基础底图",
                )
                return@guardedBy HdPumpStep.Done(state)
            }
            if (nowMs() < rateLimitUntilMs) {
                val waitSec = ((rateLimitUntilMs - nowMs()) / 1000L).coerceAtLeast(1L)
                state = state.copy(
                    phase = HdDownloadPhase.FAILED, denied = HdDeniedReason.RATE_LIMITED,
                    canResume = offset > 0, message = "下载请求过于频繁，请约 $waitSec 秒后重试",
                )
                return@guardedBy HdPumpStep.Done(state)
            }
            HdPumpStep.Fetch(offset, if (offset > 0) boundEtag else null)
        } ?: return state
        when (step) {
            is HdPumpStep.Done -> return step.state
            is HdPumpStep.Fetch -> {
                val offset = step.offset
                val meta = state.available ?: return state
                val resp = try {
                    transport.fetchRange(meta.version, meta.file, offset, step.ifRange, meta.bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return guardedBy(lease) {
                        state = state.copy(lastStatus = 0)
                        fail("读取下载响应失败，已保留当前版本，请稍后重试", tempLength() > 0)
                    } ?: state
                }
                return guardedBy(lease) {
                    state = state.copy(lastStatus = resp.status)
                    when (resp.status) {
                        206 -> {
                            val body = resp.body
                            val total = resp.contentRangeTotal
                            val start = resp.contentRangeStart
                            if (start == null || start != offset || total == null || total != meta.bytes || body.isEmpty() || offset + body.size > meta.bytes) {
                                resetTemp(lease)
                                state = state.copy(downloadedBytes = 0)
                                return@guardedBy fail("续传响应与本地进度不匹配，已重置临时文件", true)
                            }
                            val strong = strongEtag(resp.etag)
                            if (strong != null) {
                                boundEtag = strong
                                persistBinding()
                            } else if (boundEtag == null) {
                                resetTemp(lease)
                                state = state.copy(downloadedBytes = 0)
                                return@guardedBy fail("服务器未提供强 ETag，无法安全续传，已重置临时文件", true)
                            }
                            clearRateLimit()
                            val wrote = try {
                                sink.writeTemp(offset, body, append = true)
                                true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                            if (!wrote) return@guardedBy writeFailed(meta, lease)
                            val len = tempLength()
                            state = state.copy(downloadedBytes = len, totalBytes = meta.bytes, message = null)
                            if (len >= meta.bytes) verifyAndInstallLocked(meta, lease) else state.copy(message = "正在下载（$len/${meta.bytes}）")
                        }
                        200 -> {
                            val body = resp.body
                            if (body.isEmpty() || body.size > meta.bytes) {
                                resetTemp(lease)
                                return@guardedBy fail("高清扩展包响应为空或大小不符，已丢弃", false)
                            }
                            // 续传时服务端忽略 Range 返回 200 且只给出一片时，每次都会从 0 覆盖临时文件而无法推进；
                            // 立即停止并丢弃错误分片，避免无进展循环反复下载首段。
                            if (offset > 0 && body.size.toLong() < meta.bytes) {
                                resetTemp(lease)
                                state = state.copy(downloadedBytes = 0)
                                return@guardedBy fail("服务器未按范围请求返回完整文件，下载已停止，已重置临时文件并保留原地图", false)
                            }
                            clearRateLimit()
                            val wrote = try {
                                sink.writeTemp(0, body, append = false)
                                true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                            if (!wrote) return@guardedBy writeFailed(meta, lease)
                            boundEtag = strongEtag(resp.etag)
                            persistBinding()
                            val len = tempLength()
                            state = state.copy(downloadedBytes = len, totalBytes = meta.bytes, message = null)
                            if (len >= meta.bytes) verifyAndInstallLocked(meta, lease) else state.copy(message = "正在下载（$len/${meta.bytes}）")
                        }
                        416 -> {
                            if (offset == meta.bytes) {
                                verifyAndInstallLocked(meta, lease)
                            } else {
                                resetTemp(lease)
                                state = state.copy(downloadedBytes = 0)
                                fail("续传位置失效（416），已重置临时文件并保留原高清包/基础底图", true)
                            }
                        }
                        412 -> {
                            resetTemp(lease)
                            latestMetaEtag = null
                            state = state.copy(downloadedBytes = 0)
                            fail("远端高清包已更新（412），已重置临时文件，可重新下载", true)
                        }
                        401 -> {
                            // device_token_required：设备凭据未登记/失效；保留临时文件与绑定，完成设备初始化后可续传。
                            state = state.copy(denied = HdDeniedReason.DEVICE_TOKEN_REQUIRED, canResume = tempLength() > 0)
                            fail("设备凭据尚未登记或已失效，请点击重试完成设备登记后继续下载", tempLength() > 0)
                        }
                        403 -> {
                            resetTemp(lease)
                            state = state.copy(downloadEnabled = false, downloadedBytes = 0, denied = HdDeniedReason.DEVICE_BLOCKED)
                            fail("当前设备已被限制下载地图资源，已保留当前版本")
                        }
                        426 -> {
                            val min = hdErrorMinVersion(resp)
                            state = state.copy(
                                downloadEnabled = false, denied = HdDeniedReason.UPGRADE_REQUIRED, minAppVersionCode = min,
                                canResume = tempLength() > 0,
                            )
                            fail(
                                if (min != null) "当前应用版本过低（需 versionCode 不低于 $min），请先更新南师一览" else "当前应用版本过低，请先更新南师一览",
                                tempLength() > 0,
                            )
                        }
                        429 -> {
                            val waitMs = noteRateLimited()
                            state = state.copy(denied = HdDeniedReason.RATE_LIMITED, canResume = tempLength() > 0)
                            fail("下载请求过于频繁，约 ${(waitMs / 1000L).coerceAtLeast(1L)} 秒后可重试", tempLength() > 0)
                        }
                        503 -> {
                            val code = hdErrorCode(resp)
                            val disabled = code.endsWith("_download_disabled")
                            state = state.copy(
                                downloadEnabled = if (disabled) false else state.downloadEnabled,
                                denied = if (disabled) HdDeniedReason.UNAVAILABLE else HdDeniedReason.TEMP_UNAVAILABLE,
                                canResume = tempLength() > 0,
                            )
                            fail(
                                if (disabled) "地图资源下载暂未开放，已保留当前版本" else "地图服务暂时不可用，请稍后重试，已保留当前版本",
                                tempLength() > 0,
                            )
                        }
                        404 -> {
                            val code = hdErrorCode(resp)
                            resetTemp(lease)
                            state = state.copy(
                                downloadedBytes = 0,
                                denied = if (code == "not_published") HdDeniedReason.NOT_PUBLISHED else HdDeniedReason.NONE,
                            )
                            fail(if (code == "not_published") "地图资源暂未发布，已保留当前版本" else "地图文件不存在（404），已保留当前版本")
                        }
                        0 -> fail("网络连接失败或超时，已保留当前版本，请检查网络后重试", tempLength() > 0)
                        in 500..599 -> fail("服务器暂时异常（HTTP ${resp.status}），已保留当前版本，请稍后重试", tempLength() > 0)
                        else -> fail("下载失败（HTTP ${resp.status}），已保留当前版本", tempLength() > 0)
                    }
                } ?: state
            }
        }
    }

    /** 调用方必须持有该租约目录锁（[pump] 或 [verifyAndInstall]），接管可中止校验，最终发布再次检查原操作租约。 */
    private fun verifyAndInstallLocked(meta: HdPackMetadata, lease: MapResourceLease?): HdDownloadState {
        val initialLen = tempLengthOrNull() ?: return verifyReadFailed(meta)
        state = state.copy(phase = HdDownloadPhase.VERIFYING, downloadedBytes = initialLen, totalBytes = meta.bytes)
        if (initialLen != meta.bytes) return verifyFailed("文件大小不符", lease)
        val actualSha = try {
            sink.tempSha256()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return verifyReadFailed(meta)
        }
        if (!actualSha.equals(meta.sha256, ignoreCase = true)) return verifyFailed("SHA-256 校验失败", lease)
        val validation = try {
            sink.validateTemp()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return verifyReadFailed(meta)
        }
        validation?.let { return verifyFailed(it, lease) }
        val result = try {
            if (!leaseCurrent(lease)) return state
            sink.installTemp(meta, lease)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            resetTemp(lease)
            state = state.copy(downloadedBytes = 0)
            return fail("安装失败：${e.message?.take(120).orEmpty().ifBlank { "本地文件异常" }}，已保留原高清包或基础底图")
        }
        if (!result.ok) {
            resetTemp(lease)
            state = state.copy(downloadedBytes = 0)
            return fail(result.message.ifBlank { "安装失败，已保留原高清包或基础底图" })
        }
        resetTemp(lease)
        installedSha = meta.sha256
        state = state.copy(
            phase = HdDownloadPhase.IDLE, installedVersion = meta.version, installedBaseVersion = baseVersion,
            available = meta, updateAvailable = false, downloadedBytes = 0, totalBytes = meta.bytes,
            canResume = false, message = "高清扩展包 ${meta.version} 已安装",
        )
        return state
    }

    private fun verifyFailed(reason: String, lease: MapResourceLease?): HdDownloadState {
        resetTemp(lease)
        state = state.copy(downloadedBytes = 0)
        return fail("校验失败：$reason；已丢弃损坏文件并保留原高清包/基础底图")
    }

    /** 删除已安装高清包：停止任务、清除临时文件、保留基础地图，不自动重新下载。 */
    fun removeInstalled(lease: MapResourceLease? = activeLease): HdDownloadState {
        return guardedBy(lease) {
            resetTemp(lease)
            val ok = try {
                sink.removeInstalled()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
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
            state
        } ?: state
    }

    /** 重新登录/授权恢复后：保留已下载临时分片，清除“登录过期”标记并回到可继续/下载状态。 */
    fun onAuthRefreshed(): HdDownloadState {
        if (state.denied == HdDeniedReason.LOGIN_REQUIRED || state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED) {
            val resumable = state.phase == HdDownloadPhase.FAILED && tempLength() > 0
            state = state.copy(
                denied = HdDeniedReason.NONE, downloadEnabled = permission, minAppVersionCode = null,
                phase = if (resumable) HdDownloadPhase.PAUSED else HdDownloadPhase.IDLE,
                canResume = resumable, message = if (resumable) "登录状态已恢复，可继续下载" else null,
            )
        }
        return state
    }

    /** 退出登录或切换账号：停止旧任务、丢弃临时分片/续传绑定与授权状态，不让新账号接续旧会话。 */
    fun onAccountChanged(lease: MapResourceLease? = activeLease): HdDownloadState {
        return guardedBy(lease) {
            resetTemp(lease)
            clearRateLimit()
            latestMetaEtag = null; metaEtagMemo = null
            state = state.copy(
                minAppVersionCode = null, downloadEnabled = permission,
                phase = HdDownloadPhase.IDLE, available = null, downloadedBytes = 0, totalBytes = 0,
                canResume = false, updateAvailable = false, denied = HdDeniedReason.NONE,
                lastStatus = null, message = null,
            )
            state
        } ?: state
    }

    /** 基础数据版本变化：旧包停用但保留文件，清除可用意图，不自动联网。 */
    fun onBaseVersionChanged(newBaseVersion: String, lease: MapResourceLease? = activeLease): HdDownloadState {
        return guardedBy(lease) {
            baseVersion = newBaseVersion
            val mismatch = state.installedBaseVersion != null && state.installedBaseVersion != newBaseVersion
            resetTemp(lease)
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
            state
        } ?: state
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
