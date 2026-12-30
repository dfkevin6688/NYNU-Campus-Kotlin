package cn.nynu.campusdemo.feature.laundry

internal class StoreTicket(val id: Long, val ref: LaundryStoreRef, val origin: LaundryStoreOrigin)

private fun LaundrySliceMachine.storeSink(id: Long): LaundryReadSink =
    object : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = synchronized(this@storeSink) {
            onStoreReply(id, reply)
        }
    }

internal fun LaundrySliceMachine.beginStore(ref: LaundryStoreRef, origin: LaundryStoreOrigin): LaundryActionResult {
    val ticket = StoreTicket(++serial, ref, origin)
    storeTicket = ticket
    update(state.copy(
        screen = LaundryScreen.STORE,
        store = LaundryStoreState(store = ref, origin = origin, loading = true),
        notice = null,
    ))
    val started = try {
        reads.readStoreAvailability(ref.id, ref.deviceTypeId ?: 0, ref.name, storeSink(ticket.id))
    } catch (_: Exception) { false }
    if (!started && storeTicket === ticket) return failStore(ticket, "读取请求没有发出，请稍后重试。")
    return LaundryActionResult.Applied(state)
}

private fun LaundrySliceMachine.onStoreReply(id: Long, reply: LaundryReadReply) {
    if (closed) return
    val ticket = storeTicket ?: return
    if (ticket.id != id) return
    if (state.screen != LaundryScreen.STORE || state.store?.store != ticket.ref) return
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
            if (storeTicket === ticket) storeTicket = null
            val store = state.store ?: return
            val issue = LaundryIssuePolicy.storeFailure(store.display != null, reply.message)
            update(state.copy(store = store.copy(loading = false, issue = issue)))
            return
        }
        is LaundryReadReply.Ok -> {
            if (storeTicket === ticket) storeTicket = null
            val store = state.store ?: return
            val now = clock()
            val models = laundryDeviceModels(reply.data)
            if (models == null) {
                val issue = LaundryIssuePolicy.storeMissingModelsIssue(store.display != null)
                update(state.copy(store = store.copy(loading = false, issue = issue)))
                return
            }
            val display = laundryStoreDisplay(store.store.name, models, now, zone)
            val issue = LaundryIssuePolicy.storeSuccessIssue(models.size)
            var next = state.copy(store = store.copy(
                loading = false,
                loaded = true,
                display = display,
                updatedAt = now,
                issue = issue,
            ))
            // 从收藏进入的真实店铺回包也更新对应店铺收藏的状态（真实汇总，缺失时为「待确认」），
            // 返回收藏页时不必再等一次刷新；不触碰其它收藏项，也不写回本地收藏数据。
            if (ticket.origin == LaundryStoreOrigin.FAVORITES) {
                val key = "store:${ticket.ref.id}"
                if (next.favorites.items.any { it.kind == LaundryFavoriteKind.STORE && it.key == key }) {
                    next = next.copy(favorites = next.favorites.copy(
                        statuses = next.favorites.statuses + (key to laundryStoreFavoriteStatus(reply.data)),
                    ))
                }
            }
            update(next)
        }
    }
}

private fun LaundrySliceMachine.failStore(ticket: StoreTicket, message: String): LaundryActionResult.Rejected {
    if (storeTicket === ticket) storeTicket = null
    val store = state.store ?: return reject(LaundryRejection.NotAvailable, "当前没有打开的洗衣房。")
    val issue = LaundryIssuePolicy.storeFailure(store.display != null, message)
    update(state.copy(store = store.copy(loading = false, issue = issue)))
    return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, issue)
}

internal fun LaundrySliceMachine.openNearbyStoreLocked(storeId: String): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
    if (state.screen != LaundryScreen.NEARBY) return reject(LaundryRejection.NotAvailable, "请先进入附近洗衣机。")
    val current = state.nearby
    if (!current.loaded) return reject(LaundryRejection.NotAvailable, "请等待附近查询完成。")
    if (current.loading) return reject(LaundryRejection.Busy, "正在查询，请稍候。")
    val row = current.visibleRows.firstOrNull { it.storeId == storeId }
        ?: return reject(LaundryRejection.NotAvailable, "该洗衣点已不在当前结果中，请刷新后重试。")
    if (serviceClosedNow()) return closedNow()
    return beginStore(LaundryStoreRef(row.storeId, row.name, deviceTypeId = null, total = row.total), LaundryStoreOrigin.NEARBY)
}

internal fun LaundrySliceMachine.refreshStoreLocked(): LaundryActionResult {
    if (closed) return reject(LaundryRejection.Closed)
    if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
    if (state.screen != LaundryScreen.STORE) return reject(LaundryRejection.NotAvailable, "当前没有打开的洗衣房。")
    val store = state.store ?: return reject(LaundryRejection.NotAvailable, "当前没有打开的洗衣房。")
    if (store.loading) return reject(LaundryRejection.Busy, "正在查询，请稍候。")
    if (serviceClosedNow()) return closedNow()
    val ticket = StoreTicket(++serial, store.store, store.origin)
    storeTicket = ticket
    update(state.copy(store = store.copy(loading = true, issue = null)))
    val started = try {
        reads.readStoreAvailability(store.store.id, store.store.deviceTypeId ?: 0, store.store.name, storeSink(ticket.id))
    } catch (_: Exception) { false }
    if (!started && storeTicket === ticket) return failStore(ticket, "读取请求没有发出，请稍后重试。")
    return LaundryActionResult.Applied(state)
}
