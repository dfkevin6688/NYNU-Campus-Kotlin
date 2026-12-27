package cn.nynu.campusdemo.feature.laundry

import android.content.Context
import cn.nynu.campusdemo.NativeExit
import cn.nynu.campusdemo.services
import android.os.SystemClock
import cn.nynu.campusdemo.FavoriteKind
import cn.nynu.campusdemo.LaundryWasherSnapshot
import cn.nynu.campusdemo.UjingApi
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.MessageDigest
import java.io.InterruptedIOException

internal const val HOME_LAUNDRY_TTL = 120_000L
internal const val HOME_LAUNDRY_COOLDOWN = 20_000L

internal enum class HomeLaundryScope { MACHINE, ROOM, UNKNOWN }

internal const val HOME_LAUNDRY_AGGREGATE_MARK = "__nynuLaundryAggregate"

internal data class HomeLaundryRow(
    val title: String,
    val counts: LaundryRoomCounts?,
    val favorite: String = "",
    val scope: HomeLaundryScope = HomeLaundryScope.ROOM,
    val aggregateOnly: Boolean = false,
) {
    val priority get() = when { counts == null || counts.total == 0 -> 2; counts.free > 0 -> 0; else -> 1 }
    private val baseLabel get() = when {
        counts == null -> "未知"
        counts.total == 0 -> "无设备"
        counts.total > 1 -> "空闲 ${counts.free}/${counts.total} 台"
        counts.free > 0 -> "空闲"
        else -> "占用"
    }
    val label get() = if (aggregateOnly && counts != null && counts.total <= 1) "全房 $baseLabel" else baseLabel
}

internal data class HomeLaundrySnapshot(
    val rows: List<HomeLaundryRow> = emptyList(),
    val notice: String = "",
    val updated: Long? = null,
    val nextCheck: Long = HOME_LAUNDRY_TTL,
)

private enum class HomeKeyKind { MACHINE, ROOM }
private data class HomeKey(val kind: HomeKeyKind, val owner: String, val type: Int)
private data class Observation(
    val tick: Long,
    val wall: Long,
    val counts: LaundryRoomCounts?,
    val failed: Boolean,
    val scope: HomeLaundryScope = HomeLaundryScope.ROOM,
)
private data class QueryPlan(
    val key: HomeKey,
    val query: LaundryFavoriteQuery,
    val machine: Boolean,
    val roomKey: HomeKey?,
)

/** One foreground reader. Only counts and check times are cached in memory, scoped to the current
 * U净 session. Store/washer favourites sharing a room never issue two requests for it in one pass. */
internal class HomeLaundryCache {
    private var account: ByteArray? = null
    private val rooms = LinkedHashMap<HomeKey, Observation>()
    private var pausedAt: Long? = null

