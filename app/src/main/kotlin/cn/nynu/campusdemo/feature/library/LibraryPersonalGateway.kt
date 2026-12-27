package cn.nynu.campusdemo.feature.library

/**
 * 「我的图书馆」与官方馆方会话之间的宿主端口。本模块不联网、不接触 Cookie/密码、不实现官方登录。
 *
 * ## 职责边界（必须保留的官方链路）
 *  - 官方 CAS/SSO、馆方会话、Cookie、验证码/风控验证与页面内请求由宿主既有
 *    `LibrarySync` + `library-loan-reader.js` / `library-submit.js` / `LibraryLoginActivity` 完成；
 *    不得用直连请求、新接口或绕过验证的方式实现本端口。
 *  - 读取：宿主适配器复用现有 `LibrarySync`（`renew=false`，`ServiceActivity` 下已由
 *    `LibraryLoanReadLoop` + `LibraryLoanContract` 校验）或等价的官方会话读取，回填 [LibraryReadReply.Observed]；
 *    `login` → [LibraryIssue.LoginRequired]，`captcha` → [LibraryIssue.VerificationRequired]，
 *    `timeout`/`network`/`blocked`/`response` 分别归类（见 [LibraryIssue.fromHostCode]）。
 *  - 续借：宿主在同一个官方会话里按现有三个官方请求完成「续借前读列表 → 提交 `reNew` → 续借后读列表」，
 *    把官方观察（提交前/后到期日、官方回复是否接受及文案）交给 [LibraryRenewReply.Observed]；
 *    逐本 `confirmed`/`failed`/`unknown` 由本模块按官方到期日变化判定，宿主不得自行升级结果。
 *    不得新增重试或自动重放：一次手动确认只交给官方至多一次。
 *  - 登录/验证引导：本端口不启动登录；页面通过宿主传入的回调（通常映射到既有
 *    `LibraryLoginActivity`/官方登录流程）完成，认证成功后宿主调用 `machine.refresh()`。
 *
 * ## 回调约定
 *  - `read` / `renew` 同步返回 `true` 表示已接受请求，之后至多回调一次 `callback`；返回 `false` 表示未启动
 *    且不会回调（本模块回滚提交并提示，不臆造结果）。
 *  - 回调可来自任意线程；不得在回调里阻塞等待本模块锁（状态机方法为同步方法）。
 *  - 迟到/重复/未知 requestId 的回调由状态机按票据与重置代次丢弃；宿主也应尽力取消在途请求。
 *
 * 真实实现：读取/续借由 [LibraryPersonalAdapter] 映射到 [LibraryPersonalOfficialSession]；Android 宿主桥为
 * [LibraryPersonalHost]（内部使用既有 `LibrarySync` 官方会话），JVM 测试注入假会话/假端口即可覆盖。
 */
internal interface LibraryPersonalGateway {
    /** 在官方馆方会话中读取当前在借与借阅历史；不新增上游请求。 */
    fun read(request: LibraryReadRequest, callback: (LibraryReadReply) -> Unit): Boolean

    /**
     * 在官方馆方会话中续借 [LibraryRenewRequest.ids]：先读官方列表，再提交现有 `reNew` 请求，再读官方列表，
     * 通过 [LibraryRenewReply] 回填官方观察。一次确认至多提交一次；失败/不确定必须如实回填，不得伪造结果。
     */
    fun renew(request: LibraryRenewRequest, callback: (LibraryRenewReply) -> Unit): Boolean

    /**
     * 尽力取消在途的官方读取/续借（例如关闭对应官方 WebView/停止等待）。
     * 取消后仍可能收到迟到回调，状态机必须丢弃；默认空实现，不要求宿主新增能力。
     */
    fun cancel(requestId: String) {}
}

/** 一次读取请求；[requestId] 由状态机生成，宿主可忽略或用于日志/取消。 */
internal data class LibraryReadRequest(
    val requestId: String,
)

