package cn.nynu.campusdemo.feature.laundry

import java.time.ZoneId

/**
 * U净原生第一片状态机（纯 Kotlin；无 Android / Compose / 网络依赖，可注入假宿主与假读取）。
 *
 * 覆盖：会话门禁（未登录/授权中/就绪/不可用/失败/加载）、官方登录入口委托、退出登录、附近寝室选择
 * （片区 → 宿舍楼 → 楼层，换楼栋/换楼层/刷新全部发起真实查询）、收藏只读列表与真实状态刷新、洗衣房设备
 * 状态只读与刷新、导航/返回、幂等/重复点击/并发切换/迟到回包/取消/重置/关闭。
 *
 * 关键语义（均由合成测试固定，见 `LaundrySliceMachineTest`）：
 *  - **不伪造官方状态**：Ready 只来自宿主 `session()` 的 `signedIn`；`openSignIn` 只进入 Authorizing；
 *    扫码/设备/订单/支付一律委托宿主旧路径（[LaundryLegacyTarget]），不在本模块内推断。
 *  - **换楼层/换楼栋/刷新 = 真实查询**：每次选择都向 [LaundryReadGateway] 发起 `buildingStores`/`eastNearbyStores`
 *    读取；楼层只筛选当前楼栋最近一次**已接受**回包，绝不用本地缓存冒充新查询，也不跨楼栋复用旧行。
 *  - **迟到回包**：每次读取有单调票据；切换目标、返回、重置、关闭、401/不可用都会使旧票据失效，
 *    旧回包只被丢弃，不覆盖新状态。
 *  - **并发/重复点击**：同目标在途时重复刷新/重复选择返回 `Busy`（不再发第二次请求）；不同楼层/楼栋可覆盖
 *    在途目标，但只接受最新目标的回包。返回键可取消在途查询。
 *  - **错误保留旧结果**：刷新/换层失败时保留同楼栋上一次真实结果并明确标注「显示上次结果」；
 *    新楼栋失败则保持为空且 `loaded = false`，不展示其它楼栋的旧数据。
 *  - **不本地推断**：服务暂停只来自发布时段（22:30–06:00，与现有 2005 文案一致）或上游 Unavailable 回包；
 *    设备/收藏状态缺失只显示「状态待确认」/「请在原页面查看设备状态」。
 *
 * 线程：公开动作与回包处理均 `@Synchronized`；`state` 可跨线程读取。[onState] 在状态变化时于当前线程回调
 * （可在任意线程），宿主应 post 到主线程更新 Compose。`read*`/`host.*` 实现不得在调用内阻塞等待另一线程回调；
 * 允许在调用内同步回调 [LaundryReadSink.complete]（锁可重入）。`onState` 回调不得反向阻塞控制器。
 */
