package cn.nynu.campusdemo.feature.learning

/**
 * 学习通登录/管理页的动作与宿主端口（纯 Kotlin，无 Android / Compose / org.json 依赖）。
 *
 * ## 职责边界
 *  - 本模块：手机号+密码校验、记住/自动续登开关、提交中防重复、官方验证阶段、成功/失败/取消/超时归类、
 *    清除/忘记凭据、密码脱敏；不联网、不保存明文、不实现官方登录。
 *  - 宿主保留（必须由官方层提供，本模块不替代）：
 *    1) 官方登录页/密码提交/验证码/风控验证/Cookie：现有 `AccountSync` + 隐藏官方 WebView；
 *    2) 密码加密保存、记住/续登标记：现有 `LearningVault`（由 [LearningCredentialStore] 适配）；
 *    3) 打开服务时的自动续登、会话失效后的重读：现有 native 学习同步链路（`AccountSync` + `LearningVault`）；
 *    4) 作业/课程目录读取与合并、native 学习缓存写入、退出时清 Cookie/缓存。
 *
 * ## 推荐调用顺序（宿主 → 模块 → 官方 AccountSync → 回填）
 *  1. 宿主读 `LearningVault.status()` 与 native 缓存事实，构造 `LearningAccountMachine(gateway, store, session)`；
 *     gateway 由宿主用 `AccountSync` + 隐藏官方 WebView 实现。
 *  2. UI 从 `machine.state` 渲染；输入调 `editPhone` / `editPassword` / `setFormRemember`。
 *  3. `machine.submit()`：校验通过后清除 state 中的密码，调 `gateway.start(LearningLoginRequest(phone, password, remember), sink)`。
 *     宿主适配器以显式凭据启动官方 `AccountSync`（`kind="chaoxing"`, `manualSaved=false`, `remember` 来自请求）。
 *     宿主拒绝启动（返回 false 或抛异常）时，模块回滚到提交前状态（含密码）并返回 `HostRefused`。
 *  4. 官方 `showLearningVerification(true/false)` → `sink.verification(visible)`；用户取消 → `machine.cancelVerification()`
 *     → `gateway.cancel()`（宿主映射 `AccountSync.cancelVerification`）；`cancel()` 返回 true 但未同步回调时，
 *     模块按「已取消验证」本地收尾并忽略迟到回调。
 *  5. 官方 `syncComplete(data, issue, auth)` → 宿主归类并调 `sink.complete(outcome)`：
 *     成功 → `Success(remembered, syncedAt)`；失败 → `Failed(message, reauthRequired)`；取消/超时 → `Cancelled` / `TimedOut`。
 *     宿主必须先把作业/目录并入 native 缓存，再回填 `connected`/`syncedAt`。
 *  6. 模块在完成后重新 `store.load()`（官方层可能已保存密码或关闭自动续登），更新状态/错误/提示。
 *  7. 设置动作：`setRemember` / `setAutoRenew` / `forgetPassword` / `clearCredentials` 直接经 [LearningCredentialStore]
 *     操作 `LearningVault`；打开服务时的自动续登仍由宿主用官方 `AccountSync` 完成。
 *  8. 宿主观察到 native 缓存变化时调 `updateSession`（例如前台同步标记需要重新登录、或外部退出清空缓存）。
 *
 * 说明：首登选课/课程目录、`learning-cookie` 式会话刷新、用已保存凭据重新登录、退出清 Cookie/缓存
 * 不在本最小模块内；由宿主官方 `AccountSync` 流程与原生任务页处理（或后续按需补动作）。
 */

/** 与 `LearningVault` 对接的凭据端口；测试用假实现。 */
interface LearningCredentialStore {
    /** 读取当前凭据状态（宿主由 `LearningVault.status()` 位图映射：1 已保存 / 2 自动续登 / 4 记住开启）。 */
    fun load(): LearningCredentials

    /** 开启「记住密码」：未保存时仅记录偏好，下次密码登录成功后由官方层保存；宿主可映射 `vault.enableRemember()`。 */
    fun enableRemember(): Boolean

