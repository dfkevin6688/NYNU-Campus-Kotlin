package cn.nynu.campusdemo.feature.laundry

internal class FavoritesTicket(val id: Long, val target: String? = null, val screen: LaundryScreen = LaundryScreen.FAVORITES) {
    var plan: FavoriteQueryPlan = LaundryFavoritePlanner.plan(emptyList())
    fun schedule(all: List<LaundryFavoriteQuery>) { plan = LaundryFavoritePlanner.plan(all) }
    val queries: List<LaundryFavoriteQuery> get() = plan.queries
    var stage: FavoritesStage = FavoritesStage.LIST
    var index = 0
    var failures = 0
    var succeeded = 0
    var lastError = ""
    val statuses = LinkedHashMap<String, String>()
}

internal enum class FavoritesStage { LIST, ITEMS }

private fun LaundrySliceMachine.favoriteListSink(id: Long): LaundryReadSink =
    object : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = synchronized(this@favoriteListSink) {
            onFavoritesListReply(id, reply)
        }
    }

private fun LaundrySliceMachine.favoriteItemSink(id: Long, key: String): LaundryReadSink =
    object : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = synchronized(this@favoriteItemSink) {
            onFavoriteItemReply(id, key, reply)
        }
    }

private fun LaundrySliceMachine.onFavoritesListReply(id: Long, reply: LaundryReadReply) {
    if (closed) return
    val ticket = favoritesTicket ?: return
    if (ticket.id != id || ticket.stage != FavoritesStage.LIST || state.screen != ticket.screen) return
    when (reply) {
        LaundryReadReply.Unauthorized -> {
            signedOutExpired()
            return
        }
        is LaundryReadReply.Unavailable -> {
            stopUnavailable(reply.reason, null)
            return
        }
        is LaundryReadReply.Failed -> {
            if (favoritesTicket === ticket) favoritesTicket = null
            val base = LaundryIssuePolicy.favoritesFailure(reply.message)
            update(state.copy(favorites = state.favorites.copy(loading = false, issue = base)))
            return
        }
        is LaundryReadReply.Ok -> {
            val decoded = decodeLaundryLegacyFavorites(reply.data)
            if (ticket.target != null) {
                favoritesTicket = null
                update(state.copy(favorites = LaundryFavoritesState(
                    items = decoded.items, loaded = true, loading = false,
                    issue = if (decoded.items.none { it.key == ticket.target }) "收藏项已变化，请刷新后重试。" else null,
                )))
                if (decoded.items.any { it.key == ticket.target }) openFavorite(ticket.target)
                return
            }
            val initial = laundryFavoriteInitialStatuses(decoded.items)
            val queries = decoded.items.mapNotNull(::laundryFavoriteQuery)
            val malformedIssue = if (decoded.malformed) "收藏数据格式异常，已按空收藏展示，请刷新重试。" else null
            ticket.statuses.putAll(initial)
            ticket.schedule(queries)
            ticket.stage = FavoritesStage.ITEMS
            update(state.copy(favorites = LaundryFavoritesState(
                items = decoded.items,
                statuses = initial,
                loading = queries.isNotEmpty(),
                loaded = true,
                updatedAt = if (queries.isEmpty()) clock() else null,
                issue = malformedIssue,
            )))
            if (queries.isEmpty()) {
                if (favoritesTicket === ticket) favoritesTicket = null
                return
            }
            pumpFavorites(ticket)
        }
    }
}

private fun LaundrySliceMachine.onFavoriteItemReply(id: Long, key: String, reply: LaundryReadReply) {
    if (closed) return
    val ticket = favoritesTicket ?: return
    if (ticket.id != id || ticket.stage != FavoritesStage.ITEMS || state.screen != ticket.screen) return
    val query = ticket.queries.getOrNull(ticket.index) ?: return
    if (query.key != key) return
    when (reply) {
        LaundryReadReply.Unauthorized -> {
            signedOutExpired()
            return
        }
        is LaundryReadReply.Unavailable -> {
            stopUnavailable(reply.reason, null)
            return
        }
        is LaundryReadReply.Failed -> {
            ticket.failures++
            ticket.lastError = reply.message
            LaundryFavoritePlanner.markGroupFailed(ticket.plan, query, ticket.statuses)
            ticket.index++
            publishFavoriteStatuses(ticket)
            pumpFavorites(ticket)
        }
        is LaundryReadReply.Ok -> {
            LaundryFavoritePlanner.applyGroupSuccess(ticket.plan, query, reply.data, ticket.statuses)
            ticket.succeeded++
            ticket.index++
            publishFavoriteStatuses(ticket)
            pumpFavorites(ticket)
        }
    }
}

private fun LaundrySliceMachine.publishFavoriteStatuses(ticket: FavoritesTicket) {
    if (closed || favoritesTicket !== ticket || state.screen != ticket.screen) return
    update(state.copy(favorites = state.favorites.copy(statuses = ticket.statuses.toMap())))
}

private fun LaundrySliceMachine.pumpFavorites(ticket: FavoritesTicket) {
    while (true) {
        if (closed || favoritesTicket !== ticket || state.screen != ticket.screen) return
        val query = ticket.queries.getOrNull(ticket.index)
        if (query == null) {
            finishFavorites(ticket)
            return
        }
        val started = try {
            reads.readStoreAvailability(query.storeId, query.deviceTypeId, query.name, favoriteItemSink(ticket.id, query.key))
        } catch (_: Exception) { false }
        if (started) return
        ticket.failures++
        ticket.lastError = "读取请求没有发出，请稍后重试。"
        LaundryFavoritePlanner.markGroupFailed(ticket.plan, query, ticket.statuses)
        ticket.index++
        publishFavoriteStatuses(ticket)
    }
}

