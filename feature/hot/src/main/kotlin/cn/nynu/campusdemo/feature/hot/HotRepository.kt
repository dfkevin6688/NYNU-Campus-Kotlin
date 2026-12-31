package cn.nynu.campusdemo.feature.hot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import cn.nynu.campusdemo.core.network.Http

/** Host-provided public hot service endpoint and client identity headers (no app R coupling). */
data class HotEnvironment(
    val origin: String,
    val headers: () -> Map<String, String?>,
)

internal class HotDisabledException : IOException("hot_disabled")

internal data class HotHiddenState(val version: String, val ids: List<String>)

internal interface HotCacheStore {
    fun getString(key: String): String?
    fun getLong(key: String, default: Long): Long
    fun writeLatest(raw: String, savedAt: Long, hiddenVersion: String, hiddenIdsJson: String)

    /** 只刷新共享下架名单与版本，不改写最新榜单 raw 与保存时间，并失效历史首屏缓存。 */
    fun writeHidden(hiddenVersion: String, hiddenIdsJson: String)
    fun writeHistory(raw: String, savedAt: Long)
    fun clear()
}

private const val PREFS = "hot_cache"
private const val KEY_RAW = "latest_raw"
private const val KEY_SAVED_AT = "latest_saved_at"
private const val KEY_HIDDEN_IDS = "hidden_ids"
private const val KEY_HIDDEN_VERSION = "hidden_version"
private const val KEY_HISTORY_RAW = "history_raw"
private const val KEY_HISTORY_SAVED_AT = "history_saved_at"

/** 历史快照内存 LRU 上限 16 期（访问顺序淘汰）；单期约 40–160 KB，16 期约 0.7–2.6 MB。 */
internal fun errorCode(body: String): String = runCatching { JSONObject(body).optString("error") }.getOrDefault("")

private fun ensureOk(code: Int, body: String) {
    if (code == 404 && errorCode(body) == "hot_disabled") throw HotDisabledException()
    if (code !in 200..299) throw IOException("hot http $code")
}

internal const val HOT_SNAPSHOT_MEMORY_CAPACITY = 16

