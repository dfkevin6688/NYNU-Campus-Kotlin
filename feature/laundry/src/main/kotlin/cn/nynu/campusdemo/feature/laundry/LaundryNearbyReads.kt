package cn.nynu.campusdemo.feature.laundry

internal class NearbyTicket(
    val id: Long,
    val buildingLabel: String,
    val floor: String,
    val other: Boolean,
    val plan: LaundryBuildingQuery?,
) {
    var stage: NearbyStage = NearbyStage.PRIMARY
    var primaryRows: List<LaundryNearbyRow> = emptyList()
}

internal enum class NearbyStage { PRIMARY, FALLBACK }

private fun LaundrySliceMachine.nearbySink(id: Long, stage: NearbyStage): LaundryReadSink =
    object : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = synchronized(this@nearbySink) {
            onNearbyReply(id, stage, reply)
        }
    }

internal fun LaundrySliceMachine.startNearbyQuery(floor: String, reset: Boolean): LaundryActionResult {
    val current = state.nearby
    val area = current.area
    val tab = current.building
    if (area == LaundryArea.NONE || tab.isEmpty()) return reject(LaundryRejection.NotAvailable, "请先选择片区和宿舍楼。")
    val label = "${area.title} $tab"
    val other = area == LaundryArea.EAST && tab == LaundryCampusBuildings.OTHER
    val plan = if (other) null else laundryBuildingQuery(area, tab)
    if (!other && plan == null) return reject(LaundryRejection.NotAvailable, "该宿舍楼暂不支持查询。")
    val ticket = NearbyTicket(++serial, label, floor, other, plan)
    nearbyTicket = ticket
    update(state.copy(
        screen = LaundryScreen.NEARBY,
        nearby = current.copy(
            floor = floor,
            loading = true,
            loaded = if (reset) false else current.loaded,
            rows = if (reset) emptyList() else current.rows,
            floors = if (reset) emptyList() else current.floors,
            updatedAt = if (reset) null else current.updatedAt,
            issue = null,
        ),
    ))
    val started = try {
        if (other || plan == null) reads.readEastNearby(nearbySink(ticket.id, NearbyStage.PRIMARY))
        else reads.readBuilding(plan.primary, nearbySink(ticket.id, NearbyStage.PRIMARY))
    } catch (_: Exception) { false }
    if (!started && nearbyTicket === ticket) return failNearby(ticket, "读取请求没有发出，请稍后重试。")
    return LaundryActionResult.Applied(state)
}

private fun LaundrySliceMachine.onNearbyReply(id: Long, stage: NearbyStage, reply: LaundryReadReply) {
    if (closed) return
    val ticket = nearbyTicket ?: return
    if (ticket.id != id || ticket.stage != stage) return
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
            failNearby(ticket, reply.message)
            return
        }
        is LaundryReadReply.Ok -> {
            val storeList = reply.data.optJSONArray("storeList")
            if (storeList == null) {
                failNearby(ticket, "U净返回的洗衣房列表格式异常，请稍后重试。")
                return
            }
            val rows = try {
                laundryNearbyRows(ticket.buildingLabel, ticket.other, storeList)
            } catch (_: Exception) {
                null
            }
            if (rows == null) {
                failNearby(ticket, "U净返回的洗衣房列表格式异常，请稍后重试。")
                return
            }
            if (stage == NearbyStage.PRIMARY) {
                val plan = ticket.plan
                if (plan != null && LaundryNearbyPolicy.shouldQueryFallback(ticket.other, plan, rows)) {
                    val fallback = plan.fallback ?: return
                    ticket.primaryRows = rows
                    ticket.stage = NearbyStage.FALLBACK
                    val started = try {
                        reads.readBuilding(fallback, nearbySink(ticket.id, NearbyStage.FALLBACK))
                    } catch (_: Exception) { false }
                    if (!started && nearbyTicket === ticket) failNearby(ticket, "读取请求没有发出，请稍后重试。")
                    return
                }
                acceptNearby(ticket, rows)
                return
            }
            acceptNearby(ticket, LaundryNearbyPolicy.mergeRows(ticket.primaryRows, rows))
        }
    }
}

private fun LaundrySliceMachine.acceptNearby(ticket: NearbyTicket, rows: List<LaundryNearbyRow>) {
    if (nearbyTicket === ticket) nearbyTicket = null
    val current = state.nearby
    if (closed || state.screen != LaundryScreen.NEARBY || current.buildingLabel != ticket.buildingLabel || current.floor != ticket.floor) return
    update(state.copy(nearby = current.copy(
        loading = false,
        loaded = true,
        rows = rows,
        floors = laundryNearbyFloors(rows, ticket.floor, ticket.other),
        updatedAt = clock(),
        issue = null,
    )))
}

private fun LaundrySliceMachine.failNearby(ticket: NearbyTicket, message: String): LaundryActionResult.Rejected {
    if (nearbyTicket === ticket) nearbyTicket = null
    val current = state.nearby
    val kept = current.loaded && current.rows.isNotEmpty()
    val issue = LaundryIssuePolicy.nearbyFailure(kept, message)
    update(state.copy(nearby = current.copy(loading = false, issue = issue)))
    return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, issue)
}
