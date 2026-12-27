package cn.nynu.campusdemo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal class HotDisabledException : IOException("hot_disabled")

internal data class HotHiddenState(val version: String, val ids: List<String>)

/**
 * 热点数据仓库：只访问南师一览自己的公开接口（/v1/hot 下的公开接口），不持有任何校园集市凭证。
 * 网络请求在 Dispatchers.IO 上同步执行；失败时抛出 IOException，由页面决定展示缓存或空态。
 */
internal object HotRepository {
    private const val PREFS = "hot_cache"
    private const val KEY_RAW = "latest_raw"
    private const val KEY_SAVED_AT = "latest_saved_at"
    private const val KEY_HIDDEN_IDS = "hidden_ids"
    private const val KEY_HIDDEN_VERSION = "hidden_version"
    private const val KEY_HISTORY_RAW = "history_raw"
    private const val KEY_HISTORY_SAVED_AT = "history_saved_at"

    /** 本地缓存有效期（3 天）：期内再次进入直接用缓存，不请求服务端；过期或点「刷新」才重新拉取。 */
    const val CACHE_TTL_MS = 3L * 24 * 60 * 60 * 1000L

    /** 本次进程内已取过的历史快照（按 snapshotId），避免来回点历史期次重复请求。 */
    private val snapshotMemory = java.util.Collections.synchronizedMap(HashMap<Long, HotBoard>())

    sealed interface LatestOutcome {
        data class Ok(val board: HotBoard, val raw: String, val hiddenVersion: String, val hiddenIds: List<String>) : LatestOutcome
        data object Disabled : LatestOutcome
        data object Unavailable : LatestOutcome
    }

    data class HistoryPage(val entries: List<HotHistoryEntry>, val nextBeforeId: Long, val hasMore: Boolean)