/** 一次续借请求；[ids] 已去重、按列表顺序且不超过 [LIBRARY_MAX_RENEW_BATCH]，宿主仍需按既有参数边界校验。 */
internal data class LibraryRenewRequest(
    val requestId: String,
    val ids: List<String>,
    /** 用户确认时的稳定借阅条目 ID → 规范化后的到期日；提交前必须与最新官方列表逐项一致。 */
    val dueDates: Map<String, String>,
)

/** 宿主对官方读取结果的回填。 */
internal sealed interface LibraryReadReply {
    /**
     * 官方会话成功读到列表；字段原样来自官方返回（已按现有读取器映射为题名/编号/到期日/续借资格等）。
     * 是否为空、是否截断、是否有续借资格由本模块校验后决定，不得由宿主补默认值掩盖缺失字段。
     */
    data class Observed(
        val current: List<OfficialLoanRow>,
        val history: List<OfficialHistoryRow>,
        val currentTotal: Int? = null,
        val historyTotal: Int? = null,
    ) : LibraryReadReply

    /** 官方读取失败；[issue] 按既有错误语义归类，本模块生成原生文案。 */
    data class Failed(val issue: LibraryIssue) : LibraryReadReply
}

/**
 * 官方列表中的一条在借记录。
 *
 * [renewable] 必须来自官方数据（例如官方列表的续借标记，或官方会话读取器既有的“有借阅编号即可续借”规则）；
 * 本模块不按到期日、借阅历史或重试次数推断。宿主无法确认时传 `null`，本模块会把整次读取判为数据异常，
 * 而不是把图书悄悄显示成“不可续借”。
 */
internal data class OfficialLoanRow(
    val id: String = "",
    val title: String,
    val dueDate: String = "",
    val renewable: Boolean? = null,
    val renewCount: Int? = null,
    val renewLimit: Int? = null,
    val blockedReason: String? = null,
)

/** 官方列表中的一条借阅历史；只保留题名与归还日期。 */
internal data class OfficialHistoryRow(
    val title: String,
    val returnedDate: String = "",
)

/** 宿主对官方续借观察的回填。 */
internal sealed interface LibraryRenewReply {
    /**
     * 官方会话内完成续借前后的观察：
     *  - [accepted]：官方 `reNew` 回复是否接受（对应 `reply.success !== false`）；
     *  - [message]：官方拒绝文案（仅 `accepted=false` 时展示；本模块会截断与清理）；
     *  - [before]：提交前官方在借列表中的 `loanId → 到期日`；读取失败时宿主应回填 [Failed] 而不提交续借；
     *  - [after]：提交后官方到期日映射；后读失败时为 `null`；
     *  - [afterIssue]：`after == null` 时的失败归类（用于区分登录失效/验证/网络/超时；非认证问题可省略）。
     *
     * 逐本 `confirmed`/`failed`/`unknown` 由 [LibraryPersonalContract.judgeRenew] 按官方 `before`/`after`
     * 到期日是否变化计算；仅“官方接受且到期日确实变化”才是 `confirmed`。
     */
    data class Observed(
        val accepted: Boolean,
        val message: String = "",
        val before: Map<String, String>,
        val after: Map<String, String>? = null,
        val afterIssue: LibraryIssue? = null,
    ) : LibraryRenewReply

    /**
     * 官方续借请求未能完成（提交前读取失败、提交本身失败/返回登录或验证要求、或无法取得官方观察）。
     * 本模块把所选图书记为 `unknown`（不伪造成功或失败），提示刷新后查看且不要重复提交；
     * 认证类失败同时置对应 [LibraryAccess]。
     */
    data class Failed(val issue: LibraryIssue) : LibraryRenewReply

    /**
     * 提交前复核未通过：馆方列表与用户确认时不一致、列表不完整、登录失效或请求数据无法校验。
     * 未发出 `reNew`，因此不得记为“结果未知”；状态机解除忙碌并要求刷新后重新选择确认。
     */
    data class PreSubmitBlocked(
        val reason: String,
        val issue: LibraryIssue? = null,
    ) : LibraryRenewReply
}
