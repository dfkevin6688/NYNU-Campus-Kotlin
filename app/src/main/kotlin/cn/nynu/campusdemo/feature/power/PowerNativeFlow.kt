package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.DormArea
import cn.nynu.campusdemo.DormBuilding
import cn.nynu.campusdemo.DormFloor
import cn.nynu.campusdemo.NativeDormBinding
import cn.nynu.campusdemo.dormBinding
import cn.nynu.campusdemo.powerSettling

/**
 * 电费原生页状态机（纯 Kotlin，无线程调度、无 Android / Compose / 网络依赖）。
 *
 * 所有动作同步执行并加锁；`state` 可跨线程读取，`publish` 在状态变化时同步回调（宿主应在主线程收集，
 * `PowerOfficialReadHost` 的官方回调已在主线程）。端口回调可以同步或迟到；旧票据、旧代次、已取消的
 * 选择器读取、超时后的回包都不会改写状态、账本或绑定。
 *
 * 关键约束：
 *  - 同一时刻至多一个官方读在途（授权 / 刷新 / 房间目录共享一个官方通道）；重复点击返回 `Busy`，不重复发请求。
 *  - `start()` 只用本地绑定/缓存做展示，授权必须等官方 `areas` 回包；本地缓存永远不产生 `Authorized`。
 *  - 选房 = 偏好/查目录，不是占用/授权；确认只在当前 `Rooms` 步骤且房间仍在列表内有效，保存失败保留选择器。
 *  - `reset()` 递增代次并清空全部状态；`closeSelection()`/`selectionBack()` 取消在途房间读取；`expire()` 由宿主
 *    看门狗调用，超时后迟到回包被忽略。
 *
 * 宿主接线见 `PowerNativePage.kt` 文件头；官方读由 [PowerAuthorizedGateway] 注入（生产用 `PowerOfficialReadHost`）。
 */
internal fun interface PowerLedgerDispatch {
    fun record(work: () -> cn.nynu.campusdemo.MeterCache.Snapshot?, done: (cn.nynu.campusdemo.MeterCache.Snapshot?) -> Unit)
}

