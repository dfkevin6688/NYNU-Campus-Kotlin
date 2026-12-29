package cn.nynu.campusdemo.feature.hot

internal sealed interface HotPanelState {
    data object Loading : HotPanelState
    data class Ready(val board: HotBoard, val cacheNote: String?) : HotPanelState
    data object Disabled : HotPanelState
    data object Unavailable : HotPanelState
}

/** 仅保存可序列化/可恢复的页面导航位置。 */
internal data class HotNavigation(
    val historyOpen: Boolean = false,
    val detailId: String? = null,
    val snapshotId: Long? = null,
)

internal data class HotUiState(
    val panel: HotPanelState = HotPanelState.Loading,
    val refreshing: Boolean = false,
    val historyOpen: Boolean = false,
    val detailId: String? = null,
    val snapshotId: Long? = null,
    val historyEntries: List<HotHistoryEntry> = emptyList(),
    val historyLoading: Boolean = false,
    val historyFailed: Boolean = false,
    val historyLoadingMore: Boolean = false,
    val historyHasMore: Boolean = false,
    val historyNextBefore: Long = 0L,
    val historyLoaded: Boolean = false,
    val snapshotBoard: HotBoard? = null,
    val snapshotLoading: Boolean = false,
    val snapshotFailed: Boolean = false,
) {
    fun finishLatest(read: HotLatestRead?): HotUiState {
        val board = read?.board
        if (board == null) {
            val fallback = if (panel is HotPanelState.Ready) panel else HotPanelState.Unavailable
            return copy(panel = fallback, refreshing = false)
        }
        return copy(
            panel = HotPanelState.Ready(board, read.cacheNote),
            refreshing = false,
            detailId = latestDetailPresentIn(board),
        )
    }

    fun replaceDisplayedLatest(board: HotBoard): HotUiState {
        val previous = panel as? HotPanelState.Ready ?: return this
        return copy(panel = HotPanelState.Ready(board, previous.cacheNote), detailId = latestDetailPresentIn(board))
    }

    private fun latestDetailPresentIn(board: HotBoard): String? =
        if (snapshotId != null) detailId else detailId?.takeIf { id -> board.items.any { it.threadId == id } }

    fun withSnapshot(board: HotBoard): HotUiState = copy(
        snapshotBoard = board,
        snapshotLoading = false,
        snapshotFailed = false,
        detailId = detailId?.takeIf { id -> board.items.any { it.threadId == id } },
    )

    fun navigation(): HotNavigation = HotNavigation(historyOpen, detailId, snapshotId)
}

internal val HotLatestRead.cacheNote: String?
    get() = if (fresh) null else board?.let(::hotCacheNote)