internal class HotRepositoryCore(
    private val snapshotCapacity: Int = HOT_SNAPSHOT_MEMORY_CAPACITY,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class CachedSnapshot(val board: HotBoard, val hiddenVersion: String, val hiddenIds: Set<String>)

    private data class HiddenLookup(val state: HotHiddenState, val fetched: Boolean)

    private val lock = Any()

    /** 缓存代次：下架名单/摘要模式变化或清空缓存时递增，使在途旧请求无法回写。 */
    private var generation = 1L

    /** 最新榜单请求序号：只允许最新发起的请求提交结果，避免旧响应覆盖新状态。 */
    private var latestRequestSeq = 0L
    private var activeLatestRequestId = 0L
    private var lastCommittedLatestId = 0L

    private val snapshots = object : LinkedHashMap<Long, CachedSnapshot>(snapshotCapacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedSnapshot>?): Boolean =
            size > snapshotCapacity
    }

    init {
        require(snapshotCapacity > 0) { "snapshotCapacity must be positive" }
    }

    private fun cachedHiddenState(store: HotCacheStore): HotHiddenState =
        HotHiddenState(
            version = store.getString(KEY_HIDDEN_VERSION) ?: "",
            ids = parseHotHiddenIds(store.getString(KEY_HIDDEN_IDS)),
        )

    private fun cachedHiddenIdSet(store: HotCacheStore): Set<String> =
        cachedHiddenState(store).ids.toSet()

    private fun invalidate(store: HotCacheStore) {
        synchronized(lock) {
            generation++
            snapshots.clear()
            store.clear()
        }
    }

    /** 在锁内把成功取得的下架名单写入共享缓存；变化时失效旧快照并推进代次。 */
    private fun applyHiddenLocked(store: HotCacheStore, state: HotHiddenState): Boolean {
        val oldVersion = store.getString(KEY_HIDDEN_VERSION) ?: ""
        val oldIds = parseHotHiddenIds(store.getString(KEY_HIDDEN_IDS))
        val newIds = state.ids.filter { it.isNotBlank() }.distinct()
        val changed = oldVersion != state.version || oldIds.toSet() != newIds.toSet()
        if (!changed) return false
        store.writeHidden(state.version, JSONArray(newIds).toString())
        generation++
        snapshots.clear()
        return true
    }

    private fun fetchHidden(get: (String) -> Pair<Int, String>): HotHiddenState {
        val (code, body) = get("/v1/hot/hidden")
        ensureOk(code, body)
        val root = JSONObject(body)
        val arr = root.optJSONArray("threadIds") ?: JSONArray()
        val ids = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optString(i).takeIf { it.isNotBlank() }?.let { id -> if (id !in ids) ids.add(id) }
        }
        return HotHiddenState(root.optString("version"), ids)
    }

    /** 下架名单请求失败时保留本地已有有效名单与版本，绝不用空列表覆盖；区分成功空名单与失败。 */
    private fun readHidden(store: HotCacheStore, get: (String) -> Pair<Int, String>): HiddenLookup {
        val fetched = try {
            fetchHidden(get)
        } catch (e: HotDisabledException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (fetched != null) return HiddenLookup(fetched, true)
        return HiddenLookup(synchronized(lock) { cachedHiddenState(store) }, false)
    }

    fun fetchLatest(store: HotCacheStore, get: (String) -> Pair<Int, String>): HotRepository.LatestOutcome {
        val (startGeneration, requestId) = synchronized(lock) {
            activeLatestRequestId = ++latestRequestSeq
            generation to activeLatestRequestId
        }
        val (code, body) = get("/v1/hot/topics")
        if (code == 404) {
            return if (errorCode(body) == "hot_disabled") {
                invalidate(store)
                HotRepository.LatestOutcome.Disabled
            } else {
                HotRepository.LatestOutcome.Unavailable
            }
        }
        try {
            ensureOk(code, body)
        } catch (e: HotDisabledException) {
            invalidate(store)
            return HotRepository.LatestOutcome.Disabled
        }
        val board = parseHotBoard(body)
        val lookup = try {
            readHidden(store, get)
        } catch (_: HotDisabledException) {
            invalidate(store)
            return HotRepository.LatestOutcome.Disabled
        }
        return synchronized(lock) {
            // 请求期间名单/清零代次已变化或有更新请求发起：丢弃旧结果，由页面决定保留缓存或重试。
            if (generation != startGeneration || activeLatestRequestId != requestId) {
                HotRepository.LatestOutcome.Unavailable
            } else {
                val hidden: HotHiddenState
                val hiddenChanged: Boolean
                if (lookup.fetched) {
                    hiddenChanged = applyHiddenLocked(store, lookup.state)
                    hidden = lookup.state
                } else {
                    hiddenChanged = false
                    hidden = cachedHiddenState(store)
                }
                val filtered = filterHotHidden(board, hidden.ids.toSet())
                HotRepository.LatestOutcome.Ok(
                    filtered, body, hidden.version, hidden.ids,
                    HotWriteTicket(requestId, generation), lookup.fetched, hiddenChanged,
                )
            }
        }
    }

    fun fetchSnapshot(store: HotCacheStore, snapshotId: Long, get: (String) -> Pair<Int, String>): HotBoard? =
        fetchSnapshotOutcome(store, snapshotId, get).board

    fun fetchSnapshotOutcome(
        store: HotCacheStore,
        snapshotId: Long,
        get: (String) -> Pair<Int, String>,
    ): HotSnapshotOutcome {
        val hit = synchronized(lock) {
            val current = cachedHiddenState(store)
            val entry = snapshots[snapshotId]
            if (entry != null && entry.hiddenVersion == current.version && entry.hiddenIds == current.ids.toSet()) {
                HotSnapshotOutcome(entry.board, HotCacheChange(false, false), publicationGuard(generation))
            } else {
                if (entry != null) snapshots.remove(snapshotId)
                null
            }
        }
        if (hit != null) return hit
        val startGeneration = synchronized(lock) { generation }
        val (code, body) = get("/v1/hot/topics?snapshot=$snapshotId")
        if (code == 404) {
            if (errorCode(body) == "hot_disabled") {
                invalidate(store)
                throw HotDisabledException()
            }
            return HotSnapshotOutcome(null, HotCacheChange(false, false))
        }
        try {
            ensureOk(code, body)
        } catch (e: HotDisabledException) {
            invalidate(store)
            throw e
        }
        val board = parseHotBoard(body)
        val lookup = try {
            readHidden(store, get)
        } catch (e: HotDisabledException) {
            invalidate(store)
            throw e
        }
        return synchronized(lock) {
            // 旧请求晚于新下架名单/清空缓存完成时，只丢弃且不得回写内存缓存。
            if (generation != startGeneration) {
                HotSnapshotOutcome(null, HotCacheChange(false, false, applied = false))
            } else {
                val hiddenChanged = if (lookup.fetched) applyHiddenLocked(store, lookup.state) else false
                val hidden = if (lookup.fetched) lookup.state else cachedHiddenState(store)
                val ids = hidden.ids.toSet()
                val filtered = filterHotHidden(board, ids)
                snapshots[snapshotId] = CachedSnapshot(filtered, hidden.version, ids)
                HotSnapshotOutcome(filtered, HotCacheChange(hiddenChanged, false), publicationGuard(generation))
            }
        }
    }

    fun fetchHistory(
        store: HotCacheStore,
        limit: Int = 20,
        beforeId: Long = 0,
        get: (String) -> Pair<Int, String>,
    ): HotRepository.HistoryPage {
        val startGeneration = synchronized(lock) { generation }
        val path = "/v1/hot/history?limit=$limit" + if (beforeId > 0) "&before_id=$beforeId" else ""
        val (code, body) = get(path)
        try {
            ensureOk(code, body)
        } catch (e: HotDisabledException) {
            invalidate(store)
            throw e
        }
        val page = parseHotHistory(body)
        if (beforeId <= 0L && limit <= 20) {
            synchronized(lock) {
                if (generation == startGeneration) store.writeHistory(body, now())
            }
        }
        return page
    }

    fun saveCache(store: HotCacheStore, outcome: HotRepository.LatestOutcome.Ok): HotCacheChange =
        saveCache(store, outcome.raw, outcome.hiddenVersion, outcome.hiddenIds,
            outcome.writeToken, outcome.hiddenFetched, outcome.hiddenChanged)

    /**
     * 只有携带当前最新请求票据、代次未变化且尚未提交过的结果才能写入。
     * 旧响应/清缓存前的响应/被新请求取代的响应一律拒绝，不得回写 raw 或下架名单。
     */
    fun saveCache(
        store: HotCacheStore,
        raw: String,
        hiddenVersion: String,
        hiddenIds: List<String>,
        writeToken: HotWriteTicket? = null,
        hiddenFetched: Boolean = true,
        hiddenChangedAtFetch: Boolean = false,
    ): HotCacheChange = synchronized(lock) {
        val ticket = writeToken
        if (ticket == null || ticket.requestId != activeLatestRequestId ||
            ticket.requestId <= lastCommittedLatestId || ticket.generation != generation) {
            return@synchronized HotCacheChange(false, false, applied = false)
        }
        val oldVersion = store.getString(KEY_HIDDEN_VERSION) ?: ""
        val oldIds = parseHotHiddenIds(store.getString(KEY_HIDDEN_IDS))
        val oldScope = store.getString(KEY_RAW)
            ?.let { runCatching { parseHotBoard(it).contentScope }.getOrNull() }
            ?: ""
        val newScope = runCatching { parseHotBoard(raw).contentScope }.getOrNull() ?: ""
        val newIds = hiddenIds.filter { it.isNotBlank() }.distinct()
        val version: String
        val ids: List<String>
        val hiddenChangedNow: Boolean
        if (hiddenFetched) {
            version = hiddenVersion
            ids = newIds
            hiddenChangedNow = oldVersion != version || oldIds.toSet() != ids.toSet()
        } else {
            // 下架名单请求失败：保留旧名单而不是写入空值或空版本。
            version = oldVersion
            ids = oldIds
            hiddenChangedNow = false
        }
        val hiddenChanged = hiddenChangedAtFetch || hiddenChangedNow
        val scopeChanged = oldScope.isNotEmpty() && newScope.isNotEmpty() && oldScope != newScope

        store.writeLatest(raw, now(), version, JSONArray(ids).toString())
        if (hiddenChangedNow || scopeChanged) {
            generation++
            snapshots.clear()
        }
        lastCommittedLatestId = ticket.requestId
        HotCacheChange(hiddenChanged, scopeChanged, applied = true)
    }

    /** IO 上准备首页数据，调用方在自己的调度器上发布，校验与发布共享仓库的锁。 */
    fun readLatestForDisplay(store: HotCacheStore, unsaved: HotRepository.LatestOutcome.Ok?): HotLatestRead {
        val raw: String?
        val hidden: Set<String>
        val savedAt: Long
        val fallback: HotBoard?
        val guard: (() -> Unit) -> Boolean
        synchronized(lock) {
            val committedAtRead = lastCommittedLatestId
            fallback = unsaved?.takeIf { outcome ->
                val ticket = outcome.writeToken
                ticket != null && ticket.generation == generation &&
                    ticket.requestId == activeLatestRequestId && ticket.requestId > committedAtRead
            }?.board
            val requestAtRead = activeLatestRequestId
            raw = store.getString(KEY_RAW)
            hidden = cachedHiddenIdSet(store)
            savedAt = cacheSavedAt(store)
            guard = publicationGuard(generation) {
                committedAtRead == lastCommittedLatestId && (fallback == null || requestAtRead == activeLatestRequestId)
            }
        }
        val cached = raw?.let { runCatching { parseHotBoard(it) }.getOrNull() }
        val board = fallback ?: cached?.let { filterHotHidden(it, hidden) }
        return HotLatestRead(board, fallback != null || (board != null && HotRepository.isFresh(savedAt)), guard)
    }

    private fun publicationGuard(atGeneration: Long, stillCurrent: () -> Boolean = { true }): (() -> Unit) -> Boolean =
        { publish ->
            synchronized(lock) {
                val valid = atGeneration == generation && stillCurrent()
                if (valid) publish()
                valid
            }
        }

    fun cachedBoardWithHidden(store: HotCacheStore): HotBoard? = synchronized(lock) {
        val raw = store.getString(KEY_RAW) ?: return null
        val board = runCatching { parseHotBoard(raw) }.getOrNull() ?: return null
        filterHotHidden(board, cachedHiddenIdSet(store))
    }

    fun loadCachedBoard(store: HotCacheStore): HotBoard? =
        store.getString(KEY_RAW)?.let { runCatching { parseHotBoard(it) }.getOrNull() }

    fun cachedHiddenIds(store: HotCacheStore): Set<String> = cachedHiddenIdSet(store)

    fun cachedHiddenVersion(store: HotCacheStore): String = store.getString(KEY_HIDDEN_VERSION) ?: ""

    fun cacheSavedAt(store: HotCacheStore): Long = store.getLong(KEY_SAVED_AT, 0L)

    fun cachedHistory(store: HotCacheStore): Pair<HotRepository.HistoryPage, Long>? {
        val raw = store.getString(KEY_HISTORY_RAW) ?: return null
        val at = store.getLong(KEY_HISTORY_SAVED_AT, 0L)
        val page = runCatching { parseHotHistory(raw) }.getOrNull() ?: return null
        return page to at
    }

    fun isCacheFresh(store: HotCacheStore, ttlMs: Long, nowMs: Long): Boolean =
        loadCachedBoard(store) != null && HotRepository.isFresh(cacheSavedAt(store), ttlMs, nowMs)

    fun clearCache(store: HotCacheStore) = invalidate(store)

    fun snapshotMemorySize(): Int = synchronized(lock) { snapshots.size }
}