private fun LaundrySliceMachine.finishFavorites(ticket: FavoritesTicket) {
    if (favoritesTicket !== ticket) return
    favoritesTicket = null
    val current = state.favorites
    val issue = LaundryIssuePolicy.favoritesFinishIssue(ticket.failures, ticket.succeeded, ticket.lastError)
    update(state.copy(favorites = current.copy(
        statuses = ticket.statuses.toMap(),
        loading = false,
        updatedAt = if (ticket.succeeded > 0) clock() else current.updatedAt,
        issue = issue,
    )))
}

private fun LaundrySliceMachine.failFavorites(ticket: FavoritesTicket, message: String): LaundryActionResult.Rejected {
    if (favoritesTicket === ticket) favoritesTicket = null
    val base = LaundryIssuePolicy.favoritesFailure(message)
    update(state.copy(favorites = state.favorites.copy(loading = false, issue = base)))
    return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, base)
}

internal fun LaundrySliceMachine.openFavoritesLocked(target: String?): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
    if (state.screen != LaundryScreen.HOME) return reject(LaundryRejection.NotAvailable, "请先返回 U净首页。")
    if (serviceClosedNow()) return closedNow()
    val ticket = FavoritesTicket(++serial, target)
    favoritesTicket = ticket
    update(state.copy(screen = LaundryScreen.FAVORITES, favorites = LaundryFavoritesState(loading = true), notice = null))
    val started = try { reads.readFavorites(favoriteListSink(ticket.id)) } catch (_: Exception) { false }
    if (!started && favoritesTicket === ticket) return failFavorites(ticket, "收藏暂时无法读取，请稍后重试。")
    return LaundryActionResult.Applied(state)
}

internal fun LaundrySliceMachine.refreshHomeFavoritesLocked(): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady)
    if (state.screen != LaundryScreen.HOME) return reject(LaundryRejection.NotAvailable)
    if (state.favorites.loading) return reject(LaundryRejection.Busy)
    if (serviceClosedNow()) return closedNow()
    val ticket = FavoritesTicket(++serial, screen = LaundryScreen.HOME)
    favoritesTicket = ticket
    update(state.copy(favorites = state.favorites.copy(loading = true, issue = null)))
    val started = try { reads.readFavorites(favoriteListSink(ticket.id)) } catch (_: Exception) { false }
    if (!started && favoritesTicket === ticket) return failFavorites(ticket, "收藏暂时无法读取，请稍后重试。")
    return LaundryActionResult.Applied(state)
}

internal fun LaundrySliceMachine.refreshFavoritesLocked(): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
    if (state.screen != LaundryScreen.FAVORITES) return reject(LaundryRejection.NotAvailable, "请先进入收藏设备。")
    val current = state.favorites
    if (current.loading) return reject(LaundryRejection.Busy, "正在刷新收藏状态，请稍候。")
    if (serviceClosedNow()) return closedNow()
    val ticket = FavoritesTicket(++serial)
    favoritesTicket = ticket
    if (current.items.isEmpty()) {
        update(state.copy(favorites = current.copy(loading = true, loaded = false, statuses = emptyMap(), issue = null)))
        val started = try { reads.readFavorites(favoriteListSink(ticket.id)) } catch (_: Exception) { false }
        if (!started && favoritesTicket === ticket) return failFavorites(ticket, "收藏暂时无法读取，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }
    val initial = laundryFavoriteInitialStatuses(current.items)
    val queries = current.items.mapNotNull(::laundryFavoriteQuery)
    ticket.statuses.putAll(initial)
    ticket.schedule(queries)
    ticket.stage = FavoritesStage.ITEMS
    update(state.copy(favorites = current.copy(
        statuses = initial,
        loading = queries.isNotEmpty(),
        issue = null,
        updatedAt = if (queries.isEmpty()) clock() else current.updatedAt,
    )))
    if (queries.isEmpty()) {
        if (favoritesTicket === ticket) favoritesTicket = null
        return LaundryActionResult.Applied(state)
    }
    pumpFavorites(ticket)
    return LaundryActionResult.Applied(state)
}

internal fun LaundrySliceMachine.openFavoriteLocked(key: String): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
    if (state.screen != LaundryScreen.FAVORITES) return reject(LaundryRejection.NotAvailable, "请先进入收藏设备。")
    val favorites = state.favorites
    if (favorites.loading) return reject(LaundryRejection.Busy, "正在刷新收藏状态，请稍候。")
    val item = favorites.items.firstOrNull { it.key == key }
        ?: return reject(LaundryRejection.NotAvailable, "收藏项已变化，请刷新后重试。")
    if (serviceClosedNow()) return closedNow()
    return when (item.kind) {
        LaundryFavoriteKind.STORE -> beginStore(
            LaundryStoreRef(item.id, item.storeName, item.deviceTypeId, item.total),
            LaundryStoreOrigin.FAVORITES,
        )
        LaundryFavoriteKind.WASHER -> {
            // Native: open the washer's store page (real storeAvailability) instead of the old page.
            if (item.storeId.isNotEmpty()) {
                beginStore(
                    LaundryStoreRef(item.storeId, item.storeName, 0, null),
                    LaundryStoreOrigin.FAVORITES,
                )
            } else {
                update(state.copy(favorites = favorites.copy(issue = "这台洗衣机缺少洗衣房信息，请重新扫码查询。")))
                LaundryActionResult.Rejected(state, LaundryRejection.NotAvailable, "这台洗衣机缺少洗衣房信息，请重新扫码查询。")
            }
        }
    }
}