    suspend fun read(token: String, items: List<LaundryFavoriteItem>, malformed: Boolean, manual: Boolean,
             wall: () -> Long, tick: () -> Long,
             machineReadable: (LaundryFavoriteItem) -> Boolean = { false },
             progress: suspend (HomeLaundrySnapshot) -> Unit = {},
             readRoom: suspend (LaundryFavoriteQuery) -> LaundryReadReply): HomeLaundrySnapshot {
        val scope = if (token.isEmpty()) null else MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        if (!account.contentEquals(scope)) { rooms.clear(); pausedAt = null; account = scope }
        if (scope == null) return HomeLaundrySnapshot(notice = "请先登录 U净")
        if (LaundryServiceWindow.closedAt(wall())) {
            rooms.clear()
            return HomeLaundrySnapshot(notice = "暂停服务 · 06:00 恢复")
        }
        if (items.isEmpty()) {
            rooms.clear()
            return HomeLaundrySnapshot(notice = if (malformed) "收藏读取失败，请重试" else "去洗衣房收藏设备")
        }
        val plans = items.map { item ->
            val query = laundryFavoriteQuery(item)
            when {
                query == null -> null
                item.kind == LaundryFavoriteKind.WASHER && item.id.isNotEmpty() && machineReadable(item) -> {
                    val machineKey = HomeKey(HomeKeyKind.MACHINE, item.id, 0)
                    val roomKey = if (query.storeId.isNotEmpty())
                        HomeKey(HomeKeyKind.ROOM, query.storeId, query.deviceTypeId) else null
                    QueryPlan(machineKey, query.copy(machineScan = true), machine = true, roomKey = roomKey)
                }
                else -> QueryPlan(
                    HomeKey(HomeKeyKind.ROOM, query.storeId, query.deviceTypeId),
                    query, machine = false, roomKey = null,
                )
            }
        }
        val keys = plans.map { it?.key }
        val ownedKeys = plans.flatMap { plan -> listOfNotNull(plan?.key, plan?.roomKey) }.toSet()
        rooms.keys.retainAll(ownedKeys)
        val minAge = if (manual) HOME_LAUNDRY_COOLDOWN else HOME_LAUNDRY_TTL
        if (pausedAt?.let { tick() - it in 0 until minAge } == true)
            return HomeLaundrySnapshot(notice = "U净服务暂停")
        fun snapshot(): HomeLaundrySnapshot {
            val end = tick()
            val samples = keys.map { key -> rooms[key]?.takeIf { end - it.tick in 0 until HOME_LAUNDRY_TTL } }
            val duplicateTitles = items.groupingBy { it.title }.eachCount()
            val rows = items.mapIndexed { i, item ->
                val detail = item.deviceName.removePrefix(item.storeName).trim().trimStart('·').trim()
                val showName = items.size == 1 || duplicateTitles.getValue(item.title) > 1
                val title = if (showName && detail.isNotEmpty() && detail != item.title) {
                    if (item.storeName.isBlank()) detail else "${item.title} · $detail"
                } else item.title
                val sample = samples[i]
                val machineItem = item.kind == LaundryFavoriteKind.WASHER
                val scope = when {
                    sample?.counts == null -> HomeLaundryScope.UNKNOWN
                    sample.scope == HomeLaundryScope.MACHINE && plans[i]?.machine == true -> HomeLaundryScope.MACHINE
                    else -> HomeLaundryScope.ROOM
                }
                HomeLaundryRow(
                    title, sample?.counts, item.widgetKey(), scope,
                    aggregateOnly = machineItem && scope == HomeLaundryScope.ROOM && sample?.counts != null,
                )
            }.sortedBy { it.priority }
            val notice = when {
                samples.any { it?.failed == true } -> if (samples.none { it?.counts != null }) "查询失败，请刷新" else "部分查询失败"
                malformed -> "部分收藏无法读取"
                else -> ""
            }
            val known = samples.filterNotNull().filter { !it.failed && it.counts != null }
            // Never label a cached reading with the time the card was reopened.
            return HomeLaundrySnapshot(rows, notice, known.minOfOrNull { it.wall },
                known.minOfOrNull { (it.tick + HOME_LAUNDRY_TTL - end).coerceAtLeast(1L) } ?: HOME_LAUNDRY_TTL)
        }
        val needed = linkedMapOf<HomeKey, QueryPlan>()
        for ((i, plan) in plans.withIndex()) {
            if (plan == null) continue
            val key = keys[i] ?: continue
            val old = rooms[key]
            val ageLimit = if (old?.failed == true) HOME_LAUNDRY_COOLDOWN else minAge
            if (old == null || tick() - old.tick !in 0 until ageLimit) needed.putIfAbsent(key, plan)
        }
        if (needed.isEmpty()) return snapshot()
        progress(snapshot())
        return coroutineScope {
            val completed = Channel<Pair<QueryPlan,LaundryReadReply>>(2)
            val iterator = needed.values.iterator()
            // Two workers maximum; cache writes, progress receipts and session decisions stay on the coordinator.
            val jobs = List(minOf(2,needed.size)) {
                launch {
                    while (isActive) {
                        val plan = synchronized(iterator) { if(iterator.hasNext()) iterator.next() else null } ?: break
                        val reply = try { readRoom(plan.query) } catch (e: CancellationException) { throw e }
                            catch (_: InterruptedIOException) { LaundryReadReply.Failed("超时") }
                            catch (_: Exception) { LaundryReadReply.Failed("请求失败") }
                        completed.send(plan to reply)
                    }
                }
            }
            try {
                repeat(needed.size) {
                    val (plan,reply) = completed.receive()
                    val key = plan.key
                    when(reply) {
                        LaundryReadReply.Unauthorized -> {
                            rooms.clear(); pausedAt = null
                            return@coroutineScope HomeLaundrySnapshot(notice="U净登录已过期").also { progress(it) }
                        }
                        is LaundryReadReply.Unavailable -> {
                            rooms.clear(); pausedAt = tick()
                            return@coroutineScope HomeLaundrySnapshot(notice="U净服务暂停").also { progress(it) }
                        }
                        is LaundryReadReply.Failed -> rooms[key] = Observation(
                            tick(), wall(), null, true, HomeLaundryScope.UNKNOWN,
                        )
                        is LaundryReadReply.Ok -> {
                            val counts = laundryDeviceModels(reply.data)?.let(::laundryRoomCounts)
                            if (plan.machine && reply.data.optBoolean(HOME_LAUNDRY_AGGREGATE_MARK, false)) {
                                val fallback = Observation(tick(), wall(), counts, false, HomeLaundryScope.ROOM)
                                rooms[key] = fallback
                                plan.roomKey?.let { rooms[it] = fallback }
                            } else {
                                rooms[key] = Observation(
                                    tick(), wall(), counts, false,
                                    if (plan.machine) HomeLaundryScope.MACHINE else HomeLaundryScope.ROOM,
                                )
                            }
                        }
                    }
                    progress(snapshot())
                }
                pausedAt = null
                snapshot()
            } finally { jobs.forEach { it.cancel() }; completed.cancel() }
        }
    }
}