/**
 * 热点数据仓库：只访问南师一览自己的公开接口（/v1/hot 下的公开接口），不持有任何校园集市凭证。
 * 网络请求在 Dispatchers.IO 上同步执行；失败时抛出 IOException，由页面决定展示缓存或空态。
 */
internal object HotRepository {
    /** 本地缓存有效期（3 天）：期内再次进入直接用缓存，不请求服务端；过期或点「刷新」才重新拉取。 */
    const val CACHE_TTL_MS = 3L * 24 * 60 * 60 * 1000L

    private val core = HotRepositoryCore()

    sealed interface LatestOutcome {
        data class Ok(
            val board: HotBoard, val raw: String, val hiddenVersion: String, val hiddenIds: List<String>,
            val writeToken: HotWriteTicket? = null, val hiddenFetched: Boolean = true, val hiddenChanged: Boolean = false,
        ) : LatestOutcome
        data object Disabled : LatestOutcome
        data object Unavailable : LatestOutcome
    }

    data class HistoryPage(val entries: List<HotHistoryEntry>, val nextBeforeId: Long, val hasMore: Boolean)

    private fun get(environment: HotEnvironment, path: String): Pair<Int, String> {
        val origin = environment.origin.trimEnd('/')
        val headers = hotRequestHeaders(environment.headers(), path)
        val connection = Http.openPlain("GET", origin + path, 6000, 15000, headers)
        return try {
            connection.instanceFollowRedirects = false
            val code = connection.responseCode
            code to Http.text(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun store(app: Context): HotCacheStore {
        val p = prefs(app)
        return object : HotCacheStore {
            override fun getString(key: String): String? = p.getString(key, null)
            override fun getLong(key: String, default: Long): Long = p.getLong(key, default)
            override fun writeLatest(raw: String, savedAt: Long, hiddenVersion: String, hiddenIdsJson: String) {
                p.edit()
                    .putString(KEY_RAW, raw)
                    .putLong(KEY_SAVED_AT, savedAt)
                    .putString(KEY_HIDDEN_VERSION, hiddenVersion)
                    .putString(KEY_HIDDEN_IDS, hiddenIdsJson)
                    .remove(KEY_HISTORY_RAW)
                    .remove(KEY_HISTORY_SAVED_AT)
                    .apply()
            }
            override fun writeHidden(hiddenVersion: String, hiddenIdsJson: String) {
                p.edit()
                    .putString(KEY_HIDDEN_VERSION, hiddenVersion)
                    .putString(KEY_HIDDEN_IDS, hiddenIdsJson)
                    .remove(KEY_HISTORY_RAW)
                    .remove(KEY_HISTORY_SAVED_AT)
                    .apply()
            }
            override fun writeHistory(raw: String, savedAt: Long) {
                p.edit()
                    .putString(KEY_HISTORY_RAW, raw)
                    .putLong(KEY_HISTORY_SAVED_AT, savedAt)
                    .apply()
            }
            override fun clear() {
                p.edit().clear().apply()
            }
        }
    }

    /** 最新一期；404 hot_disabled 表示运营已停止展示，404 其他表示还没有任何快照。 */
    fun fetchLatest(app: Context, environment: HotEnvironment): LatestOutcome =
        core.fetchLatest(store(app)) { path -> get(environment, path) }

    /** 历史某一期完整快照；不存在返回 null，停止展示抛 HotDisabledException。命中进程内 LRU 则不再请求。 */
    fun fetchSnapshot(app: Context, environment: HotEnvironment, snapshotId: Long): HotBoard? =
        core.fetchSnapshot(store(app), snapshotId) { path -> get(environment, path) }

    fun fetchSnapshotWithChange(app: Context, environment: HotEnvironment, snapshotId: Long): HotSnapshotOutcome =
        core.fetchSnapshotOutcome(store(app), snapshotId) { path -> get(environment, path) }

    fun fetchHistory(app: Context, environment: HotEnvironment, limit: Int = 20, beforeId: Long = 0): HistoryPage =
        core.fetchHistory(store(app), limit, beforeId) { path -> get(environment, path) }

    /** 旧的低层入口不携带请求票据，统一拒绝，避免绕过过期写入校验；生产路径使用 [saveLatest]。 */
    fun saveCache(app: Context, raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange =
        core.saveCache(store(app), raw, hiddenVersion, hiddenIds)

    fun saveLatest(app: Context, outcome: LatestOutcome.Ok): HotCacheChange =
        core.saveCache(store(app), outcome)

    fun cacheSavedAt(app: Context): Long = core.cacheSavedAt(store(app))

    /** 缓存时间戳是否仍在有效期内。 */
    fun isFresh(savedAt: Long, ttlMs: Long = CACHE_TTL_MS, now: Long = System.currentTimeMillis()): Boolean =
        savedAt > 0L && now >= savedAt && now - savedAt < ttlMs

    /** 最新一期缓存是否仍在有效期内（期内直接展示缓存，不请求服务端）。 */
    fun isCacheFresh(app: Context, ttlMs: Long = CACHE_TTL_MS, now: Long = System.currentTimeMillis()): Boolean =
        core.isCacheFresh(store(app), ttlMs, now)

    /** 历史首屏列表缓存；返回 (列表, 保存时间戳)。 */
    fun cachedHistory(app: Context): Pair<HistoryPage, Long>? = core.cachedHistory(store(app))

    fun loadCachedBoard(app: Context): HotBoard? = core.loadCachedBoard(store(app))

    fun cachedHiddenIds(app: Context): Set<String> = core.cachedHiddenIds(store(app))

    fun cachedHiddenVersion(app: Context): String = core.cachedHiddenVersion(store(app))

    fun cachedBoardWithHidden(app: Context): HotBoard? = core.cachedBoardWithHidden(store(app))

    fun readLatestForDisplay(app: Context, unsaved: LatestOutcome.Ok?): HotLatestRead =
        core.readLatestForDisplay(store(app), unsaved)

    fun clearCache(app: Context) = core.clearCache(store(app))
}