    /** 开启/关闭自动续登（宿主可映射 `vault.setAuto`）；只有已保存密码时才能开启。 */
    fun setAutoRenew(enabled: Boolean): Boolean

    /** 忘记已保存密码但保留记住偏好（宿主可映射 `vault.forgetPassword()`）。 */
    fun forgetPassword(): Boolean

    /** 清除密文、自动续登与记住偏好（宿主可映射 `vault.forget()`）。 */
    fun clear(): Boolean
}

/** 官方登录/验证端口；宿主用现有 `AccountSync` + 隐藏官方 WebView 实现。 */
interface LearningAuthGateway {
    /**
     * 启动官方登录。返回 false 表示未启动且不会回调（模块回滚并拒绝）。
     * 返回 true 后至多回调一次 [LearningAuthSink.complete]；允许在 `start` 内同步回调验证/完成，
     * 但不得阻塞等待另一个线程回调（模块动作同步加锁）。
     */
    fun start(request: LearningLoginRequest, sink: LearningAuthSink): Boolean

    /**
     * 请求取消官方验证（只在验证面板可见时有效；宿主映射 `AccountSync.cancelVerification`）。
     * 返回 false 表示当前不可取消；返回 true 后应经 sink 回填取消结果，若未同步回调模块会本地收尾。
     */
    fun cancel(): Boolean
}

/** 宿主 → 模块的回填通道；每次 start 一张票据，旧票据/重复回调被忽略。 */
interface LearningAuthSink {
    /** 官方验证面板显示/隐藏（`AccountSync.Host.showLearningVerification`）。 */
    fun verification(visible: Boolean)

    /** 官方流程完成/失败/取消/超时；一张票据只接受第一次回调。 */
    fun complete(outcome: LearningAuthOutcome)
}

/** 一次显式登录请求（密码只在交给宿主端口时存在，不进入 state，`toString` 脱敏）。 */
data class LearningLoginRequest(
    val phone: String,
    val password: String,
    val remember: Boolean,
) {
    override fun toString(): String =
        "LearningLoginRequest(phone=***, password=***, remember=$remember)"
}

/** 宿主对官方 `AccountSync` 结果的归类。 */
sealed interface LearningAuthOutcome {
    /**
     * 官方登录成功。[remembered] 仅当请求 remember=true 且有保存结果时提供（false 表示本次密码未保存）；
     * [syncedAt] 为宿主合并后（或官方返回）的上次同步时间，可空。
     */
    data class Success(val remembered: Boolean? = null, val syncedAt: Long? = null) : LearningAuthOutcome

    /**
     * 失败。[reauthRequired] 表示需要重新登录（官方 auth 错误且非取消/超时）；
     * 为 true 时会置 `session.reauthRequired` 并保留已连接/缓存事实。
     */
    data class Failed(val message: String, val reauthRequired: Boolean = false) : LearningAuthOutcome

    /** 用户取消验证或宿主取消；不置 `reauthRequired`。 */
    data class Cancelled(val message: String = "已取消验证") : LearningAuthOutcome

    /** 官方验证/读取超时；不置 `reauthRequired`。 */
    data class TimedOut(val message: String = "验证超时，请重试") : LearningAuthOutcome
}

/** 动作被拒绝的原因；拒绝时状态保持不变。 */
enum class LearningAccountRejection {
    /** 官方流程进行中，不可重复提交/修改。 */
    Busy,

    /** 表单校验失败。 */
    InvalidInput,

    /** 当前状态不适用（例如未保存密码时开启自动续登、空闲时取消验证）。 */
    NotAvailable,

    /** `LearningVault` 操作失败。 */
    StoreFailed,

    /** 宿主拒绝启动官方流程。 */
    HostRefused,

    /** `gateway.cancel()` 返回 false。 */
    CancelUnavailable,
}

sealed interface LearningAccountResult {
    val state: LearningAccountState
    val accepted: Boolean

    data class Applied(override val state: LearningAccountState) : LearningAccountResult {
        override val accepted: Boolean get() = true
    }

    data class Rejected(
        override val state: LearningAccountState,
        val reason: LearningAccountRejection,
        val message: String? = null,
    ) : LearningAccountResult {
        override val accepted: Boolean get() = false
    }
}
