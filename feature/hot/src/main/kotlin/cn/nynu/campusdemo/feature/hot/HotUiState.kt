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
    /** 打开详情时锁定的帖子内容：普通榜单更新丢掉该帖时仍维持详情，不把读者踢回列表。 */
    val detailEntry: HotEntry? = null,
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
    /**
     * 应用一次最新榜读取结果。
     *
     * [preserveOpenDetail] 为 true 表示这是后台自动复查：读者正停在最新榜详情时，
     * 普通榜单更新（新一期榜单不再包含该帖）不得清掉详情把读者踢回列表，继续用已收到的
     * [detailEntry] 展示；内容下架（hiddenChanged）或停止展示不走这个保护。
     */
    fun finishLatest(read: HotLatestRead?, preserveOpenDetail: Boolean = false): HotUiState {
        val board = read?.board
        if (board == null) {
            val fallback = if (panel is HotPanelState.Ready) panel else HotPanelState.Unavailable
            return copy(panel = fallback, refreshing = false)
        }
        val openId = detailId
        val keepOpen = preserveOpenDetail && snapshotId == null && openId != null
        val nextDetailId = if (keepOpen) openId else latestDetailPresentIn(board)
        val nextDetail = when {
            nextDetailId == null -> null
            snapshotId != null -> detailEntry?.takeIf { it.threadId == nextDetailId }
            else -> board.items.firstOrNull { it.threadId == nextDetailId }
                ?: detailEntry?.takeIf { keepOpen && it.threadId == nextDetailId }
        }
        return copy(
            panel = HotPanelState.Ready(board, read.cacheNote),
            refreshing = false,
            detailId = nextDetailId,
            detailEntry = nextDetail,
        )
    }

    fun replaceDisplayedLatest(board: HotBoard): HotUiState {
        val previous = panel as? HotPanelState.Ready ?: return this
        val nextDetailId = latestDetailPresentIn(board)
        val nextDetail = when {
            nextDetailId == null -> null
            snapshotId != null -> detailEntry?.takeIf { it.threadId == nextDetailId }
            else -> board.items.firstOrNull { it.threadId == nextDetailId }
                ?: detailEntry?.takeIf { it.threadId == nextDetailId }
        }
        return copy(
            panel = HotPanelState.Ready(board, previous.cacheNote),
            detailId = nextDetailId,
            detailEntry = nextDetail,
        )
    }

    private fun latestDetailPresentIn(board: HotBoard): String? =
        if (snapshotId != null) detailId else detailId?.takeIf { id -> board.items.any { it.threadId == id } }

    fun withSnapshot(board: HotBoard): HotUiState {
        val nextDetailId = detailId?.takeIf { id -> board.items.any { it.threadId == id } }
        return copy(
            snapshotBoard = board,
            snapshotLoading = false,
            snapshotFailed = false,
            detailId = nextDetailId,
            detailEntry = nextDetailId?.let { id -> board.items.firstOrNull { it.threadId == id } },
        )
    }

    fun navigation(): HotNavigation = HotNavigation(historyOpen, detailId, snapshotId)
}

internal val HotLatestRead.cacheNote: String?
    get() = if (fresh) null else board?.let(::hotCacheNote)
