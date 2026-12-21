package cn.nynu.campusdemo.feature.laundry

import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.UjingApi
import org.json.JSONObject

/**
 * U净第一片的宿主端口与读取端口（纯 Kotlin；不联网、不读 Vault、不操作 WebView/Android）。
 *
 * > 真实宿主适配器与入口组件已另行提供：见 `LaundryHostAdapters.kt`、`LaundrySliceHost.kt` 与
 * > `LAUNDRY-SLICE-WIRING.md`（`ServiceActivity` 最小接线步骤）。下文为端口原始契约与边界说明。
 *
 * ## 职责边界
 * - 本模块拥有：会话门禁、登录入口状态、就绪/不可用/错误/加载、附近选择与真实查询编排（含换楼栋/换楼层
 *   重新查询与迟到回包丢弃）、收藏只读列表与真实状态刷新、洗衣房设备状态只读、导航与返回、错误文案。
 * - 宿主保留（本模块绝不代替）：
 *   1) 官方登录/授权流程（当前唯一官方流程 = 旧 U净页的条款 + 短信验证码登录；审计未发现官网 WebView
 *      授权，如产品确认改走官网授权，只需在 [LaundryHostPort.openOfficialSignIn] 打开它，模块不变）；
 *   2) `LearningVault("ujing")` 会话、`ujing` SharedPreferences 订单标记、`ujingCheckoutEnabled()`；
 *   3) 扫码/设备详情（第二片）、下单/支付宝/支付轮询（第三片）、旧页 `ujing.js` 与 `MainActivity.ujingCall`；
 *   4) 旧页 localStorage 收藏/最近扫码数据的写者身份（第一片只读，不写、不删、不迁）。
 * - 官方状态只能由真实回包或宿主事实确认：本模块不伪造已登录、不伪造设备空闲/占用、不推断付款结果。
 *
 * ## 推荐宿主接线（lead 串行改 ServiceActivity/MainActivity，不改旧 JS）
 * 1. 构造：
 *    `LaundrySliceMachine(host = Object : LaundryHostPort {...}, reads = Object : LaundryReadGateway {...})`
 *    `onState` 回调里 `runOnUiThread { sliceState = it }`（Compose `mutableStateOf(machine.state)`）。
 * 2. 入口：保留 `openMainPage()` 让旧页在后台继续加载（官方登录、收藏 localStorage、legacy 设备/订单仍靠它），
 *    但 `module == "ujing"` 的 `Panel()` 分支改为渲染本模块（见 `LaundrySliceScreen` KDoc），不再用旧
 *    `NativeLaundry(snapshot, ...)` 驱动第一片。`configureServiceView` 的旧页 12s `data == null` 超时
 *    （`ServiceActivity.kt:499-505`）不得把 U净原生页误判为错误；U净的原生状态由 `machine` 自己驱动。
 * 3. `session()`：读 `LearningVault("ujing").read()` 与 `getSharedPreferences("ujing", MODE_PRIVATE)`，映射
 *    `LaundryHostSession(signedIn, phone, checkoutEnabled = ujingCheckoutEnabled(), orderId = prefs.getString("orderId",""),
 *    orderPending = prefs.getBoolean("orderPending", false))`（对应 `MainActivity.java:525-538`）；`pair` 读完
 *    `Arrays.fill(pair, null)`；读取失败请抛异常（控制器会显示「读取失败」而不是伪造未登录）。
 * 4. `openOfficialSignIn()` / `cancelOfficialSignIn()`：显示旧页并让用户走旧登录流程（条款 → 短信登录）。
 *    推荐 `web = true; presentNativeServiceLayers(true, verifying)` 后触发旧页 `ujing` 初始化/登录入口
 *    （旧页 `ujing.js` 的 terms/login 分支；旧页本身是 `ujing.init()` 启动）。用户完成或返回后切回原生
 *    （`web = false; presentNativeServiceLayers(false, verifying)`）并调用 `machine.refreshSession()`：
 *    控制器会重新读 `session()`——只有宿主会话确认 `signedIn` 才进入 Ready；未完成保持/回到未登录并提示。
 *    `cancelOfficialSignIn()` 返回 true 表示旧登录流程已关闭；若返回 false，控制器保持 Authorizing。
 * 5. `signOut()`：复用 `MainActivity.ujingCall("logout")` 语义（`MainActivity.java:569-573`）：`vault.forget()`
 *    + `clearUjingOrder(prefs).remove("serviceSubjectId")`；返回 true 后控制器会再读 `session()` 确认已退出。
 * 6. `openLegacy(target)`：`web = true; presentNativeServiceLayers(true, verifying)` 显示旧页，然后：
 *    - `Scan`：旧页当前在 ready 时触发旧扫码（如旧 `nynuAction("ujing-scan")`），否则让用户用旧页扫码；
 *    - `FavoriteWasher(id)`：旧页收藏/设备路径（旧页在 ready 时可先进入旧收藏页；设备详情/扫码属第二片）；
 *    - `PendingOrder`：旧页启动时的 `restoreAccount` 会自行进入 scanned 订单页，直接显示即可。
 *    返回原生时恢复 `web = false` 并 `machine.refreshSession()`（订单已结清/退出后状态自然更新）。
 * 7. `reads`：均可复用现有真实读取，不新增上游接口/权限：
 *    - `readBuilding(keyword)`：`UjingApi.buildingStores(token, keyword)`（可走现有
 *      `dispatchNativeRead("ujing","buildingStores", ...)`/读队列）；回调
 *      `sink.complete(LaundryReadReplies.from(response))`。
 *    - `readEastNearby()`：`UjingApi.eastNearbyStores(token)`。
 *    - `readStoreAvailability(storeId, deviceTypeId, name)`：`UjingApi.storeAvailability(token, storeId, deviceTypeId, name)`
 *      （内部即 `LaundryAvailability.lookup` 的 `devices/reserve` → `app/washer/store/info` 路径）。
 *    - `readFavorites()`：只读旧页 localStorage（`nynu-ujing-washers-v1`、`nynu-ujing-stores-v1` 原始字符串，
 *      `evaluateJavascript("localStorage.getItem(...)")`），`sink.complete(LaundryReadReply.Ok(JSONObject()
 *      .put("washers", rawWashers).put("stores", rawStores)))`；`LaundrySliceData` 负责解析与丢弃二维码。
 *      也可在收藏迁移到宿主存储后直接返回同形状数据；本片禁止写回收藏或双写。
 * 8. 401 与不可用：`LaundryReadReplies.from` 已把 401 → `Unauthorized`、2005/已停用/22:30 → `Unavailable`。
 *    **401 时宿主必须先按 `MainActivity.java:743-750` 清理 vault/订单再返回 `Unauthorized`**，控制器据此
 *    转未登录并提示重新登录；不做本地推断。
 * 9. 回调约定：`read*` 返回 true 后至多回调一次 `sink.complete`；允许在 `read*` 内同步回调；不得在调用内
 *    阻塞等待另一线程；返回 false 表示未发起且不会回调（控制器按「请求没有发出」处理）。回调可来自任意线程，
 *    状态更新在控制器内加锁；`onState` 回调不得反向阻塞调用控制器。
 * 10. 生命周期/返回：`onDestroy` → `machine.close()`；scope/epoch 变更、旧页重开 → `machine.reset()`；
 *     返回键：`if (machine.back()) 消费`，Authorizing 时先试 `machine.cancelSignIn()`，否则再 `finish()`。
 *     旧页 `web = true` 期间的返回由宿主按旧页层级处理，回到原生后调用 `refreshSession()`。
 * 11. 本片不改：`MainActivity.ujingCall`、旧 `ujing.js`、`native-services.js`、`ServiceActivity.kt:2081-2127`
 *     的旧原生回送桥；`ServiceActivity.kt:2301-2314` 的旧 `NativeLaundry(snapshot)` 分支保留作 Legacy 回退。
 */