/** The most recent distinct confirmed washes, newest first. Never store a phone, order ID or QR. */
internal object HomeLaundryUsage {
    const val KEY = "nativeFavoritesUsage"
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    fun record(history: String, account: String, order: String, washer: String, store: String): String {
        if (account.isBlank() || order.isBlank() || washer.isBlank()) return history
        val id = digest("$account/order/$order")
        if (history.lineSequence().any { it.startsWith("$id:") }) return history
        val row = "$id:" + digest("$account/washer/$washer") + ":" +
            if (store.isBlank()) "-" else digest("$account/store/$store")
        return (sequenceOf(row) + history.lineSequence().filter { it.isNotBlank() }).take(60).joinToString("\n")
    }

    @Synchronized fun save(prefs: android.content.SharedPreferences, account: String, order: String) {
        if (prefs.getString("orderId", "") != order) return
        val old = prefs.getString(KEY, "").orEmpty()
        val next = record(old, account, order, prefs.getString("orderDeviceId", "").orEmpty(),
            prefs.getString("orderStoreId", "").orEmpty())
        if (next != old) prefs.edit().putString(KEY, next).apply()
    }

    fun preferred(items: List<LaundryFavoriteItem>, history: String, account: String): LaundryFavoriteItem? {
        val candidates = items.filter { it.kind == LaundryFavoriteKind.WASHER }.ifEmpty { items }
        if (history.isBlank() || account.isBlank()) return candidates.firstOrNull()
        val counts = linkedMapOf<String, Int>()
        history.lineSequence().forEach { row ->
            row.split(':').drop(1).forEach { id -> counts[id] = (counts[id] ?: 0) + 1 }
        }
        val byId = candidates.associateBy {
            digest(if (it.kind == LaundryFavoriteKind.WASHER) "$account/washer/" + it.id else "$account/store/" + it.id)
        }
        // Linked map iteration resolves a tie in favour of the most recent wash.
        return counts.entries.filter { it.key in byId }.maxByOrNull { it.value }?.let { byId[it.key] }
            ?: candidates.firstOrNull()
    }
}

