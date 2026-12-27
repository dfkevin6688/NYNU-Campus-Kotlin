package cn.nynu.campusdemo.feature.map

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

/** 由下载状态机与宿主环境投影管理页状态；纯函数，供控制器发布与测试复用。 */
internal fun hdSheetStateFor(
    state: HdDownloadState,
    realAvailable: Boolean,
    login: HdLocalLogin,
    installed: HdPackInfo?,
    lastKnownBytes: Long?,
    appVersionCode: Int,
    checking: Boolean,
): HdSheetState = HdSheetState(
    realAvailable = realAvailable,
    loggedIn = login == HdLocalLogin.SignedIn,
    loginExpired = login == HdLocalLogin.Expired,
    installed = installed,
    metaAvailable = state.available != null,
    availableVersion = state.available?.version,
    metaBytes = state.available?.bytes ?: lastKnownBytes,
    updateAvailable = state.updateAvailable,
    requiresAppUpdate = state.denied == HdDeniedReason.UPGRADE_REQUIRED ||
        (state.available != null && state.available.minAppVersionCode > appVersionCode),
    minAppVersionCode = state.minAppVersionCode,
    phase = state.phase,
    downloadedBytes = state.downloadedBytes,
    totalBytes = if (state.totalBytes > 0L) state.totalBytes else (state.available?.bytes ?: 0L),
    canResume = state.canResume,
    denied = state.denied,
    checking = checking,
    message = state.message,
)