internal class LaundrySliceMachine(
    private val host: LaundryHostPort,
    private val reads: LaundryReadGateway,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = LaundryServiceWindow.zone,
    private val onState: (LaundrySliceState) -> Unit = {},
) {
    @Volatile
    var state: LaundrySliceState = LaundrySliceState()
        private set

    private var closed = false
    private var started = false
    private var serial = 0L

    private var nearbyTicket: NearbyTicket? = null
    private var favoritesTicket: FavoritesTicket? = null
    private var storeTicket: StoreTicket? = null

    // ---------------------------------------------------------------- 生命周期 / 会话

    /** 首次启动：读取宿主会话；重复调用幂等（不再读第二次）。 */
    @Synchronized
    fun start(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (started) return LaundryActionResult.Applied(state)
        started = true
        return readSession(LaundryGate.Checking)
    }

    /**
     * 重新读取宿主会话。宿主在以下时机调用：官方登录流程返回后、页面回到前台、旧页订单/退出后、用户点「重试」。
     * 只有 `session().signedIn == true` 才进入 Ready；否则按来源给出提示并回到未登录。读取失败时：
     * 当前 Ready 保留页面并给提示；其它状态进入 Failed。
     */
    @Synchronized
    fun refreshSession(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        val previous = state.gate
        if (previous is LaundryGate.Failed) update(LaundrySliceState(gate = LaundryGate.Checking))
        return readSession(previous)
    }

    /** 取消全部在途读取与页面状态并重新读取会话（宿主在 scope/epoch 变更、旧页重开时调用）。 */
    @Synchronized
    fun reset(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        clearReads()
        started = true
        update(LaundrySliceState(gate = LaundryGate.Checking))
        return readSession(LaundryGate.Checking)
    }

    /** 宿主销毁时调用；之后所有动作被拒绝、所有迟到回包被忽略。 */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        clearReads()
    }

    @Synchronized
    fun dismissNotice(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.notice == null) return LaundryActionResult.Applied(state)
        update(state.copy(notice = null))
        return LaundryActionResult.Applied(state)
    }

    // ---------------------------------------------------------------- 登录入口（官方流程由宿主打开）

    /**
     * 未登录页的「打开 U净官方登录」。宿主返回 true 才进入 Authorizing；之后必须由宿主在官方流程返回时调用
     * [refreshSession] 让会话事实说话，本方法本身绝不把状态置为 Ready。
     */
    @Synchronized
    fun openSignIn(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        when (state.gate) {
            is LaundryGate.SignedOut -> Unit
            LaundryGate.Authorizing -> return reject(LaundryRejection.Busy, "正在等待官方登录完成。")
            else -> return reject(LaundryRejection.NotAvailable, "当前状态不需要登录。")
        }
        val opened = try { host.openOfficialSignIn() } catch (_: Exception) { false }
        if (!opened) {
            update(state.copy(notice = "无法打开 U净官方登录，请稍后重试。"))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostRefused, "无法打开 U净官方登录，请稍后重试。")
        }
        update(state.copy(gate = LaundryGate.Authorizing, notice = null))
        return LaundryActionResult.Applied(state)
    }

    /** 取消正在进行的官方登录流程；宿主无法取消时保持 Authorizing（不假装已取消）。 */
    @Synchronized
    fun cancelSignIn(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Authorizing) return reject(LaundryRejection.NotAvailable, "当前没有正在进行的登录。")
        val cancelled = try { host.cancelOfficialSignIn() } catch (_: Exception) { false }
        if (!cancelled) return reject(LaundryRejection.NotAvailable, "当前无法取消官方登录，请返回后重新检查。")
        if (state.gate is LaundryGate.Authorizing) {
            update(state.copy(gate = LaundryGate.SignedOut(), notice = "已取消登录。"))
        }
        return LaundryActionResult.Applied(state)
    }

    /**
     * 退出 U净登录（Ready 或服务不可用但已登录时可用）。宿主操作失败或之后会话仍为已登录时保持原状态并提示，
     * 不伪造退出成功；只有重读会话确认未登录才进入未登录页。
     */
    @Synchronized
    fun signOut(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        val previous = state
        val allowed = previous.gate is LaundryGate.Ready || previous.gate is LaundryGate.Unavailable
        if (!allowed) return reject(LaundryRejection.NotReady, "当前没有可退出的 U净登录。")
        val ok = try { host.signOut() } catch (_: Exception) { false }
        if (!ok) {
            update(previous.copy(notice = "退出登录失败，请重试。"))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, "退出登录失败，请重试。")
        }
        val session = try { host.session() } catch (_: Exception) { null }
        if (session == null) {
            clearReads()
            update(LaundrySliceState(gate = LaundryGate.Failed("退出后无法确认登录状态，请重试。")))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, "退出后无法确认登录状态，请重试。")
        }
        if (session.signedIn) {
            update(previous.copy(notice = "退出登录未完成，请重试。"))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, "退出登录未完成，请重试。")
        }
        clearReads()
        update(LaundrySliceState(
            gate = LaundryGate.SignedOut(laundryPhoneMask(session.phone)),
            notice = "已退出 U净登录。",
        ))
        return LaundryActionResult.Applied(state)
    }

    /** 不可用页的「打开原 U净页面」：仅当宿主标记了需要旧页继续处理的目标（如进行中订单）。 */
    @Synchronized
    fun openLegacy(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        val gate = state.gate as? LaundryGate.Unavailable
        val target = gate?.legacy ?: return reject(LaundryRejection.NotAvailable, "当前没有需要打开原页面的操作。")
        val opened = try { host.openLegacy(target) } catch (_: Exception) { false }
        if (!opened) {
            update(state.copy(notice = "无法打开原 U净页面，请稍后重试。"))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostRefused, "无法打开原 U净页面，请稍后重试。")
        }
        return LaundryActionResult.Applied(state)
    }

    /** 扫码/设备详情入口：委托旧路径（第二片才迁原生），不进入 Ready 以外的任何设备状态。 */
    @Synchronized
    fun scan(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        val screen = state.screen
        if (screen != LaundryScreen.HOME && screen != LaundryScreen.NEARBY) {
            return reject(LaundryRejection.NotAvailable, "当前页面不能扫码。")
        }
        if (screen == LaundryScreen.NEARBY && state.nearby.loading) return reject(LaundryRejection.Busy, "正在查询，请稍候。")
        if (serviceClosedNow()) return closedNow()
        val opened = try { host.openLegacy(LaundryLegacyTarget.Scan) } catch (_: Exception) { false }
        if (!opened) {
            update(state.copy(notice = "无法打开扫码入口，请稍后重试。"))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostRefused, "无法打开扫码入口，请稍后重试。")
        }
        return LaundryActionResult.Applied(state)
    }

    // ---------------------------------------------------------------- 附近选择与真实查询

    @Synchronized
    fun openNearby(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.HOME) return reject(LaundryRejection.NotAvailable, "请先返回 U净首页。")
        if (serviceClosedNow()) return closedNow()
        if (favoritesTicket?.screen == LaundryScreen.HOME) favoritesTicket = null
        update(state.copy(screen = LaundryScreen.NEARBY, notice = null, nearby = state.nearby.copy(issue = null),
            favorites = state.favorites.copy(loading = false)))
        val current = state.nearby
        // 返回后再次进入：已选楼栋但没有可接受结果（如刚才在途查询被返回取消）时重新发起真实查询。
        if (current.area != LaundryArea.NONE && current.building.isNotEmpty() && !current.loaded && !current.loading && nearbyTicket == null) {
            return startNearbyQuery(current.floor, reset = false)
        }
        return LaundryActionResult.Applied(state)
    }

    /** 切换片区：只改变选择并清空旧楼栋结果，不发起查询；旧在途回包作废。 */
    @Synchronized
    fun selectArea(area: LaundryArea): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.NEARBY) return reject(LaundryRejection.NotAvailable, "请先进入附近洗衣机。")
        if (area == LaundryArea.NONE) return reject(LaundryRejection.NotAvailable, "请选择片区。")
        if (area == state.nearby.area) return LaundryActionResult.Applied(state)
        nearbyTicket = null
        update(state.copy(nearby = LaundryNearbyState(area = area)))
        return LaundryActionResult.Applied(state)
    }

    /**
     * 选择宿舍楼：换楼栋立即发起真实查询并清空旧楼栋数据；同楼栋已有结果/在途时不重复请求；
     * 同楼栋上次失败（无结果）时重试。
     */
    @Synchronized
    fun selectBuilding(tab: String): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.NEARBY) return reject(LaundryRejection.NotAvailable, "请先进入附近洗衣机。")
        val area = state.nearby.area
        if (area == LaundryArea.NONE) return reject(LaundryRejection.NotAvailable, "请先选择片区。")
        if (tab !in LaundryCampusBuildings.buildings(area)) return reject(LaundryRejection.NotAvailable, "未知的宿舍楼。")
        if (serviceClosedNow()) return closedNow()
        val current = state.nearby
        val label = "${area.title} $tab"
        if (current.buildingLabel == label) {
            if (current.loaded || current.loading) return LaundryActionResult.Applied(state)
            return startNearbyQuery(current.floor, reset = false)
        }
        nearbyTicket = null
        update(state.copy(nearby = LaundryNearbyState(area = area, building = tab)))
        return startNearbyQuery("", reset = true)
    }

    /**
     * 选择楼层（""=全部楼层，"unknown"=楼层待确认，其余为数字）：**每次切换都重新发起真实查询**
     * （沿用现有 `buildingStores` 查询口径，不把本地筛选当查询）；同一楼层重复点击幂等不重复请求。
     */
    @Synchronized
    fun selectFloor(floor: String): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.NEARBY) return reject(LaundryRejection.NotAvailable, "请先进入附近洗衣机。")
        val current = state.nearby
        if (current.area == LaundryArea.NONE || current.building.isEmpty()) return reject(LaundryRejection.NotAvailable, "请先选择宿舍楼。")
        if (current.other) return reject(LaundryRejection.NotAvailable, "其他洗衣点不支持按楼层筛选。")
        if (!current.loaded) return reject(LaundryRejection.NotAvailable, "请等待当前楼栋查询完成。")
        if (floor.isNotEmpty() && floor !in current.floors) return reject(LaundryRejection.NotAvailable, "所选楼层不在当前结果中。")
        if (floor == current.floor) return LaundryActionResult.Applied(state)
        if (serviceClosedNow()) return closedNow()
        return startNearbyQuery(floor, reset = false)
    }

    /** 刷新区当前楼栋：真实重查；同目标在途时拒绝重复点击（不再发第二次请求）。 */
    @Synchronized
    fun refreshNearby(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.NEARBY) return reject(LaundryRejection.NotAvailable, "请先进入附近洗衣机。")
        val current = state.nearby
        if (current.area == LaundryArea.NONE || current.building.isEmpty()) return reject(LaundryRejection.NotAvailable, "请先选择片区和宿舍楼。")
        if (current.loading) return reject(LaundryRejection.Busy, "正在查询，请稍候。")
        if (serviceClosedNow()) return closedNow()
        return startNearbyQuery(current.floor, reset = false)
    }

    /**
     * 打开附近列表中的洗衣房（只读设备状态）。只允许当前楼层筛选下可见的行；在途查询时拒绝（避免打开旧行）。
     */
    @Synchronized
    fun openNearbyStore(storeId: String): LaundryActionResult {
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

    // ---------------------------------------------------------------- 收藏（只读 + 真实状态刷新）

    /**
     * 进入收藏：从宿主只读加载收藏项（旧页 localStorage 或宿主存储），随后对每个可查项发起真实
     * `storeAvailability` 刷新；返回前不展示任何推测状态。空收藏/无可用查询不产生请求。
     */
    @Synchronized
    fun openFavorites(target: String? = null): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady, "请先完成登录。")
        if (state.screen != LaundryScreen.HOME) return reject(LaundryRejection.NotAvailable, "请先返回 U净首页。")
        if (serviceClosedNow()) return closedNow()
        val ticket = FavoritesTicket(++serial, target)
        favoritesTicket = ticket
        update(state.copy(screen = LaundryScreen.FAVORITES, favorites = LaundryFavoritesState(loading = true), notice = null))
        val started = try { reads.readFavorites(FavoriteListSink(ticket.id)) } catch (_: Exception) { false }
        if (!started && favoritesTicket === ticket) return failFavorites(ticket, "收藏暂时无法读取，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }

    /** 首页的内嵌收藏只复用收藏/洗衣房的既有读取，不切页、不扫码、不创建订单。 */
    @Synchronized
    fun refreshHomeFavorites(): LaundryActionResult {
        if (closed) return reject(LaundryRejection.Closed)
        if (state.gate !is LaundryGate.Ready) return reject(LaundryRejection.NotReady)
        if (state.screen != LaundryScreen.HOME) return reject(LaundryRejection.NotAvailable)
        if (state.favorites.loading) return reject(LaundryRejection.Busy)
        if (serviceClosedNow()) return closedNow()
        val ticket = FavoritesTicket(++serial, screen = LaundryScreen.HOME)
        favoritesTicket = ticket
        update(state.copy(favorites = state.favorites.copy(loading = true, issue = null)))
        val started = try { reads.readFavorites(FavoriteListSink(ticket.id)) } catch (_: Exception) { false }
        if (!started && favoritesTicket === ticket) return failFavorites(ticket, "收藏暂时无法读取，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }

    /** 收藏页刷新：重新查询真实状态（空收藏时重读收藏列表）；在途时拒绝重复点击。 */
    @Synchronized
    fun refreshFavorites(): LaundryActionResult {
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
            val started = try { reads.readFavorites(FavoriteListSink(ticket.id)) } catch (_: Exception) { false }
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

    /**
     * 打开收藏项：店铺收藏进入原生洗衣房只读页（真实 `storeAvailability`）；洗衣机收藏委托旧页设备详情。
     * 收藏刷新在途时拒绝（与旧页一致，避免点到状态不一致的项）。
     */
    @Synchronized
    fun openFavorite(key: String): LaundryActionResult {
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

    // ---------------------------------------------------------------- 洗衣房只读页

    /** 刷新当前洗衣房设备状态（真实 `storeAvailability`）；在途时拒绝重复点击。 */
    @Synchronized
    fun refreshStore(): LaundryActionResult {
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
            reads.readStoreAvailability(store.store.id, store.store.deviceTypeId ?: 0, store.store.name, StoreSink(ticket.id))
        } catch (_: Exception) { false }
        if (!started && storeTicket === ticket) return failStore(ticket, "读取请求没有发出，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }

    /**
     * 返回上一级：洗衣房 → 来源页（附近/收藏），附近/收藏 → 首页；首页或非 Ready 返回 false 交宿主处理。
     * 返回会取消在途读取，之后到达的旧回包被忽略；在途附近查询被取消时丢弃其未完成选择（重进后重新真实查询）。
     */
    @Synchronized
    fun back(): Boolean {
        if (closed) return false
        if (state.gate !is LaundryGate.Ready) return false
        return when (state.screen) {
            LaundryScreen.HOME -> false
            LaundryScreen.STORE -> {
                storeTicket = null
                val origin = state.store?.origin ?: LaundryStoreOrigin.NEARBY
                val target = if (origin == LaundryStoreOrigin.FAVORITES) LaundryScreen.FAVORITES else LaundryScreen.NEARBY
                update(state.copy(screen = target, store = null, notice = null))
                true
            }
            LaundryScreen.NEARBY -> {
                val wasLoading = state.nearby.loading
                nearbyTicket = null
                val nearby = if (wasLoading) {
                    LaundryNearbyState(area = state.nearby.area, building = state.nearby.building)
                } else state.nearby.copy(loading = false)
                update(state.copy(screen = LaundryScreen.HOME, notice = null, nearby = nearby))
                true
            }
            LaundryScreen.FAVORITES -> {
                favoritesTicket = null
                update(state.copy(screen = LaundryScreen.HOME, notice = null, favorites = state.favorites.copy(loading = false)))
                true
            }
        }
    }

    // ---------------------------------------------------------------- 会话读取内部

    private fun readSession(previous: LaundryGate): LaundryActionResult {
        val session = try {
            host.session()
        } catch (_: Exception) {
            if (previous is LaundryGate.Ready) {
                val message = "登录状态刷新失败，请稍后重试。"
                update(state.copy(notice = message))
                return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, message)
            }
            clearReads()
            val message = "登录状态读取失败，请重试。"
            update(LaundrySliceState(gate = LaundryGate.Failed(message)))
            return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, message)
        }
        if (!session.signedIn) {
            clearReads()
            val notice = when (previous) {
                is LaundryGate.Authorizing -> "尚未完成 U净登录，请重新打开官方登录。"
                is LaundryGate.Ready -> "登录状态已失效，请重新登录。"
                else -> null
            }
            update(LaundrySliceState(
                gate = LaundryGate.SignedOut(laundryPhoneMask(session.phone)),
                notice = notice,
            ))
            return LaundryActionResult.Applied(state)
        }
        if (session.orderPending || session.orderId.isNotBlank()) {
            return stopUnavailable("有进行中的 U净订单，请使用原 U净页面继续处理。", LaundryLegacyTarget.PendingOrder)
        }
        if (serviceClosedNow()) {
            return stopUnavailable(LaundryServiceWindow.CLOSED_REASON, null)
        }
        val ready = LaundryGate.Ready(laundryPhoneMask(session.phone), session.checkoutEnabled)
        if (previous is LaundryGate.Ready) {
            update(state.copy(gate = ready, notice = null))
        } else {
            clearReads()
            update(LaundrySliceState(gate = ready))
        }
        return LaundryActionResult.Applied(state)
    }

    private fun signedOutExpired() {
        clearReads()
        update(LaundrySliceState(
            gate = LaundryGate.SignedOut(),
            notice = "登录已过期，请重新登录。",
        ))
    }

    private fun stopUnavailable(reason: String, legacy: LaundryLegacyTarget?): LaundryActionResult {
        clearReads()
        val text = reason.ifBlank { "U净当前暂不可用，请稍后再试。" }
        update(LaundrySliceState(gate = LaundryGate.Unavailable(text, legacy)))
        return LaundryActionResult.Applied(state)
    }

    private fun serviceClosedNow(): Boolean = LaundryServiceWindow.closedAt(clock(), zone)

    private fun closedNow(): LaundryActionResult {
        clearReads()
        update(LaundrySliceState(gate = LaundryGate.Unavailable(LaundryServiceWindow.CLOSED_REASON)))
        return LaundryActionResult.Rejected(state, LaundryRejection.NotAvailable, LaundryServiceWindow.CLOSED_REASON)
    }

    private fun clearReads() {
        nearbyTicket = null
        favoritesTicket = null
        storeTicket = null
    }

    // ---------------------------------------------------------------- 附近查询内部

    private class NearbyTicket(
        val id: Long,
        val buildingLabel: String,
        val floor: String,
        val other: Boolean,
        val plan: LaundryBuildingQuery?,
    ) {
        var stage: NearbyStage = NearbyStage.PRIMARY
        var primaryRows: List<LaundryNearbyRow> = emptyList()
    }

    private enum class NearbyStage { PRIMARY, FALLBACK }

    private inner class NearbySink(private val id: Long, private val stage: NearbyStage) : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = onNearbyReply(id, stage, reply)
    }

    private fun startNearbyQuery(floor: String, reset: Boolean): LaundryActionResult {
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
            if (other || plan == null) reads.readEastNearby(NearbySink(ticket.id, NearbyStage.PRIMARY))
            else reads.readBuilding(plan.primary, NearbySink(ticket.id, NearbyStage.PRIMARY))
        } catch (_: Exception) { false }
        if (!started && nearbyTicket === ticket) return failNearby(ticket, "读取请求没有发出，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }

    @Synchronized
    private fun onNearbyReply(id: Long, stage: NearbyStage, reply: LaundryReadReply) {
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
                    if (!ticket.other && plan?.fallback != null && (plan.fallbackAlways || rows.isEmpty())) {
                        ticket.primaryRows = rows
                        ticket.stage = NearbyStage.FALLBACK
                        val started = try {
                            reads.readBuilding(plan.fallback, NearbySink(ticket.id, NearbyStage.FALLBACK))
                        } catch (_: Exception) { false }
                        if (!started && nearbyTicket === ticket) failNearby(ticket, "读取请求没有发出，请稍后重试。")
                        return
                    }
                    acceptNearby(ticket, rows)
                    return
                }
                acceptNearby(ticket, mergeNearby(ticket.primaryRows, rows))
            }
        }
    }

    /** Union of the two index forms (primary first, fallback extras), deduped by store id. */
    private fun mergeNearby(primary: List<LaundryNearbyRow>, fallback: List<LaundryNearbyRow>): List<LaundryNearbyRow> {
        if (primary.isEmpty()) return fallback
        val seen = HashSet<String>(primary.size + fallback.size)
        val rows = ArrayList<LaundryNearbyRow>(primary.size + fallback.size)
        for (row in primary) if (seen.add(row.storeId)) rows += row
        for (row in fallback) if (seen.add(row.storeId)) rows += row
        return rows
    }

    private fun acceptNearby(ticket: NearbyTicket, rows: List<LaundryNearbyRow>) {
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

    private fun failNearby(ticket: NearbyTicket, message: String): LaundryActionResult.Rejected {
        if (nearbyTicket === ticket) nearbyTicket = null
        val current = state.nearby
        val kept = current.loaded && current.rows.isNotEmpty()
        val base = message.ifBlank { "查询失败，请稍后重试。" }
        val issue = if (kept) "$base（显示上次结果）" else base
        update(state.copy(nearby = current.copy(loading = false, issue = issue)))
        return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, issue)
    }

    // ---------------------------------------------------------------- 收藏内部

    private enum class FavoritesStage { LIST, ITEMS }

    private class FavoritesTicket(val id: Long, val target: String? = null, val screen: LaundryScreen = LaundryScreen.FAVORITES) {
        var groups: Map<Pair<String, Int>, List<LaundryFavoriteQuery>> = emptyMap()
        fun schedule(all: List<LaundryFavoriteQuery>) {
            groups = all.groupBy { it.storeId to it.deviceTypeId }
            queries = groups.values.map { it.first() }
        }
        var stage: FavoritesStage = FavoritesStage.LIST
        var queries: List<LaundryFavoriteQuery> = emptyList()
        var index = 0
        var failures = 0
        var succeeded = 0
        var lastError = ""
        val statuses = LinkedHashMap<String, String>()
    }

    private inner class FavoriteListSink(private val id: Long) : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = onFavoritesListReply(id, reply)
    }

    private inner class FavoriteItemSink(private val id: Long, private val key: String) : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = onFavoriteItemReply(id, key, reply)
    }

    @Synchronized
    private fun onFavoritesListReply(id: Long, reply: LaundryReadReply) {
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
                val base = reply.message.ifBlank { "收藏暂时无法读取，请稍后重试。" }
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

    @Synchronized
    private fun onFavoriteItemReply(id: Long, key: String, reply: LaundryReadReply) {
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
                ticket.groups.getValue(query.storeId to query.deviceTypeId).forEach { ticket.statuses[it.key] = "查询失败" }
                ticket.index++
                publishFavoriteStatuses(ticket)
                pumpFavorites(ticket)
            }
            is LaundryReadReply.Ok -> {
                ticket.groups.getValue(query.storeId to query.deviceTypeId).forEach { item ->
                    ticket.statuses[item.key] = if (item.washer) laundryWasherFavoriteStatus(reply.data) else laundryStoreFavoriteStatus(reply.data)
                }
                ticket.succeeded++
                ticket.index++
                publishFavoriteStatuses(ticket)
                pumpFavorites(ticket)
            }
        }
    }

    private fun publishFavoriteStatuses(ticket: FavoritesTicket) {
        if (closed || favoritesTicket !== ticket || state.screen != ticket.screen) return
        update(state.copy(favorites = state.favorites.copy(statuses = ticket.statuses.toMap())))
    }

    private fun pumpFavorites(ticket: FavoritesTicket) {
        while (true) {
            if (closed || favoritesTicket !== ticket || state.screen != ticket.screen) return
            val query = ticket.queries.getOrNull(ticket.index)
            if (query == null) {
                finishFavorites(ticket)
                return
            }
            val started = try {
                reads.readStoreAvailability(query.storeId, query.deviceTypeId, query.name, FavoriteItemSink(ticket.id, query.key))
            } catch (_: Exception) { false }
            if (started) return
            ticket.failures++
            ticket.lastError = "读取请求没有发出，请稍后重试。"
            ticket.groups.getValue(query.storeId to query.deviceTypeId).forEach { ticket.statuses[it.key] = "查询失败" }
            ticket.index++
            publishFavoriteStatuses(ticket)
        }
    }

    private fun finishFavorites(ticket: FavoritesTicket) {
        if (favoritesTicket !== ticket) return
        favoritesTicket = null
        val current = state.favorites
        val issue = when {
            ticket.failures == 0 -> null
            ticket.succeeded == 0 -> ticket.lastError.ifBlank { "收藏状态暂时无法读取，请稍后重试。" }
            else -> "部分收藏状态未更新，可刷新重试。"
        }
        update(state.copy(favorites = current.copy(
            statuses = ticket.statuses.toMap(),
            loading = false,
            updatedAt = if (ticket.succeeded > 0) clock() else current.updatedAt,
            issue = issue,
        )))
    }

    private fun failFavorites(ticket: FavoritesTicket, message: String): LaundryActionResult.Rejected {
        if (favoritesTicket === ticket) favoritesTicket = null
        val base = message.ifBlank { "收藏暂时无法读取，请稍后重试。" }
        update(state.copy(favorites = state.favorites.copy(loading = false, issue = base)))
        return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, base)
    }

    // ---------------------------------------------------------------- 洗衣房内部

    private class StoreTicket(val id: Long, val ref: LaundryStoreRef, val origin: LaundryStoreOrigin)

    private inner class StoreSink(private val id: Long) : LaundryReadSink {
        override fun complete(reply: LaundryReadReply) = onStoreReply(id, reply)
    }

    private fun beginStore(ref: LaundryStoreRef, origin: LaundryStoreOrigin): LaundryActionResult {
        val ticket = StoreTicket(++serial, ref, origin)
        storeTicket = ticket
        update(state.copy(
            screen = LaundryScreen.STORE,
            store = LaundryStoreState(store = ref, origin = origin, loading = true),
            notice = null,
        ))
        val started = try {
            reads.readStoreAvailability(ref.id, ref.deviceTypeId ?: 0, ref.name, StoreSink(ticket.id))
        } catch (_: Exception) { false }
        if (!started && storeTicket === ticket) return failStore(ticket, "读取请求没有发出，请稍后重试。")
        return LaundryActionResult.Applied(state)
    }

    @Synchronized
    private fun onStoreReply(id: Long, reply: LaundryReadReply) {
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
                val base = reply.message.ifBlank { "查询失败，请稍后重试。" }
                val issue = if (store.display != null) "$base（显示上次结果）" else base
                update(state.copy(store = store.copy(loading = false, issue = issue)))
                return
            }
            is LaundryReadReply.Ok -> {
                if (storeTicket === ticket) storeTicket = null
                val store = state.store ?: return
                val now = clock()
                val models = laundryDeviceModels(reply.data)
                if (models == null) {
                    val base = "U净没有返回这间洗衣房的设备状态，请刷新重试。"
                    val issue = if (store.display != null) "$base（显示上次结果）" else base
                    update(state.copy(store = store.copy(loading = false, issue = issue)))
                    return
                }
                val display = laundryStoreDisplay(store.store.name, models, now, zone)
                val issue = if (models.isEmpty()) "U净暂未返回可显示的洗衣机状态。" else null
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

    private fun failStore(ticket: StoreTicket, message: String): LaundryActionResult.Rejected {
        if (storeTicket === ticket) storeTicket = null
        val store = state.store ?: return reject(LaundryRejection.NotAvailable, "当前没有打开的洗衣房。")
        val base = message.ifBlank { "查询失败，请稍后重试。" }
        val issue = if (store.display != null) "$base（显示上次结果）" else base
        update(state.copy(store = store.copy(loading = false, issue = issue)))
        return LaundryActionResult.Rejected(state, LaundryRejection.HostFailed, issue)
    }

    // ---------------------------------------------------------------- 内部工具

    private fun update(next: LaundrySliceState) {
        if (next == state) return
        state = next
        onState(next)
    }

    private fun reject(reason: LaundryRejection, message: String? = null): LaundryActionResult.Rejected =
        LaundryActionResult.Rejected(state, reason, message)
}
