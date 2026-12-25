package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.DormArea
import cn.nynu.campusdemo.DormBuilding
import cn.nynu.campusdemo.DormFloor
import cn.nynu.campusdemo.DormGroup
import cn.nynu.campusdemo.DormMeter
import cn.nynu.campusdemo.DormRoom
import cn.nynu.campusdemo.MeterCache
import cn.nynu.campusdemo.NativeDormBinding
import cn.nynu.campusdemo.PowerLedger
import cn.nynu.campusdemo.PowerReadContract
import org.json.JSONObject

/**
 * 电费原生页（选房 / 授权读 / 刷新就绪）的状态、端口与文案。纯 Kotlin，无 Android / Compose 依赖。
 *
 * ## 职责边界
 *  - 本模块：官方授权就绪态、刷新/重试/错误/加载、选房步骤（校区→楼栋→楼层→房间→确认）、
 *    19 栋无内置楼层楼栋的原生官方房间目录读取与本地分层、绑定保存与一次性确认、迟到回包/取消/重置/代次、
 *    账本展示复用现有 [PowerLedger]/[MeterCache.Snapshot]、参数与回包复用 `PowerReadContract`。
 *  - 宿主必须保留的官方边界（本模块不替代、不本地推断）：
 *    1) 官方工作区 `dk.nynu.edu.cn`、学校统一认证/续登、`power-reader.js`：由宿主用现有 `AccountSync("power")`
 *       实现 [PowerAuthorizedGateway]（`PowerOfficialReadHost` 已给出适配）；只有官方回包可产生授权/读数。
 *    2) 选房授权边界：房间目录来自官方 `rooms` 读或资产目录，选房只保存查询偏好，不代表占用或授权。
 *    3) 绑定与账本持久化：宿主用现有 `NativeDormPreference`/`MeterCache` + 账号/退出代次门禁实现
 *       [PowerBindingStore]/[PowerReadingStore]；本模块只调用端口，不直接写 SharedPreferences。
 *    4) 官方授权失败（登录/续登失败）时由页面引导到现有官方登录流程（`onOpenOfficialLogin` 由宿主接线），
 *       本模块不得把本地缓存/余额/偏好当作授权成功。
 *
 * ## 授权/就绪模型
 *  - 页面打开调用 `start()`：先读本地绑定/缓存用于展示（不置授权）；已绑定房间直接向官方读取，
 *    无绑定或需要在线房间目录时才读取官方 `areas`。只有合法官方读数或 `areas` 回包可确认会话。
 *  - 选房、手动刷新与官方房间目录读取要求 [PowerAuthorization.Authorized]；仅进页自动刷新可用已绑定
 *    房间的官方读数直接验证当前会话。任何读回 `login_required`
 *    或官方要求重新登录都会降级为 [PowerAuthorization.LoginRequired] 并保留已有展示，动作禁用。
 *  - 22:40–02:30 官方结算时段仍由 `powerSettling` 暂停刷新（房间目录读取不受影响）。
 *
 * 详细宿主接线见 `PowerNativePage.kt` 文件头。
 */

/** 官方会话/就绪态；手动刷新、选房与房间目录读取要求 [Authorized]。 */
internal sealed interface PowerAuthorization {
    /** 尚未向官方确认；动作禁用。 */
    data object Unknown : PowerAuthorization

    /** 正在向官方确认（`areas` 授权读在途）；动作禁用。 */
    data object Checking : PowerAuthorization

    /** 官方 areas 或绑定房间读数成功；手动刷新、选房和目录读取可用。 */
    data object Authorized : PowerAuthorization

    /** 官方明确要求重新登录/续登失败；动作禁用，引导现有官方流程。 */
    data class LoginRequired(val message: String) : PowerAuthorization

    /** 官方授权读失败/不可用；动作禁用，可重试。 */
    data class Unavailable(val message: String) : PowerAuthorization
}

internal val PowerAuthorization.authorized: Boolean
    get() = this === PowerAuthorization.Authorized

/** 复用 `PowerReadContract` 的三种既有模式；不新增模式。 */
internal enum class PowerReadKind(val wire: String) {
    Areas("areas"),
    Rooms("rooms"),
    Read("read"),
}

