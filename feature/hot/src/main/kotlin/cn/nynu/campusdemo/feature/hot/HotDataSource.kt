package cn.nynu.campusdemo.feature.hot

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 热点页面依赖的数据源接口；生产实现走 HotRepository，测试注入可控假实现。 */
internal interface HotSource {
    suspend fun cachedBoardWithHidden(): HotBoard?
    suspend fun isCacheFresh(): Boolean
    suspend fun fetchLatest(): HotRepository.LatestOutcome
    suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange
    suspend fun saveLatest(outcome: HotRepository.LatestOutcome.Ok): HotCacheChange =
        saveCache(outcome.raw, outcome.hiddenVersion, outcome.hiddenIds)
    suspend fun fetchHistory(limit: Int = 20, beforeId: Long = 0): HotRepository.HistoryPage
    suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>?
    fun isFresh(savedAt: Long): Boolean
    suspend fun fetchSnapshot(snapshotId: Long): HotBoard?
    suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome =
        HotSnapshotOutcome(fetchSnapshot(snapshotId), HotCacheChange(false, false))
    suspend fun readLatestForDisplay(
        outcome: HotRepository.LatestOutcome.Ok? = null,
        save: HotCacheChange? = null,
    ): HotLatestRead {
        // 合成数据源没有仓库票据时可直接返回其成功响应。
        if (outcome != null && outcome.writeToken == null && save?.applied != false) {
            return HotLatestRead(outcome.board, fresh = true)
        }
        val cached = cachedBoardWithHidden()
        return HotLatestRead(cached, fresh = cached != null && isCacheFresh())
    }
    suspend fun clearCache()
}

internal class HotRepositorySource(
    private val app: Context,
    private val environment: HotEnvironment,
) : HotSource {
    override suspend fun cachedBoardWithHidden(): HotBoard? =
        withContext(Dispatchers.IO) { HotRepository.cachedBoardWithHidden(app) }
    override suspend fun isCacheFresh(): Boolean =
        withContext(Dispatchers.IO) { HotRepository.isCacheFresh(app) }
    override suspend fun fetchLatest(): HotRepository.LatestOutcome =
        withContext(Dispatchers.IO) { HotRepository.fetchLatest(app, environment) }
    override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange =
        withContext(Dispatchers.IO) { HotRepository.saveCache(app, raw, hiddenVersion, hiddenIds) }
    override suspend fun saveLatest(outcome: HotRepository.LatestOutcome.Ok): HotCacheChange =
        withContext(Dispatchers.IO) { HotRepository.saveLatest(app, outcome) }
    override suspend fun fetchHistory(limit: Int, beforeId: Long): HotRepository.HistoryPage =
        withContext(Dispatchers.IO) { HotRepository.fetchHistory(app, environment, limit, beforeId) }
    override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? =
        withContext(Dispatchers.IO) { HotRepository.cachedHistory(app) }
    override fun isFresh(savedAt: Long): Boolean = HotRepository.isFresh(savedAt)
    override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? =
        withContext(Dispatchers.IO) { HotRepository.fetchSnapshot(app, environment, snapshotId) }
    override suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome =
        withContext(Dispatchers.IO) { HotRepository.fetchSnapshotWithChange(app, environment, snapshotId) }
    override suspend fun readLatestForDisplay(outcome: HotRepository.LatestOutcome.Ok?, save: HotCacheChange?) =
        withContext(Dispatchers.IO) { HotRepository.readLatestForDisplay(app, outcome.takeIf { save == null }) }

    override suspend fun clearCache() {
        withContext(Dispatchers.IO) { HotRepository.clearCache(app) }
    }
}
