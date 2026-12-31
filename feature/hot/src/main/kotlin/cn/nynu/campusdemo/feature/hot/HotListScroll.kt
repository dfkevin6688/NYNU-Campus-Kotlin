package cn.nynu.campusdemo.feature.hot

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 热点各列表分支（今日榜、历史目录、当前历史期榜单）各自独立、可保存的滚动状态。
 *
 * 列表条目 key 沿用帖子的 `threadId`（历史目录为 `history-snap-<id>` 等）。滚动时记录首个
 * 可见条目的 key 与像素偏移；重新进入列表或榜单更新后按同一规则恢复：
 * 1. 原条目仍在当前列表 → 定位到它的新位置并保留像素偏移；
 * 2. 原条目已消失 → 定位到旧位置附近仍然存在的条目（从近到远找相邻 key）；
 * 3. 都没有 → 回到原序号附近的有效位置。
 *
 * 顶部返回、系统返回、横竖屏重建都使用同一套按 key 恢复的规则，不依赖易失的下标。
 */
internal class HotListScrollState(
    anchorKey: String? = null,
    anchorIndex: Int = 0,
    anchorOffset: Int = 0,
    candidates: List<String> = emptyList(),
) {
    val listState = LazyListState()

    var anchorKey: String? = anchorKey
        private set
    var anchorIndex: Int = anchorIndex
        private set
    var anchorOffset: Int = anchorOffset
        private set
    var candidates: List<String> = candidates
        private set

    /** 当前布局对应的 key 顺序，由绑定 Composable 在每次内容变化后更新。 */
    var boundKeys: List<String> = emptyList()

    /** 记录当前布局中首个可见条目的 key 与像素偏移。 */
    fun capture() {
        val index = listState.firstVisibleItemIndex
        val offset = listState.firstVisibleItemScrollOffset.coerceAtLeast(0)
        val keys = boundKeys
        // layoutInfo 可能在滚动边界多保留一个已滑出的条目，以 firstVisibleItemIndex 为准再取对应 key。
        val visibleKey = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key?.toString()
        val key = visibleKey ?: keys.getOrNull(index) ?: return
        anchorKey = key
        anchorIndex = index
        anchorOffset = offset
        candidates = buildList {
            add(key)
            for (step in 1..CANDIDATE_RADIUS) {
                keys.getOrNull(index + step)?.let(::add)
                keys.getOrNull(index - step)?.let(::add)
            }
        }
    }

    /** 切换历史期时从顶部开始：清掉旧锚点。 */
    fun resetToTop() {
        anchorKey = null
        anchorIndex = 0
        anchorOffset = 0
        candidates = emptyList()
    }

    /**
     * 按锚点恢复滚动位置。须在列表内容（[keys]）已经确定后调用；空列表或尚无锚点时回到顶部。
     */
    suspend fun restore(keys: List<String>) {
        boundKeys = keys
        if (keys.isEmpty()) {
            listState.scrollToItem(0, 0)
            return
        }
        val key = anchorKey
        if (key != null) {
            val exact = keys.indexOf(key)
            if (exact >= 0) {
                listState.scrollToItem(exact, anchorOffset.coerceIn(0, MAX_RESTORE_OFFSET_PX))
                anchorIndex = exact
                return
            }
            val nearby = candidates.asSequence().drop(1)
                .map { keys.indexOf(it) }
                .firstOrNull { it >= 0 }
            if (nearby != null) {
                listState.scrollToItem(nearby, 0)
                anchorKey = keys[nearby]
                anchorIndex = nearby
                anchorOffset = 0
                return
            }
        }
        val target = anchorIndex.coerceIn(0, keys.lastIndex)
        listState.scrollToItem(target, 0)
        anchorKey = keys[target]
        anchorIndex = target
        anchorOffset = 0
    }

    companion object {
        private const val CANDIDATE_RADIUS = 6
        private const val MAX_RESTORE_OFFSET_PX = 4000

        val Saver: Saver<HotListScrollState, Any> = listSaver(
            save = { state ->
                listOf(
                    state.anchorKey ?: "",
                    state.anchorIndex,
                    state.anchorOffset,
                    ArrayList(state.candidates),
                )
            },
            restore = { saved ->
                HotListScrollState(
                    anchorKey = (saved.getOrNull(0) as? String)?.takeIf { it.isNotEmpty() },
                    anchorIndex = saved.getOrNull(1) as? Int ?: 0,
                    anchorOffset = saved.getOrNull(2) as? Int ?: 0,
                    candidates = (saved.getOrNull(3) as? List<*>)?.filterIsInstance<String>().orEmpty(),
                )
            },
        )
    }
}

/**
 * 把 [scroll] 绑定到当前列表内容 [keys]：内容就绪后先按锚点恢复，再持续记录滚动位置。
 * 传入 null 表示该列表不使用提升后的滚动状态（如调试/预览流程）。
 */
@Composable
internal fun HotListScrollBinding(scroll: HotListScrollState?, keys: List<String>) {
    if (scroll == null) return
    SideEffect { scroll.boundKeys = keys }
    // 离开列表（进入详情/历史/退出）或列表内容被新榜替换时，在旧布局仍在时立即记下锚点；
    // 不依赖异步滚动回调已经送达，顶部返回、系统返回与内容更新都走同一锚点。
    DisposableEffect(scroll, keys) {
        onDispose { scroll.capture() }
    }
    LaunchedEffect(scroll, keys) {
        scroll.restore(keys)
        snapshotFlow { scroll.listState.firstVisibleItemIndex to scroll.listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { scroll.capture() }
    }
}