/** 一次官方读的参数；由已校验的目录/绑定构造，`params()` 再交给 `PowerReadContract.normalize`。 */
internal data class PowerReadRequest(
    val kind: PowerReadKind,
    val areaId: String = "",
    val buildId: String = "",
    val compCode: String = "",
    val roomId: String = "",
) {
    /** 既有请求参数形状：只含数字 ID 与 mode，不新增字段。 */
    fun params(): String {
        val input = JSONObject()
        if (areaId.isNotEmpty()) input.put("areaId", areaId)
        if (buildId.isNotEmpty()) input.put("buildId", buildId)
        if (compCode.isNotEmpty()) input.put("compCode", compCode)
        if (roomId.isNotEmpty()) input.put("roomId", roomId)
        return PowerReadContract.normalize(kind.wire, input.toString())
    }

    companion object {
        private val id = Regex("[0-9]{1,20}")

        fun areas(): PowerReadRequest = PowerReadRequest(PowerReadKind.Areas)

        fun rooms(building: DormBuilding): PowerReadRequest? {
            if (!id.matches(building.area.id) || !id.matches(building.id) ||
                (building.company.isNotEmpty() && !id.matches(building.company))) return null
            return PowerReadRequest(
                kind = PowerReadKind.Rooms,
                areaId = building.area.id,
                buildId = building.id,
                compCode = building.company,
            )
        }

        fun reading(binding: NativeDormBinding): PowerReadRequest? {
            val room = runCatching { JSONObject(binding.raw) }.getOrNull() ?: return null
            val meter = runCatching { DormMeter.from(room) }.getOrNull() ?: return null
            return PowerReadRequest(
                kind = PowerReadKind.Read,
                areaId = meter.area,
                buildId = meter.building,
                compCode = meter.company,
                roomId = meter.room,
            )
        }
    }
}

/**
 * 官方读通道的一次回包（与现有 `DormPowerBridge`/`AccountSync("power")` 形状一致）。
 * [data] 可空；[issue] 为失败/登录提示；[authRequired] 只能在官方明确要求重新登录、续登失败或回包为
 * `login_required` 时为 true。控制器还会按 `PowerReadContract` 重新校验，畸形/错误回包不算成功。
 */
internal data class PowerReadReply(
    val data: JSONObject? = null,
    val issue: String? = null,
    val authRequired: Boolean = false,
)

/**
 * 一次官方读的票据。宿主必须把 [id]（`[A-Za-z0-9_-]{1,64}`）作为现有 `powerQuery`/`DormPowerBridge`
 * 请求 id 使用；[generation] 在 `reset()` 时递增，旧代次回包一律丢弃。
 */
internal data class PowerTicket(val id: String, val generation: Long)

/**
 * 官方授权读端口。宿主用现有官方 `AccountSync("power")` + `power-reader.js` 实现；不得用本地余额/
 * 缓存/偏好直接构造成功回包。返回 false 表示未启动/拒绝（不会回调）；返回 true 后至多回调一次
 * [complete]（允许同步回调，允许迟到，控制器按票据/代次丢弃旧回包）。
 */
internal interface PowerAuthorizedGateway {
    fun read(ticket: PowerTicket, request: PowerReadRequest, complete: (PowerReadReply) -> Unit): Boolean
    fun cancel(ticket: PowerTicket) = Unit
}

/** 选房偏好端口；宿主映射 `NativeDormPreference`（不含授权语义）。 */
internal interface PowerBindingStore {
    fun load(): NativeDormBinding?

    /** 保存选房偏好；失败返回 false 或抛异常，控制器不会继续刷新或假定已绑定。 */
    fun save(binding: NativeDormBinding): Boolean
}

/** 读数缓存端口；宿主映射 `MeterCache`（账号/退出代次门禁由宿主在适配器中保留）。 */
internal interface PowerReadingStore {
    fun snapshot(binding: NativeDormBinding): MeterCache.Snapshot?

    /** 仅在官方读数校验通过后调用；返回 null 表示未落账，控制器保留上次读数并给出失败文案。 */
    fun record(binding: NativeDormBinding, reading: JSONObject): MeterCache.Snapshot?
}

/**
 * 目录端口：宿主从既有资产 `power-dorms.json` / `power-static-floors.json` 注入（[BundledDormDirectory]），
 * 也可注入自己的目录实现；不得虚构官方楼层或占用信息。没有内置楼层/房间的楼栋会改走官方 `rooms` 读。
 */
internal interface PowerDormDirectoryPort {
    val areas: List<DormArea>

    fun buildings(area: DormArea): List<DormBuilding>

    /** 资产内置房间（当前仅西11）；null 表示没有内置房间。 */
    fun bundledGroups(building: DormBuilding): List<DormGroup>?

    /** 资产内置楼层（当前仅 3 栋）；null 表示无楼层元数据。 */
    fun staticFloors(building: DormBuilding): List<DormFloor>?
}

/** 楼层来源：Bundled=资产内置房间；Static=资产内置楼层但房间需官方读；Official=整栋官方读后本地分层。 */
internal enum class PowerFloorOrigin {
    Bundled,
    Static,
    Official,
}

