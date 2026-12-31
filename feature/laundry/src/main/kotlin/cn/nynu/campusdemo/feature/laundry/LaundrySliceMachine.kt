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
class LaundrySliceMachine(
    private val host: LaundryHostPort,
    internal val reads: LaundryReadGateway,
    internal val clock: () -> Long = System::currentTimeMillis,
    internal val zone: ZoneId = LaundryServiceWindow.zone,
    private val onState: (LaundrySliceState) -> Unit = {},
) {
    @Volatile
    var state: LaundrySliceState = LaundrySliceState()
        private set

    internal var closed = false
    private var started = false
    internal var serial = 0L

    internal var nearbyTicket: NearbyTicket? = null
    internal var favoritesTicket: FavoritesTicket? = null
    internal var storeTicket: StoreTicket? = null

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
    fun openNearbyStore(storeId: String): LaundryActionResult = openNearbyStoreLocked(storeId)

    // ---------------------------------------------------------------- 收藏（只读 + 真实状态刷新）

    /**
     * 进入收藏：从宿主只读加载收藏项（旧页 localStorage 或宿主存储），随后对每个可查项发起真实
     * `storeAvailability` 刷新；返回前不展示任何推测状态。空收藏/无可用查询不产生请求。
     */
    @Synchronized
    fun openFavorites(target: String? = null): LaundryActionResult = openFavoritesLocked(target)

    /** 首页的内嵌收藏只复用收藏/洗衣房的既有读取，不切页、不扫码、不创建订单。 */
    @Synchronized
    fun refreshHomeFavorites(): LaundryActionResult = refreshHomeFavoritesLocked()

    /** 收藏页刷新：重新查询真实状态（空收藏时重读收藏列表）；在途时拒绝重复点击。 */
    @Synchronized
    fun refreshFavorites(): LaundryActionResult = refreshFavoritesLocked()

    /**
     * 打开收藏项：店铺收藏进入原生洗衣房只读页（真实 `storeAvailability`）；洗衣机收藏委托旧页设备详情。
     * 收藏刷新在途时拒绝（与旧页一致，避免点到状态不一致的项）。
     */
    @Synchronized
    fun openFavorite(key: String): LaundryActionResult = openFavoriteLocked(key)

    // ---------------------------------------------------------------- 洗衣房只读页

    /** 刷新当前洗衣房设备状态（真实 `storeAvailability`）；在途时拒绝重复点击。 */
    @Synchronized
    fun refreshStore(): LaundryActionResult = refreshStoreLocked()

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
            val reason = "有进行中的 U净订单，请使用原 U净页面继续处理。"
            if (previous is LaundryGate.Ready) {
                // 已有页面（收藏/附近/洗衣房/首页）及列表上下文保留在状态里，仅门禁切到待处理订单；
                // 订单结束或清掉本地订单后再次 refreshSession 可回到原页面，不把用户丢回首页。
                clearReads()
                update(state.copy(gate = LaundryGate.Unavailable(reason, LaundryLegacyTarget.PendingOrder), notice = null))
                return LaundryActionResult.Applied(state)
            }
            return stopUnavailable(reason, LaundryLegacyTarget.PendingOrder)
        }
        if (serviceClosedNow()) {
            return stopUnavailable(LaundryServiceWindow.CLOSED_REASON, null)
        }
        val ready = LaundryGate.Ready(laundryPhoneMask(session.phone), session.checkoutEnabled)
        val restoringPendingOrder = previous is LaundryGate.Unavailable &&
            previous.legacy == LaundryLegacyTarget.PendingOrder
        if (previous is LaundryGate.Ready || restoringPendingOrder) {
            update(state.copy(gate = ready, notice = null))
        } else {
            clearReads()
            update(LaundrySliceState(gate = ready))
        }
        return LaundryActionResult.Applied(state)
    }

    internal fun signedOutExpired() {
        clearReads()
        update(LaundrySliceState(
            gate = LaundryGate.SignedOut(),
            notice = "登录已过期，请重新登录。",
        ))
    }

    internal fun stopUnavailable(reason: String, legacy: LaundryLegacyTarget?): LaundryActionResult {
        clearReads()
        val text = reason.ifBlank { "U净当前暂不可用，请稍后再试。" }
        update(LaundrySliceState(gate = LaundryGate.Unavailable(text, legacy)))
        return LaundryActionResult.Applied(state)
    }

    internal fun serviceClosedNow(): Boolean = LaundryServiceWindow.closedAt(clock(), zone)

    internal fun closedNow(): LaundryActionResult {
        clearReads()
        update(LaundrySliceState(gate = LaundryGate.Unavailable(LaundryServiceWindow.CLOSED_REASON)))
        return LaundryActionResult.Rejected(state, LaundryRejection.NotAvailable, LaundryServiceWindow.CLOSED_REASON)
    }

    private fun clearReads() {
        nearbyTicket = null
        favoritesTicket = null
        storeTicket = null
    }

    // ---------------------------------------------------------------- 内部工具

    internal fun update(next: LaundrySliceState) {
        if (next == state) return
        state = next
        onState(next)
    }

    internal fun reject(reason: LaundryRejection, message: String? = null): LaundryActionResult.Rejected =
        LaundryActionResult.Rejected(state, reason, message)
}