    private fun get(app: Context, path: String): Pair<Int, String> {
        val origin = app.getString(R.string.campus_service_origin).trimEnd('/')
        val headers = ClientHeaders.headers(app, mapOf("Accept" to "application/json"))
        val connection = Http.openPlain("GET", origin + path, 6000, 15000, headers)
        return try {
            connection.instanceFollowRedirects = false
            val code = connection.responseCode
            code to Http.text(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun errorCode(body: String): String = runCatching { JSONObject(body).optString("error") }.getOrDefault("")

    private fun ensureOk(code: Int, body: String) {
        if (code == 404 && errorCode(body) == "hot_disabled") throw HotDisabledException()
        if (code !in 200..299) throw IOException("hot http $code")
    }

    /** 最新一期；404 hot_disabled 表示运营已停止展示，404 其他表示还没有任何快照。 */
    fun fetchLatest(app: Context): LatestOutcome {
        val (code, body) = get(app, "/v1/hot/topics")
        if (code == 404) {
            return if (errorCode(body) == "hot_disabled") LatestOutcome.Disabled else LatestOutcome.Unavailable
        }
        ensureOk(code, body)
        val board = parseHotBoard(body)
        val hidden = runCatching { fetchHidden(app) }.getOrNull()
            ?: HotHiddenState("", cachedHiddenIds(app).toList())
        val filtered = filterHidden(board, hidden.ids.toSet())
        return LatestOutcome.Ok(filtered, body, hidden.version, hidden.ids)
    }

    /** 历史某一期完整快照；不存在返回 null，停止展示抛 HotDisabledException。同一进程内命中内存缓存则不再请求。 */
    fun fetchSnapshot(app: Context, snapshotId: Long): HotBoard? {
        snapshotMemory[snapshotId]?.let { return it }
        val (code, body) = get(app, "/v1/hot/topics?snapshot=$snapshotId")
        if (code == 404) {
            if (errorCode(body) == "hot_disabled") throw HotDisabledException()
            return null
        }
        ensureOk(code, body)
        val board = parseHotBoard(body)
        val hidden = runCatching { fetchHidden(app) }.getOrNull()
        val filtered = filterHidden(board, hidden?.ids?.toSet() ?: cachedHiddenIds(app))
        snapshotMemory[snapshotId] = filtered
        return filtered
    }

    fun fetchHistory(app: Context, limit: Int = 20, beforeId: Long = 0): HistoryPage {
        val path = "/v1/hot/history?limit=$limit" + if (beforeId > 0) "&before_id=$beforeId" else ""
        val (code, body) = get(app, path)
        ensureOk(code, body)
        val page = parseHistory(body)
        if (beforeId <= 0L && limit <= 20) {
            prefs(app).edit()
                .putString(KEY_HISTORY_RAW, body)
                .putLong(KEY_HISTORY_SAVED_AT, System.currentTimeMillis())
                .apply()
        }
        return page
    }

    private fun parseHistory(body: String): HistoryPage {
        val root = JSONObject(body)
        val arr = root.optJSONArray("snapshots") ?: JSONArray()
        val entries = ArrayList<HotHistoryEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val topArr = o.optJSONArray("top") ?: JSONArray()
            val top = ArrayList<HotTopItem>(topArr.length())
            for (j in 0 until topArr.length()) {
                val t = topArr.optJSONObject(j) ?: continue
                top += HotTopItem(
                    rank = t.optInt("rank"), title = t.optString("title"),
                    hotText = t.optString("hotText"), commentsCount = t.optInt("commentsCount"),
                )
            }
            entries += HotHistoryEntry(
                snapshotId = o.optLong("snapshotId"), date = o.optString("date"), slot = o.optString("slot"),
                capturedAt = o.optString("capturedAt"), top = top, board = null,
            )
        }
        return HistoryPage(entries, root.optLong("nextBeforeId", 0), root.optBoolean("hasMore", false))
    }

    private fun fetchHidden(app: Context): HotHiddenState {
        val (code, body) = get(app, "/v1/hot/hidden")
        ensureOk(code, body)
        val root = JSONObject(body)
        val arr = root.optJSONArray("threadIds") ?: JSONArray()
        val ids = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(ids::add)
        return HotHiddenState(root.optString("version"), ids)
    }

    private fun filterHidden(board: HotBoard, hidden: Set<String>): HotBoard {
        if (hidden.isEmpty()) return board
        val kept = board.items.filter { it.threadId !in hidden }
        if (kept.size == board.items.size) return board
        return board.copy(items = kept)
    }

    // ---- local cache (latest snapshot + takedown list) ----

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saveCache(app: Context, raw: String, hiddenVersion: String, hiddenIds: List<String>) {
        prefs(app).edit()
            .putString(KEY_RAW, raw)
            .putLong(KEY_SAVED_AT, System.currentTimeMillis())
            .putString(KEY_HIDDEN_VERSION, hiddenVersion)
            .putString(KEY_HIDDEN_IDS, JSONArray(hiddenIds).toString())
            .remove(KEY_HISTORY_RAW)
            .remove(KEY_HISTORY_SAVED_AT)
            .apply()
    }

    fun cacheSavedAt(app: Context): Long = prefs(app).getLong(KEY_SAVED_AT, 0L)

    /** 缓存时间戳是否仍在有效期内。 */
    fun isFresh(savedAt: Long, ttlMs: Long = CACHE_TTL_MS, now: Long = System.currentTimeMillis()): Boolean =
        savedAt > 0L && now >= savedAt && now - savedAt < ttlMs

    /** 最新一期缓存是否仍在有效期内（期内直接展示缓存，不请求服务端）。 */
    fun isCacheFresh(app: Context, ttlMs: Long = CACHE_TTL_MS, now: Long = System.currentTimeMillis()): Boolean =
        loadCachedBoard(app) != null && isFresh(cacheSavedAt(app), ttlMs, now)

    /** 历史首屏列表缓存；返回 (列表, 保存时间戳)。 */
    fun cachedHistory(app: Context): Pair<HistoryPage, Long>? {
        val raw = prefs(app).getString(KEY_HISTORY_RAW, null) ?: return null
        val at = prefs(app).getLong(KEY_HISTORY_SAVED_AT, 0L)
        val page = runCatching { parseHistory(raw) }.getOrNull() ?: return null
        return page to at
    }

    fun loadCachedBoard(app: Context): HotBoard? {
        val raw = prefs(app).getString(KEY_RAW, null) ?: return null
        return runCatching { parseHotBoard(raw) }.getOrNull()
    }

    fun cachedHiddenIds(app: Context): Set<String> {
        val raw = prefs(app).getString(KEY_HIDDEN_IDS, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            val out = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(out::add)
            out
        }.getOrDefault(emptySet())
    }

    fun cachedBoardWithHidden(app: Context): HotBoard? {
        val board = loadCachedBoard(app) ?: return null
        return filterHidden(board, cachedHiddenIds(app))
    }

    fun clearCache(app: Context) {
        snapshotMemory.clear()
        prefs(app).edit().clear().apply()
    }
}