/** 楼层选项；`rooms` 已知时可直接进入房间选择（Bundled/Official），为空时选择楼层后读官方目录（Static）。 */
internal data class PowerFloorChoice(val floor: DormFloor, val rooms: List<DormRoom>)

/** 选房步骤。`back` 仅用于 loading/失败状态返回上一步（不触发新请求）。 */
internal sealed interface PowerSelectionStep {
    data object Areas : PowerSelectionStep

    data class Buildings(val area: DormArea) : PowerSelectionStep

    data class Floors(
        val building: DormBuilding,
        val floors: List<PowerFloorChoice>,
        val origin: PowerFloorOrigin,
    ) : PowerSelectionStep

    data class LoadingRooms(
        val building: DormBuilding,
        val floor: DormFloor?,
        val origin: PowerFloorOrigin,
        val back: PowerSelectionStep,
    ) : PowerSelectionStep

    data class Rooms(
        val building: DormBuilding,
        val floor: DormFloor,
        val rooms: List<DormRoom>,
        val origin: PowerFloorOrigin,
        val floors: List<PowerFloorChoice>,
    ) : PowerSelectionStep

    data class RoomReadFailed(
        val building: DormBuilding,
        val floor: DormFloor?,
        val origin: PowerFloorOrigin,
        val back: PowerSelectionStep,
        val message: String,
    ) : PowerSelectionStep
}

/** 选择器状态；`issue` 用于选房保存失败等非步骤错误，切换步骤/重试/关闭时清除。 */
internal data class PowerSelectionState(
    val step: PowerSelectionStep = PowerSelectionStep.Areas,
    val issue: String? = null,
) {
    val loading: Boolean get() = step is PowerSelectionStep.LoadingRooms
}

/**
 * 电费原生页完整不可变状态。`canPick` 以官方授权 `Authorized` 为前提。`canRefresh` 保留已绑定
 * 房间的刷新入口，但实际手动读取仍由 `PowerNativeFlow.refresh()` 执行官方授权门禁。
 */
internal data class PowerNativeState(
    val authorization: PowerAuthorization = PowerAuthorization.Unknown,
    /** 当前选房偏好（本地事实，仅用于展示/刷新定位；不代表授权/占用）。 */
    val binding: NativeDormBinding? = null,
    /** 展示用校区·楼栋·房间标签。 */
    val roomLabel: String? = null,
    /** 当前房间账本（缓存或本次官方读数）；授权失败时保留展示。 */
    val ledger: PowerLedger? = null,
    /** 刷新/读数读取在途。 */
    val readingBusy: Boolean = false,
    /** 刷新/结算/读取失败等首页提示；登录失败由 `authorization` 表达，不重复写入。 */
    val issue: String? = null,
    /** 选房弹层；null 表示关闭。 */
    val selection: PowerSelectionState? = null,
    /** 是否展示用量详情。 */
    val details: Boolean = false,
    /** 进页自动确认/读数在途，不显示顶部进度。 */
    val entryRefreshPending: Boolean = false,
) {
    val authorized: Boolean get() = authorization.authorized

    val authChecking: Boolean get() = authorization === PowerAuthorization.Checking

    val showManualRefreshProgress: Boolean get() = readingBusy && !entryRefreshPending
    /** A cached balance remains useful when today's automatic refresh was intentionally skipped.
     *  Avoid covering it with an unknown-auth warning every time the page is reopened. */
    val showAuthorizationCard: Boolean
        get() = !authorized && !entryRefreshPending &&
            !(authorization === PowerAuthorization.Unknown && binding != null &&
                (ledger?.last != null || ledger?.points?.isNotEmpty() == true))

    /** 官方授权完成且已绑定房间、无在途读、未打开选择器。 */
    val canRefresh: Boolean
        get() = binding != null && !readingBusy && selection == null && !authChecking &&
            authorization !is PowerAuthorization.LoginRequired

    /** 官方授权完成、无在途读、未打开选择器。 */
    val canPick: Boolean
        get() = authorized && !readingBusy && selection == null && !authChecking

    /** 有可展示的账本（含离线缓存）或官方已授权可进入详情空态。 */
    val historyReady: Boolean
        get() = ledger?.last != null || ledger?.points?.isNotEmpty() == true || authorized
}

internal enum class PowerRejection {
    Busy,
    NotAuthorized,
    NoRoom,
    NoSelection,
    NotAvailable,
    InvalidSelection,
    SaveFailed,
}

internal data class PowerActionResult(
    val accepted: Boolean,
    val reason: PowerRejection? = null,
    val message: String? = null,
) {
    companion object {
        val OK = PowerActionResult(true)

        fun rejected(reason: PowerRejection, message: String? = null) =
            PowerActionResult(accepted = false, reason = reason, message = message)
    }
}