internal class PowerNativeFlow(
    directory: PowerDormDirectoryPort?,
    private val gateway: PowerAuthorizedGateway,
    private val bindings: PowerBindingStore,
    private val readings: PowerReadingStore,
    private val ledgerDispatch: PowerLedgerDispatch = PowerLedgerDispatch { work, done -> done(work()) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val publish: (PowerNativeState) -> Unit = {},
    /** Persistent timestamp of the last automatic entry refresh; null keeps legacy/test behaviour. */
    private val entryRefreshLast: (() -> Long)? = null,
    private val entryRefreshMark: ((Long) -> Boolean)? = null,
    private val entryRefreshSuccessfulAt: (() -> Long)? = null,
    /** Recorded only when an automatic entry read has been verified and saved to its meter ledger. */
    private val entryRefreshSuccess: ((Long) -> Unit)? = null,
) {
    @Volatile
    var state: PowerNativeState = PowerNativeState()
        private set

    private val bundledDirectory = directory
    private var directory = bundledDirectory

    private sealed interface Pending {
        val ticket: PowerTicket

        data class Authorize(
            override val ticket: PowerTicket,
            val entryRefresh: Boolean,
            val refreshAfterAuthorized: Boolean = false,
        ) : Pending

        data class Refresh(
            override val ticket: PowerTicket, val binding: NativeDormBinding, val entryRefresh: Boolean,
        ) : Pending

        data class RoomsRead(
            override val ticket: PowerTicket,
            val building: DormBuilding,
            val floor: DormFloor?,
            val origin: PowerFloorOrigin,
            val back: PowerSelectionStep,
        ) : Pending
    }

    private var pending: Pending? = null
    @Volatile private var generation = 0L
    private var serial = 0L
    private var bindingLoaded = false
    private var confirming = false
    /** True from entry until the first authorize attempt is answered/times out/refused. */
    private var entryRestoring = false

    // ---------------------------------------------------------------- 生命周期 / 授权

    /**
     * 页面打开时调用：先加载本地绑定与缓存读数展示。已有绑定时优先用官方读数验证当前会话
     * 并刷新该房间；没有绑定时才先读取官方 areas。
     * 幂等：已授权/已在确认/已失败时再次调用不会重复发请求；重新检查请用 [checkAuthorization]。
     */
    @Synchronized
    fun start(entryRefresh: Boolean = false): PowerActionResult {
        val entryPending = entryRefresh && state.authorization === PowerAuthorization.Unknown && pending == null
        if (entryPending) {
            // Keep the entry quiet from the very first frame: the page may already be composed with
            // `entryRefreshPending = true` before this call, and the cached binding load must not
            // briefly expose the "尚未确认电费官方授权" placeholder.
            entryRestoring = true
            update(state.copy(entryRefreshPending = true))
        }
        if (!bindingLoaded) {
            bindingLoaded = true
            val binding = runCatching { bindings.load() }.getOrNull()
            val snapshot = binding?.let { runCatching { readings.snapshot(it) }.getOrNull() }
            update(
                state.copy(
                    binding = binding,
                    roomLabel = binding?.displayLabel()?.ifEmpty { null },
                    ledger = snapshot?.ledger?.takeIf { it.last != null || it.points.isNotEmpty() },
                ),
            )
        }
        if (state.authorization !== PowerAuthorization.Unknown || pending != null) {
            if (entryRestoring) {
                entryRestoring = false
                update(state)
            }
            return PowerActionResult.OK
        }
        // The quiet page-entry path must not even perform the preliminary official authorization
        // read during the settlement window. A user-triggered retry remains an explicit action.
        if (entryRefresh && powerSettling(clock())) {
            entryRestoring = false
            update(state)
            return PowerActionResult.OK
        }
        val due = entryRefresh && (state.binding == null || entryRefreshDue())
        if (state.authorization === PowerAuthorization.Checking || pending != null) {
            entryRestoring = false
            update(state)
            return PowerActionResult.OK
        }
        if (entryRefresh && !due) {
            // A successful manual or automatic reading already satisfies today. Avoid another
            // automatic balance request while keeping an explicit manual refresh.
            entryRestoring = false
            update(state)
            return PowerActionResult.OK
        }
        if (entryRefresh && state.binding != null) {
            // The selected room is already known. Its verified official reading is enough to
            // reuse the current session, so avoid a separate areas authorization round-trip.
            entryRestoring = false
            return refreshLocked(entryRefresh = true)
        }
        return checkAuthorizationLocked(entryRefresh = due)
    }

    /** Auto entry refresh is due only when the cached reading and the last auto attempt are both
     *  older than 30 minutes (a failed attempt also suppresses retries for the next 30 minutes). */
    private fun entryRefreshDue(): Boolean {
        val last = entryRefreshLast ?: return true
        return PowerRefreshPolicy.entryRefreshDue(
            lastAttemptMark = last(),
            lastReadingAt = state.ledger?.last?.at ?: 0L,
            now = clock(),
            lastAutomaticSuccess = entryRefreshSuccessfulAt?.invoke() ?: 0L,
        )
    }

    /** 重新向官方确认授权（登录失败后重试、从官方登录页返回）。进行中/选择器打开时拒绝。 */
    @Synchronized
    fun checkAuthorization(): PowerActionResult = checkAuthorizationLocked()

    private fun checkAuthorizationLocked(
        entryRefresh: Boolean = false, refreshAfterAuthorized: Boolean = false,
    ): PowerActionResult {
        if (pending != null || state.readingBusy) return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        if (state.selection != null) {
            return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.SELECTION_BUSY)
        }
        val ticket = nextTicket()
        val operation = Pending.Authorize(ticket, entryRefresh, refreshAfterAuthorized)
        pending = operation
        update(state.copy(authorization = PowerAuthorization.Checking, issue = null))
        val started = attempt { gateway.read(ticket, PowerReadRequest.areas()) { reply -> onReply(ticket, reply) } }
        if (!started && pending === operation) {
            entryRestoring = false
            pending = null
            update(state.copy(authorization = PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_UNAVAILABLE)))
        }
        return PowerActionResult.OK
    }

    // ---------------------------------------------------------------- 刷新

    /** 刷新当前房间读数；手动刷新需要官方授权 + 已绑定房间。重复点击不重复发请求。 */
    @Synchronized
    fun refresh(): PowerActionResult {
        if (state.authorization.authorized) return refreshLocked()
        if (state.binding == null) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (state.authorization is PowerAuthorization.LoginRequired) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        return checkAuthorizationLocked(refreshAfterAuthorized = true)
    }

    private fun refreshLocked(entryRefresh: Boolean = false): PowerActionResult {
        val current = state
        // Only the quiet page-entry path may use a bound-room read to verify the session. Manual
        // refreshes remain behind the explicit authorization gate in refresh().
        if (!current.authorization.authorized && !entryRefresh) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy || current.selection != null) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        val binding = current.binding
            ?: return PowerActionResult.rejected(PowerRejection.NoRoom, PowerNativeCopy.NO_ROOM)
        if (powerSettling(clock())) {
            if (!entryRefresh) update(current.copy(issue = PowerNativeCopy.SETTLING))
            return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.SETTLING)
        }
        val request = PowerReadRequest.reading(binding)
        if (request == null) {
            if (!entryRefresh) update(current.copy(issue = PowerNativeCopy.ROOM_MISSING))
            return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.ROOM_MISSING)
        }
        val ticket = nextTicket()
        val operation = Pending.Refresh(ticket, binding, entryRefresh)
        pending = operation
        update(current.copy(readingBusy = true, issue = null))
        if (entryRefresh && entryRefreshMark != null && entryRefreshMark.invoke(clock()) != true) {
            pending = null
            update(state.copy(readingBusy = false, issue = refreshIssue(operation, "upstream")))
            return PowerActionResult.OK
        }
        val started = attempt { gateway.read(ticket, request) { reply -> onReply(ticket, reply) } }
        if (!started && pending === operation) {
            pending = null
            update(state.copy(readingBusy = false, issue = refreshIssue(operation, "upstream")))
        }
        return PowerActionResult.OK
    }

    // ---------------------------------------------------------------- 选房

    /** 打开原生选房（从校区开始）；未授权拒绝；已打开时幂等保持当前步骤。 */
    @Synchronized
    fun openSelection(): PowerActionResult {
        val current = state
        if (current.selection != null) return PowerActionResult.OK
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        update(current.copy(selection = PowerSelectionState(step = PowerSelectionStep.Areas), issue = null))
        return PowerActionResult.OK
    }

    /** 选择校区 → 楼栋。 */
    @Synchronized
    fun selectArea(areaId: String): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        selection.step as? PowerSelectionStep.Areas
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.AREA_NOT_SELECTED)
        val area = areas().firstOrNull { it.id == areaId }
            ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
        update(current.copy(selection = selection.copy(step = PowerSelectionStep.Buildings(area), issue = null)))
        return PowerActionResult.OK
    }

    /**
     * 选择楼栋：
     *  - 有内置房间 → 直接按内置楼层/房间展示；
     *  - 有内置楼层 → 展示楼层，选层后读官方 `rooms` 并只保留该层；
     *  - 两者都没有（19 栋）→ 立即走官方 `rooms` 整栋读，回包本地分层；不回退旧页 `pick`。
     */
    @Synchronized
    fun selectBuilding(buildingId: String): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        val step = selection.step as? PowerSelectionStep.Buildings
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.BUILDING_NOT_SELECTED)
        val building = buildings(step.area).firstOrNull { it.id == buildingId }
            ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
        val bundled = runCatching { directory?.bundledGroups(building) }.getOrNull()?.takeIf { it.isNotEmpty() }
        if (bundled != null) {
            val floors = bundled.map { PowerFloorChoice(it.floor, it.rooms) }
            update(
                current.copy(
                    selection = selection.copy(
                        step = PowerSelectionStep.Floors(building, floors, PowerFloorOrigin.Bundled),
                        issue = null,
                    ),
                ),
            )
            return PowerActionResult.OK
        }
        val static = runCatching { directory?.staticFloors(building) }.getOrNull()?.takeIf { it.isNotEmpty() }
        if (static != null) {
            val floors = static.map { PowerFloorChoice(it, emptyList()) }
            update(
                current.copy(
                    selection = selection.copy(
                        step = PowerSelectionStep.Floors(building, floors, PowerFloorOrigin.Static),
                        issue = null,
                    ),
                ),
            )
            return PowerActionResult.OK
        }
        return startRoomsReadLocked(
            building = building,
            floor = null,
            origin = PowerFloorOrigin.Official,
            back = PowerSelectionStep.Buildings(step.area),
        )
    }

    /** 选择楼层：内置/已读楼层直接进入房间；仅内置楼层的楼栋选层后读官方 `rooms`。 */
    @Synchronized
    fun selectFloor(floor: DormFloor): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        val step = selection.step as? PowerSelectionStep.Floors
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.FLOOR_NOT_SELECTED)
        val choice = step.floors.firstOrNull { it.floor == floor }
            ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
        if (step.origin == PowerFloorOrigin.Static) {
            return startRoomsReadLocked(step.building, choice.floor, PowerFloorOrigin.Static, back = step)
        }
        if (choice.rooms.isEmpty()) {
            return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
        }
        update(
            current.copy(
                selection = selection.copy(
                    step = PowerSelectionStep.Rooms(
                        building = step.building,
                        floor = choice.floor,
                        rooms = choice.rooms,
                        origin = step.origin,
                        floors = step.floors,
                    ),
                    issue = null,
                ),
            ),
        )
        return PowerActionResult.OK
    }

    /** 房间目录读取失败后重试：同一楼栋/楼层重新发起官方 `rooms` 读（新票据）。 */
    @Synchronized
    fun retryRoomsRead(): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        val step = selection.step as? PowerSelectionStep.RoomReadFailed
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_ROOM_RETRY)
        return startRoomsReadLocked(step.building, step.floor, step.origin, step.back)
    }

    private fun startRoomsReadLocked(
        building: DormBuilding,
        floor: DormFloor?,
        origin: PowerFloorOrigin,
        back: PowerSelectionStep,
    ): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        val request = PowerReadRequest.rooms(building)
        if (request == null) {
            val failed = PowerSelectionStep.RoomReadFailed(
                building, floor, origin, back, PowerNativeCopy.roomsFailure("upstream", floor != null),
            )
            update(current.copy(selection = selection.copy(step = failed, issue = null)))
            return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.ROOM_INVALID)
        }
        val ticket = nextTicket()
        val operation = Pending.RoomsRead(ticket, building, floor, origin, back)
        pending = operation
        update(
            current.copy(
                selection = selection.copy(
                    step = PowerSelectionStep.LoadingRooms(building, floor, origin, back),
                    issue = null,
                ),
            ),
        )
        val started = attempt { gateway.read(ticket, request) { reply -> onReply(ticket, reply) } }
        if (!started && pending === operation) {
            pending = null
            val failed = PowerSelectionStep.RoomReadFailed(building, floor, origin, back, PowerNativeCopy.ROOMS_REFUSED)
            update(state.copy(selection = state.selection?.copy(step = failed, issue = null)))
        }
        return PowerActionResult.OK
    }

    /**
     * 一次性确认选房：仅当前 `Rooms` 步骤、房间仍在列表、官方已授权且无在途读时有效。
     * 保存偏好成功后才采用新绑定、关闭选择器并自动发起一次授权刷新；重复/迟到/旧楼层确认不会重复保存或发请求。
     */
    @Synchronized
    fun chooseRoom(roomId: String): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NoSelection, PowerNativeCopy.NO_SELECTION)
        if (!current.authorization.authorized) {
            return PowerActionResult.rejected(PowerRejection.NotAuthorized, PowerNativeCopy.NOT_AUTHORIZED)
        }
        if (confirming || pending != null || current.readingBusy) {
            return PowerActionResult.rejected(PowerRejection.Busy, PowerNativeCopy.BUSY)
        }
        val step = selection.step as? PowerSelectionStep.Rooms
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.ROOMS_NOT_SELECTED)
        val room = step.rooms.firstOrNull { it.id == roomId }
            ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.BAD_SELECTION)
        val binding = dormBinding(step.building, room, clock())
            ?: return PowerActionResult.rejected(PowerRejection.InvalidSelection, PowerNativeCopy.ROOM_INVALID)
        val atGeneration = generation
        confirming = true
        val saved = try {
            attempt { bindings.save(binding) }
        } finally {
            confirming = false
        }
        if (!saved) {
            val latest = state
            if (latest.selection != null) {
                update(latest.copy(selection = latest.selection.copy(issue = PowerNativeCopy.SAVE_FAILED)))
            }
            return PowerActionResult.rejected(PowerRejection.SaveFailed, PowerNativeCopy.SAVE_FAILED)
        }
        // 保存期间页面被 reset（账号/代次变化）时不采用旧选择；迟到状态不会复活旧页面。
        if (generation != atGeneration) {
            return PowerActionResult.rejected(PowerRejection.NotAvailable, "页面状态已变化，请重新选择")
        }
        bindingLoaded = true
        val snapshot = runCatching { readings.snapshot(binding) }.getOrNull()
        val latest = state
        update(
            latest.copy(
                binding = binding,
                roomLabel = binding.displayLabel().ifEmpty { null },
                ledger = snapshot?.ledger?.takeIf { it.last != null || it.points.isNotEmpty() },
                selection = null,
                issue = null,
            ),
        )
        refreshLocked()
        return PowerActionResult.OK
    }

    /** 关闭选房；若在途房间读取则取消它，迟到回包被忽略。 */
    @Synchronized
    fun closeSelection(): PowerActionResult {
        val current = state
        if (current.selection == null) {
            return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_SELECTION)
        }
        if (pending is Pending.RoomsRead) cancelPending()
        update(current.copy(selection = null))
        return PowerActionResult.OK
    }

    /** 选房内「上一步」：Areas 关闭选择器；LoadingRooms 取消读取并回上一步；RoomReadFailed 回上一步。 */
    @Synchronized
    fun selectionBack(): PowerActionResult {
        val current = state
        val selection = current.selection
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.NO_SELECTION)
        when (val step = selection.step) {
            PowerSelectionStep.Areas -> update(current.copy(selection = null))
            is PowerSelectionStep.Buildings -> update(
                current.copy(selection = selection.copy(step = PowerSelectionStep.Areas, issue = null)),
            )
            is PowerSelectionStep.Floors -> update(
                current.copy(selection = selection.copy(step = PowerSelectionStep.Buildings(step.building.area), issue = null)),
            )
            is PowerSelectionStep.Rooms -> update(
                current.copy(
                    selection = selection.copy(
                        step = PowerSelectionStep.Floors(step.building, step.floors, step.origin),
                        issue = null,
                    ),
                ),
            )
            is PowerSelectionStep.LoadingRooms -> {
                if (pending is Pending.RoomsRead) cancelPending()
                update(current.copy(selection = selection.copy(step = step.back, issue = null)))
            }
            is PowerSelectionStep.RoomReadFailed -> update(
                current.copy(selection = selection.copy(step = step.back, issue = null)),
            )
        }
        return PowerActionResult.OK
    }

    // ---------------------------------------------------------------- 详情 / 返回 / 重置

    /** 打开用量详情；离线缓存或官方已授权均可，选房打开时不允许。 */
    @Synchronized
    fun openDetails(): PowerActionResult {
        val current = state
        if (current.selection != null) {
            return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.SELECTION_BUSY)
        }
        if (!current.historyReady) {
            return PowerActionResult.rejected(PowerRejection.NotAvailable, PowerNativeCopy.DETAIL_UNAVAILABLE)
        }
        if (current.details) return PowerActionResult.OK
        update(current.copy(details = true))
        return PowerActionResult.OK
    }

    @Synchronized
    fun closeDetails(): PowerActionResult {
        if (!state.details) return PowerActionResult.OK
        update(state.copy(details = false))
        return PowerActionResult.OK
    }

    /** 原生返回：先关选房/回上一步，再关详情；都未消费时返回 false 交给宿主结束页面。 */
    @Synchronized
    fun back(): Boolean {
        val current = state
        if (current.selection != null) {
            selectionBack()
            return true
        }
        if (current.details) {
            update(current.copy(details = false))
            return true
        }
        return false
    }

    /**
     * 宿主看门狗/超时调用：只结束匹配的当前票据。超时后迟到的官方回包被忽略。
     * 授权超时 → Unavailable；刷新超时 → 保留上次读数；房间目录超时 → 可重试失败步骤。
     */
    @Synchronized
    fun expire(ticketId: String): PowerActionResult {
        val operation = pending?.takeIf { it.ticket.id == ticketId }
            ?: return PowerActionResult.rejected(PowerRejection.NotAvailable, "请求已结束")
        if (operation is Pending.Authorize || (operation is Pending.Refresh && operation.entryRefresh)) {
            entryRestoring = false
        }
        cancelPending()
        when (operation) {
            is Pending.Authorize -> update(
                state.copy(authorization = PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_TIMEOUT)),
            )
            is Pending.Refresh -> update(
                state.copy(
                    readingBusy = false,
                    issue = refreshIssue(operation, "upstream"),
                ),
            )
            is Pending.RoomsRead -> {
                val selection = state.selection
                if (selection == null) {
                    update(state)
                } else {
                    val failed = PowerSelectionStep.RoomReadFailed(
                        operation.building, operation.floor, operation.origin, operation.back,
                        PowerNativeCopy.ROOMS_TIMEOUT,
                    )
                    update(state.copy(selection = selection.copy(step = failed, issue = null)))
                }
            }
        }
        return PowerActionResult.OK
    }

    /**
     * 页面销毁/账号或会话代次变化时调用：递增代次、丢弃在途票据、清空授权/绑定展示/账本/选择器/详情。
     * 旧代次的迟到回包不会写入；之后再调用 [start] 会重新加载本地绑定并复用可用官方会话。
     */
    @Synchronized
    fun reset() {
        entryRestoring = false
        cancelPending()
        generation++
        serial = 0
        bindingLoaded = false
        confirming = false
        directory = bundledDirectory
        update(PowerNativeState())
    }

    // ---------------------------------------------------------------- 宿主回调

    @Synchronized
    private fun onReply(ticket: PowerTicket, reply: PowerReadReply) {
        val operation = pending?.takeIf { it.ticket == ticket && ticket.generation == generation } ?: return
        if (operation is Pending.Authorize || (operation is Pending.Refresh && operation.entryRefresh)) {
            entryRestoring = false
        }
        pending = null
        when (operation) {
            is Pending.Authorize -> {
                var authorization = PowerOfficialReply.authorize(reply)
                if (bundledDirectory == null) {
                    directory = if (authorization.authorized) PowerOfficialAreas.directory(reply.data) else null
                    if (authorization.authorized && directory == null) {
                        authorization = PowerAuthorization.Unavailable(PowerNativeCopy.DIRECTORY_UNAVAILABLE)
                    }
                }
                update(state.copy(authorization = authorization))
                if (operation.entryRefresh && authorization.authorized && state.binding != null) {
                    refreshLocked(entryRefresh = true)
                } else if (operation.refreshAfterAuthorized && authorization.authorized && state.binding != null) {
                    refreshLocked()
                }
            }
            is Pending.Refresh -> completeRefresh(operation, reply)
            is Pending.RoomsRead -> completeRoomsRead(operation, reply)
        }
    }

    private fun completeRefresh(operation: Pending.Refresh, reply: PowerReadReply) {
        if (state.binding?.raw != operation.binding.raw) {
            update(state.copy(readingBusy = false))
            return
        }
        when (val outcome = PowerOfficialReply.read(PowerReadKind.Read, reply)) {
            is PowerReadOutcome.Accepted -> {
                // Official callbacks arrive on main. Persist off main without holding the flow
                // monitor. readingBusy serializes new reads until the main-thread receipt.
                update(state.copy(authorization = PowerAuthorization.Authorized))
                ledgerDispatch.record({
                    if (operation.ticket.generation != generation) null
                    else runCatching { readings.record(operation.binding, outcome.data) }.getOrNull()
                }) { saved ->
                    synchronized(this) {
                        if (operation.ticket.generation == generation && state.binding?.raw == operation.binding.raw) {
                            if (saved != null) {
                                val readingAt = saved.ledger.last?.at ?: clock()
                                if (operation.entryRefresh) entryRefreshSuccess?.invoke(readingAt)
                                update(state.copy(readingBusy = false, ledger = saved.ledger, issue = null))
                            }
                            else update(state.copy(readingBusy = false, issue = refreshIssue(operation, "upstream")))
                        }
                    }
                }
            }
            is PowerReadOutcome.Failed -> {
                if (outcome.authRequired) {
                    update(
                        state.copy(
                            readingBusy = false,
                            authorization = PowerAuthorization.LoginRequired(outcome.message),
                            issue = null,
                        ),
                    )
                } else {
                    update(
                        state.copy(
                            readingBusy = false,
                            issue = refreshIssue(operation, outcome.code),
                        ),
                    )
                }
            }
        }
    }

    private fun completeRoomsRead(operation: Pending.RoomsRead, reply: PowerReadReply) {
        val selection = state.selection
        if (selection == null) {
            update(state)
            return
        }
        when (val outcome = PowerOfficialReply.read(PowerReadKind.Rooms, reply)) {
            is PowerReadOutcome.Accepted -> {
                val next: PowerSelectionStep? = if (operation.floor != null) {
                    val group = PowerOfficialRooms.fromFloor(operation.building, operation.floor, outcome.data)
                    if (group == null) null else {
                        val floors = (operation.back as? PowerSelectionStep.Floors)?.floors.orEmpty()
                        PowerSelectionStep.Rooms(
                            building = operation.building,
                            floor = operation.floor,
                            rooms = group.rooms,
                            origin = operation.origin,
                            floors = floors,
                        )
                    }
                } else {
                    PowerOfficialRooms.fromBuilding(operation.building, outcome.data)?.let { floors ->
                        PowerSelectionStep.Floors(operation.building, floors, PowerFloorOrigin.Official)
                    }
                }
                if (next != null) {
                    update(state.copy(selection = selection.copy(step = next, issue = null)))
                } else {
                    val failed = PowerSelectionStep.RoomReadFailed(
                        operation.building, operation.floor, operation.origin, operation.back,
                        PowerNativeCopy.roomsFailure("upstream", operation.floor != null),
                    )
                    update(state.copy(selection = selection.copy(step = failed, issue = null)))
                }
            }
            is PowerReadOutcome.Failed -> {
                if (outcome.authRequired) {
                    update(
                        state.copy(
                            selection = null,
                            authorization = PowerAuthorization.LoginRequired(outcome.message),
                        ),
                    )
                } else {
                    val failed = PowerSelectionStep.RoomReadFailed(
                        operation.building, operation.floor, operation.origin, operation.back,
                        PowerNativeCopy.roomsFailure(outcome.code, operation.floor != null),
                    )
                    update(state.copy(selection = selection.copy(step = failed, issue = null)))
                }
            }
        }
    }

    // ---------------------------------------------------------------- 内部

    @Synchronized
    fun areas(): List<DormArea> = directory?.areas.orEmpty()

    @Synchronized
    fun buildings(area: DormArea): List<DormBuilding> = directory?.buildings(area).orEmpty()

    private fun cancelPending() {
        val operation = pending ?: return
        pending = null
        runCatching { gateway.cancel(operation.ticket) }
    }

    private fun nextTicket(): PowerTicket {
        val ticketGeneration = generation
        return PowerTicket(id = "native-power-$ticketGeneration-${++serial}", generation = ticketGeneration)
    }

    private fun refreshIssue(operation: Pending.Refresh, code: String): String? =
        PowerRefreshPolicy.refreshIssue(operation.entryRefresh, state.ledger?.last != null, code)

    private fun update(next: PowerNativeState) {
        val quiet = entryRestoring || when (val op = pending) {
            is Pending.Authorize -> op.entryRefresh
            is Pending.Refresh -> op.entryRefresh
            else -> false
        }
        val visible = next.copy(entryRefreshPending = quiet)
        state = visible
        publish(visible)
    }

    private inline fun attempt(work: () -> Boolean): Boolean = try {
        work()
    } catch (_: Exception) {
        false
    }
}
