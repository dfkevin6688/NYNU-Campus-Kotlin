package cn.nynu.campusdemo.feature.laundry

/**
 * U净原生第一片（会话 / 登录入口 / 就绪 / 导航 / 收藏 / 附近选择）的不可变状态模型。
 *
 * 本文件只描述原生页面需要的事实，不包含任何设备、订单、支付宝或支付状态：
 *  - 登录态与订单进行中标记只能来自宿主 [LaundryHostPort.session] 的真实读取；
 *  - 附近/收藏/洗衣房状态只能来自宿主读取端口回填的真实结果，缺失时保持「待确认」；
 *  - 扫码、设备详情、下单与支付仍走宿主保留的原 U净页面（见 [LaundryLegacyTarget]）。
 */

/** 附近选择里的片区；[NONE] 表示尚未选择片区。 */
internal enum class LaundryArea(val title: String) {
    NONE(""),
    EAST("东区"),
    CENTER("中区"),
    WEST("西区"),
}

/** 原生第一片的页面层级；[STORE] 只展示洗衣房设备状态的只读结果。 */
internal enum class LaundryScreen { HOME, FAVORITES, NEARBY, STORE }

/** 顶层门禁状态；只有宿主会话明确 `signedIn` 才能进入 [Ready]。 */
internal sealed interface LaundryGate {
    /** 正在读取宿主会话。 */
    data object Checking : LaundryGate

    /** 未登录；登录由宿主打开的官方流程完成（[LaundryHostPort.openOfficialSignIn]），本模块不代填、不伪造。 */
    data class SignedOut(val maskedPhone: String = "") : LaundryGate

    /** 宿主已打开官方登录流程，等待宿主回填会话（`refreshSession`）确认。 */
    data object Authorizing : LaundryGate

    /** 已登录且具备第一片导航条件。[checkoutEnabled] 仅透传宿主事实，供后续片使用。 */
    data class Ready(val maskedPhone: String = "", val checkoutEnabled: Boolean = true) : LaundryGate

    /**
     * 当前不可用：官方服务暂停（22:30–次日 06:00 或上游 2005/已停用）或存在必须由原页面继续处理的订单。
     * [legacy] 非空时，[LaundryScreen] 提供「打开原 U净页面」入口，由宿主打开旧路径。
     */
    data class Unavailable(val reason: String, val legacy: LaundryLegacyTarget? = null) : LaundryGate

    /** 读取宿主会话失败；只可重试，不能当作未登录或已登录。 */
    data class Failed(val message: String) : LaundryGate
}

/** 附近列表的一行：来自真实 `buildingStores` / `eastNearbyStores` 回包，按现有规则投影。 */
internal data class LaundryNearbyRow(
    val storeId: String,
    /** 上游原始洗衣点名（只读展示）。 */
    val name: String,
    /** 主标题：现有 `WasherAddress` 规则解析出的位置；其他洗衣点直接用原名。 */
    val title: String,
    /** 副信息：其他洗衣点为距离，普通楼栋为空（原名差异由 [name] 对比展示）。 */
    val detail: String,
    /** 空闲台数文案（复用 `nearbyAvailability`）；数量缺失时不推断。 */
    val status: String,
    /** "1".."99" 或 "unknown"（楼层待确认）。 */
    val floor: String,
    val point: String,
    val free: Int?,
    val total: Int?,
    val distance: Int?,
)

/** 附近页状态。[rows] 始终是当前楼栋最近一次已接受回包的全部真实行；[visibleRows] 只做既有楼层筛选展示。 */
internal data class LaundryNearbyState(
    val area: LaundryArea = LaundryArea.NONE,
    /** 当前选中的宿舍楼页签（如 "8号楼"、"7B"、"其他"）；空串表示未选。 */
    val building: String = "",
    /** "" 全部楼层；"unknown" 楼层待确认；其余为楼层数字字符串。 */
    val floor: String = "",
    val loading: Boolean = false,
    /** 当前楼栋是否已有被接受的查询结果。 */
    val loaded: Boolean = false,
    val rows: List<LaundryNearbyRow> = emptyList(),
    /** 当前楼栋已知楼层（含已选楼层；"unknown" 排在最后）。 */
    val floors: List<String> = emptyList(),
    val updatedAt: Long? = null,
    /** 最近一次查询错误/刷新失败提示；有旧结果时保留旧结果并注明。 */
    val issue: String? = null,
) {
    val buildingLabel: String
        get() = if (area == LaundryArea.NONE || building.isEmpty()) "" else "${area.title} $building"

    val other: Boolean
        get() = area == LaundryArea.EAST && building == LaundryCampusBuildings.OTHER

    /** 展示层按已选楼层筛选（楼层切换本身仍触发真实查询，不以本地筛选代替查询）。 */
    val visibleRows: List<LaundryNearbyRow>
        get() = if (floor.isEmpty() || other) rows else rows.filter { it.floor == floor }

    val floorLabel: String
        get() = when (floor) {
            "" -> "全部楼层"
            "unknown" -> "楼层待确认"
            else -> "${floor}楼"
        }
}

