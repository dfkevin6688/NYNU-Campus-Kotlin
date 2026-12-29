package cn.nynu.campusdemo.feature.hot

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.core.request.RequestRevision
import cn.nynu.campusdemo.core.request.attemptRequest

/** 随包示例热点快照的数据来源；测试注入假实现，不读取真实 assets。 */
internal interface HotSeedSource {
    suspend fun load(): HotBoard
}

internal class AssetHotSeedSource(context: Context) : HotSeedSource {
    private val app = context.applicationContext
    override suspend fun load(): HotBoard = withContext(Dispatchers.IO) { loadHotSeed(app) }
}

internal fun loadHotSeed(context: Context): HotBoard =
    context.assets.open("hot-seed.json").bufferedReader().use { parseHotBoard(it.readText()) }

internal sealed interface HotSeedState {
    data object Loading : HotSeedState
    data class Ready(val board: HotBoard) : HotSeedState
    data object Failed : HotSeedState
}

/**
 * State holder for the bundled seed/demo hot page: owns loading, failure, retry and
 * lifecycle invalidation so the Composable never reads assets or parses JSON itself.
 */
internal class HotSeedController(
    private val source: HotSeedSource,
    private val scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow<HotSeedState>(HotSeedState.Loading)
    val state = mutable.asStateFlow()
    private val revision = RequestRevision()
    private var job: Job? = null
    private var closed = false

    fun start() {
        if (closed) return
        if (job?.isActive == true || mutable.value is HotSeedState.Ready) return
        load()
    }

    fun retry() {
        if (closed) return
        load()
    }

    private fun load() {
        val ticket = revision.next()
        mutable.value = HotSeedState.Loading
        job?.cancel()
        job = scope.launch {
            val result = attemptRequest { source.load() }
            if (closed || !ticket.isActive) return@launch
            result.fold(
                onSuccess = { board -> mutable.value = HotSeedState.Ready(board) },
                onFailure = { mutable.value = HotSeedState.Failed },
            )
        }
    }

    fun close() {
        if (closed) return
        closed = true
        revision.invalidate()
        job?.cancel()
        job = null
    }
}