internal fun LaundryFavoriteItem.widgetKey() = MessageDigest.getInstance("SHA-256")
    .digest("$kind:$id".toByteArray()).take(12).joinToString("") { "%02x".format(it) }

// Reuse successful foreground reads even when the home tile is only a 1×1 shortcut.
internal fun observeFavoriteRoom(app: Context, revision: Long, storeId: String, type: Int,
                                  data: JSONObject, session: LaundryHostSession) {
    if (!session.signedIn) return
    val raw = UjingFavoritesStore.read(app)
    val items = decodeLaundryLegacyFavorites(JSONObject().put("washers",raw.washers).put("stores",raw.stores)).items
    val history = app.getSharedPreferences(UjingSessionRules.PREFS,0).getString(HomeLaundryUsage.KEY,"").orEmpty()
    val preferred = HomeLaundryUsage.preferred(items, history, session.phone) ?: return
    val query = laundryFavoriteQuery(preferred) ?: return
    if (query.storeId != storeId || query.deviceTypeId != type) return
    val counts = laundryDeviceModels(data)?.let(::laundryRoomCounts) ?: return
    val row = HomeLaundryRow(
        preferred.title, counts, preferred.widgetKey(), HomeLaundryScope.ROOM,
        aggregateOnly = preferred.kind == LaundryFavoriteKind.WASHER,
    )
    val sample = JSONObject().put("key",preferred.widgetKey()).put("at",System.currentTimeMillis())
        .put("status", row.label).put("scope", row.scope.name.lowercase())
    NativeExit.gate.use(revision, { NativeExit.blocked(app) }, Unit) {
        app.services().edit().putString("washerObservation",sample.toString()).apply()
    }
}

internal object HomeLaundrySource {
    private val gate = Mutex()
    private val cache = HomeLaundryCache()
    suspend fun read(context: Context, manual: Boolean, compact: Boolean, progress: suspend (HomeLaundrySnapshot) -> Unit = {}): HomeLaundrySnapshot =
        selectLaundryHomeSource(cn.nynu.campusdemo.simulatorFlowsVisible(context), ::offlineLaundryHomeSnapshot) {
            readLive(context, manual, compact, progress)
        }