/** 宿主可读的 U净会话事实（token 永不传入；手机号仅由控制器掩码后进入状态）。 */
internal data class LaundryHostSession(
    val signedIn: Boolean = false,
    val phone: String = "",
    /** 宿主 `ujingCheckoutEnabled()` 事实；第一片仅透传，不执行任何支付动作。 */
    val checkoutEnabled: Boolean = true,
    /** 宿主 `ujing` prefs 中的进行中订单/待确认下单标记；非空时第一片交还旧页处理。 */
    val orderId: String = "",
    val orderPending: Boolean = false,
)

/** 需要继续由旧 U净页面承担的目标（第一片不接管其状态机）。 */
internal sealed interface LaundryLegacyTarget {
    /** 扫码/设备详情（第二片）。 */
    data object Scan : LaundryLegacyTarget

    /** 收藏的洗衣机/设备详情（需要旧页二维码与设备状态机，第二片）。 */
    data class FavoriteWasher(val id: String) : LaundryLegacyTarget

    /** 存在进行中订单或待确认下单，必须由旧页继续核对/支付（第三片）。 */
    data object PendingOrder : LaundryLegacyTarget
}

/** 宿主会话/官方流程/旧路径端口；由宿主适配现有 Vault、prefs、旧页与 Activity，不联网。 */
internal interface LaundryHostPort {
    /** 读取真实会话事实（Vault + prefs）；失败抛异常。只有这里返回 `signedIn = true` 才能进入 Ready。 */
    fun session(): LaundryHostSession