internal enum class LaundryFavoriteKind(val wire: String) {
    STORE("store"),
    WASHER("washer"),
}

/**
 * 收藏项：只读自旧页/宿主本地数据。二维码、token 与会话不进入本模型。
 * [storeName] 是洗衣房原始名（用于真实 `storeAvailability` 查询），[id] 为收藏项自身 id。
 */
internal data class LaundryFavoriteItem(
    val kind: LaundryFavoriteKind,
    val id: String,
    /** 主标题（位置标签）。 */
    val title: String,
    /** 与标题不同的原始名称（用于副信息展示），可为空。 */
    val detail: String,
    /** 洗衣房原始名：店铺项为自身名称，洗衣机项为其所属洗衣房名。 */
    val storeName: String = "",
    /** 洗衣机项记录里已有的洗衣房 id；非空时可用真实的店铺设备状态查询。 */
    val storeId: String = "",
    val deviceTypeId: Int? = null,
    val total: Int? = null,
    /** Saved display label only; never contains the QR field. */
    val deviceName: String = "",
) {
    val key: String get() = "${kind.wire}:$id"

    /** 是否有可用的真实状态查询：店铺项总可以；洗衣机项仅在有 `storeId` 时查其店铺。 */
    val hasLiveStatus: Boolean get() = kind == LaundryFavoriteKind.STORE || storeId.isNotEmpty()

    /** 没有真实回包前的状态文案；不把未知写成空闲/占用。 */
    val defaultStatus: String get() = if (hasLiveStatus) "查询中…" else "请在原页面查看设备状态"
}

internal data class LaundryFavoritesState(
    val items: List<LaundryFavoriteItem> = emptyList(),
    /** 收藏项 key → 最近一次真实查询得到的展示状态。 */
    val statuses: Map<String, String> = emptyMap(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val updatedAt: Long? = null,
    val issue: String? = null,
)

/** 洗衣房引用（附近行或收藏项）。[deviceTypeId] 为 null 时按现有语义传 0。 */
internal data class LaundryStoreRef(
    val id: String,
    val name: String,
    val deviceTypeId: Int? = null,
    val total: Int? = null,
)

internal enum class LaundryStoreOrigin { NEARBY, FAVORITES }

/** 洗衣房设备状态只读页；[display] 复用现有 `LaundryAvailabilityView` 展示投影。 */
internal data class LaundryStoreState(
    val store: LaundryStoreRef,
    val origin: LaundryStoreOrigin,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val display: cn.nynu.campusdemo.feature.laundry.LaundryAvailabilityView? = null,
    val updatedAt: Long? = null,
    val issue: String? = null,
)

/** 原生第一片完整状态。 */
internal data class LaundrySliceState(
    val gate: LaundryGate = LaundryGate.Checking,
    val screen: LaundryScreen = LaundryScreen.HOME,
    val nearby: LaundryNearbyState = LaundryNearbyState(),
    val favorites: LaundryFavoritesState = LaundryFavoritesState(),
    val store: LaundryStoreState? = null,
    /** 顶层一次性提示（如已退出登录、打开失败、登录未完成）；不承载登录态或设备状态。 */
    val notice: String? = null,
)

/** 动作被拒绝的原因；拒绝不代表动作已执行。 */
internal enum class LaundryRejection {
    /** 同一目标正在处理中（重复点击）。 */
    Busy,

    /** 门禁不在 [LaundryGate.Ready]。 */
    NotReady,

    /** 当前页面/选择不支持该动作（如未选宿舍楼就刷新、收藏项已变化）。 */
    NotAvailable,

    /** 宿主拒绝打开官方流程/原页面/扫码入口。 */
    HostRefused,

    /** 宿主读取或会话操作失败。 */
    HostFailed,

    /** 控制器已关闭，不再接受动作与回调。 */
    Closed,
}

internal sealed interface LaundryActionResult {
    val state: LaundrySliceState
    val accepted: Boolean

    data class Applied(override val state: LaundrySliceState) : LaundryActionResult {
        override val accepted: Boolean get() = true
    }

    data class Rejected(
        override val state: LaundrySliceState,
        val reason: LaundryRejection,
        val message: String? = null,
    ) : LaundryActionResult {
        override val accepted: Boolean get() = false
    }
}