    private suspend fun readLive(context: Context, manual: Boolean, compact: Boolean, progress: suspend (HomeLaundrySnapshot) -> Unit): HomeLaundrySnapshot = gate.withLock {
        withContext(Dispatchers.IO) {
            val revision = NativeExit.gate.revision
            val session = UjingVaultSessionBackend(context)
            val token = session.token()
            val raw = UjingFavoritesStore.read(context)
            val favorites = decodeLaundryLegacyFavorites(JSONObject().put("washers", raw.washers).put("stores", raw.stores))
            val items = if (compact) {
                val prefs = context.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)
                listOfNotNull(HomeLaundryUsage.preferred(favorites.items,
                    prefs.getString(HomeLaundryUsage.KEY, "").orEmpty(), session.session().phone))
            } else favorites.items
            val favoriteOwner = ujingFavoriteOwner(session.session().phone.orEmpty())
            val machineReadable = favorites.items
                .filter {
                    it.kind == LaundryFavoriteKind.WASHER &&
                        UjingFavoritesStore.washerQr(context, it.id, favoriteOwner) != null
                }
                .map { it.id }.toSet()
            val result = cache.read(token, items, favorites.malformed, manual,
                System::currentTimeMillis, SystemClock::elapsedRealtime,
                machineReadable = { it.id in machineReadable }, progress = { partial ->
                    currentCoroutineContext().ensureActive()
                    if (token == session.token()) progress(partial)
                    else progress(HomeLaundrySnapshot(notice="会话已变更，请刷新"))
                }) { query ->
                suspend fun roomReply(): LaundryReadReply {
                    val args = JSONObject().put("storeId", query.storeId).put("name", query.name)
                        .put("deviceTypeId", query.deviceTypeId)
                    return runInterruptible(Dispatchers.IO) {
                        UjingApiReader.hostQuery("storeAvailability", args, token)
                    }.also { if (it === LaundryReadReply.Unauthorized) session.expire(token) }
                }
                // A scanned washer's store may no longer be in U净's room index (reserve/store
                // info return 1614/500), so the room summary cannot be read. The stored washer
                // QR still resolves the individual machine status through scanWasherCode.
                if (query.machineScan) {
                    val washerId = query.key.removePrefix(FavoriteKind.WASHER.wire + ":")
                    val qr = UjingFavoritesStore.washerQr(context, washerId, favoriteOwner)
                    if (qr != null) {
                        val scanReply: JSONObject = runInterruptible(Dispatchers.IO) { UjingApi.scan(token, qr) }
                        val payload: JSONObject? = scanReply.optJSONObject("data")?.optJSONObject("result")
                        if (UjingApi.succeeded(scanReply) && payload != null) {
                            val found = payload.optString("orderId")
                            val hasOrder = found.matches(Regex("[0-9]{1,32}")) && !found.matches(Regex("0+"))
                            val status = LaundryWasherSnapshot.from(JSONObject()
                                .put("deviceId", payload.optString("deviceId"))
                                .put("createOrderEnabled", payload.opt("createOrderEnabled"))
                                .put("reason", payload.optString("reason")), hasOrder)?.optString("status")
                                ?: "状态待确认"
                            val free = when (status) { "空闲" -> 1; "占用" -> 0; else -> null }
                            val device = JSONObject().put("deviceTypeName", "洗衣机")
                                .put("free", free ?: JSONObject.NULL).put("total", 1)
                            val data = JSONObject().put("devices", org.json.JSONArray().put(
                                JSONObject().put("device", device)))
                            return@read LaundryReadReply.Ok(data)
                        }
                        if (scanReply.optInt("code", -999) == 401) session.expire(token)
                    }
                    // Scan failed / QR missing: fall back to room summary, but mark it so rows
                    // and widget snapshots never present room counts as this machine's state.
                    val fallback = roomReply()
                    if (fallback is LaundryReadReply.Ok) fallback.data.put(HOME_LAUNDRY_AGGREGATE_MARK, true)
                    return@read fallback
                }
                roomReply()
            }
            if (token.isNotBlank() && token == session.token() && raw == UjingFavoritesStore.read(context)) {
                val prefs = context.getSharedPreferences(UjingSessionRules.PREFS, 0)
                val preferred = HomeLaundryUsage.preferred(items,
                    prefs.getString(HomeLaundryUsage.KEY, "").orEmpty(), session.session().phone)
                val row = result.rows.firstOrNull { it.favorite == preferred?.widgetKey() }
                NativeExit.gate.use(revision, { NativeExit.blocked(context) }, Unit) {
                    val observation = if (row?.counts == null || result.updated == null) null else JSONObject()
                        .put("key", row.favorite).put("status", row.label).put("at", result.updated)
                        .put("scope", row.scope.name.lowercase()).toString()
                    context.services().edit().putString("washerObservation", observation).apply()
                }
            }
            if (result.notice == "U净登录已过期" || token == session.token()) result
            else HomeLaundrySnapshot(notice = "会话已变更，请刷新")
        }
    }
}


internal suspend inline fun selectLaundryHomeSource(
    offline: Boolean, demo: () -> HomeLaundrySnapshot, live: () -> HomeLaundrySnapshot,
): HomeLaundrySnapshot = if (offline) demo() else live()