    /** 打开官方 U净登录/授权流程（当前为旧页条款+短信登录）；返回 false 表示未打开且不会回调。 */
    fun openOfficialSignIn(): Boolean

    /** 取消官方登录流程（仅 Authorizing 阶段）；返回 true 表示流程已关闭，控制器转未登录。 */
    fun cancelOfficialSignIn(): Boolean

    /** 退出登录（清 Vault + 订单 prefs）；返回 true 后控制器会重读 [session] 确认。 */
    fun signOut(): Boolean

    /** 打开旧 U净页面承担 [target]；返回 false 表示宿主未打开。 */
    fun openLegacy(target: LaundryLegacyTarget): Boolean
}

/** 真实读取回包（已由宿主按现有 `UjingApi` 协议取得并分类）。 */
internal sealed interface LaundryReadReply {
    /** 成功；[data] 即现有回包的 `data` 对象（缺 data 时为空对象，由控制器按缺失字段处理）。 */
    data class Ok(val data: JSONObject) : LaundryReadReply

    /** 上游 401；宿主须已按现有 401 语义清理 Vault/订单。 */
    data object Unauthorized : LaundryReadReply

    /** 官方服务暂停/不可用（2005、已停用、22:30 等）；不是本地推断。 */
    data class Unavailable(val reason: String) : LaundryReadReply

    /** 网络/接口/格式失败；[message] 为用户可见文案。 */
    data class Failed(val message: String) : LaundryReadReply
}

/** 单次读取的宿主→控制器回填票据；一张票据只接受第一次回调，迟到/重复回调被忽略。 */
internal interface LaundryReadSink {
    fun complete(reply: LaundryReadReply)
}

/**
 * 真实读取端口。实现必须执行现有真实读取（`UjingApi`/旧页只读 localStorage），不得用本地过滤或缓存冒充；
 * 换楼栋、换楼层、刷新都必须经由 [readBuilding]/[readEastNearby] 真实查询。
 */
internal interface LaundryReadGateway {
    /** 真实 `buildingStores`（`UjingApi.buildingStores`）；[keyword] 由 `LaundryBuildingQuery` 生成。 */
    fun readBuilding(keyword: String, sink: LaundryReadSink): Boolean

    /** 真实 `eastNearbyStores`（`UjingApi.eastNearbyStores`），仅东区「其他」使用。 */
    fun readEastNearby(sink: LaundryReadSink): Boolean

    /** 真实 `storeAvailability`（`UjingApi.storeAvailability` / `LaundryAvailability`）。 */
    fun readStoreAvailability(storeId: String, deviceTypeId: Int, name: String, sink: LaundryReadSink): Boolean

    /** 只读收藏数据（旧页 localStorage 或宿主本地存储），不发上游请求、不写回。 */
    fun readFavorites(sink: LaundryReadSink): Boolean
}

/**
 * 把现有 `UjingApi` 回包（`UjingApi.buildingStores`/`eastNearbyStores`/`storeAvailability` 的返回值）分类为
 * 模块读取回包。复用 `UjingApi.succeeded` 与 `CampusServiceMessages.laundry`，不新增错误协议：
 *  - `code == 401` → [LaundryReadReply.Unauthorized]（宿主须先完成 401 清理）；
 *  - 成功（0/200）→ [LaundryReadReply.Ok]（取 `data`）；
 *  - `code == 2005` 或 `msg` 含 `2005`/`已停用`/`22:30` → [LaundryReadReply.Unavailable]；
 *  - 其余失败 → [LaundryReadReply.Failed]（沿用现有文案；未知为空时给通用提示）。
 */
internal object LaundryReadReplies {
    private val stoppedHint = Regex("2005|已停用|22:30")

    fun from(response: JSONObject?): LaundryReadReply {
        if (response == null) return LaundryReadReply.Failed("U净没有返回结果，请稍后重试")
        val code = response.optInt("code", -999)
        if (code == 401) return LaundryReadReply.Unauthorized
        if (UjingApi.succeeded(response)) {
            return LaundryReadReply.Ok(response.optJSONObject("data") ?: JSONObject())
        }
        val supplied = response.optString("msg")
        val canonical = CampusServiceMessages.laundry(code, supplied)
        if (code == 2005 || stoppedHint.containsMatchIn(supplied)) {
            return LaundryReadReply.Unavailable(canonical.ifBlank { "U净当前暂停服务，请稍后再试" })
        }
        return LaundryReadReply.Failed(canonical.ifBlank { "U净请求失败，请稍后重试" })
    }
}
