package cn.nynu.campusdemo.feature.learning

/**
 * 学习通自有登录/管理页的纯 Kotlin 状态模型（无 Android / Compose / org.json 依赖，不联网）。
 *
 * 只表达原生页面需要的事实与状态：
 *  - 本机凭据（是否已保存密码 / 记住密码 / 自动续登）：由宿主适配 `LearningVault` 后通过
 *    [LearningCredentialStore] 提供；
 *  - 会话/缓存（是否已连接 / 是否需要重新登录 / 上次同步时间）：由宿主从现有 native 学习缓存映射；
 *  - 登录表单（手机号/密码/记住密码）与校验；
 *  - 进行中阶段（提交中 / 等待官方验证）与结果（成功 / 失败 / 取消 / 超时）对应的主状态。
 *
 * 官方登录页、密码提交、验证码/风控验证、Cookie 与续登、密码加密保存全部由宿主 + 官方 `AccountSync`
 * 与 `LearningVault` 完成；本模块只做校验、状态迁移与宿主端口调用（见 LearningAccountActions.kt）。
 * 密码只存在于表单/提交请求中，提交即从 state 清除，`toString` 一律脱敏。
 */

internal const val LEARNING_PHONE_MAX = 128
internal const val LEARNING_PASSWORD_MAX = 256

/** 主状态（由 [LearningAccountState.status] 推导，避免非法组合）。 */
internal enum class LearningAccountStatus {
    /** 未连接、无保存凭据。 */
    SignedOut,

    /** 未连接，但本机已保存（或已开启待保存）密码。 */
    SavedCredentials,

    /** 已连接（有 native 学习缓存）。 */
    Connected,

    /** 会话失效/需要重新登录，缓存保留。 */
    ReauthRequired,

    /** 官方登录流程进行中（含验证完成后继续读取）。 */
    Authorizing,

    /** 等待用户在官方验证面板完成验证。 */
    AwaitingVerification,

    /** 最近一次操作失败/取消/超时；保留会话与凭据事实。 */
    Error,
}

/** 登录流程阶段：Idle=空闲，Authorizing=官方流程进行中，Verifying=等待官方验证。 */
internal enum class LearningAuthPhase {
    Idle,
    Authorizing,
    Verifying,
}

/** 本机凭据事实；宿主由 `LearningVault.status()` 位图（1 已保存 / 2 自动续登 / 4 记住开启）适配。 */
internal data class LearningCredentials(
    val saved: Boolean = false,
    /** 记住密码开启（未保存时表示下次密码登录成功后保存）。 */
    val remember: Boolean = false,
    /** 会话失效时自动续登；仅 saved 时可为 true。 */
    val autoRenew: Boolean = false,
) {
    /** 设置页「记住密码」开关 / 登录表单默认值。 */
    val settingsRemember: Boolean get() = saved || remember

    /** 只有已保存密码时才允许开启自动续登。 */
    val canAutoRenew: Boolean get() = saved
}

/** 会话/缓存事实；由宿主从 native 学习缓存（connected / authRequired / 上次同步时间）映射。 */
internal data class LearningSession(
    val connected: Boolean = false,
    val reauthRequired: Boolean = false,
    /** 上次成功同步时间（毫秒）；0 或缺失时用 null。 */
    val lastSyncedAt: Long? = null,
) {
    init {
        require(lastSyncedAt == null || lastSyncedAt > 0) { "lastSyncedAt must be positive" }
    }
}

/** 登录表单；`remember` 控制本次登录成功后是否由官方层加密保存密码。 */
internal data class LearningAccountForm(
    val phone: String = "",
    val password: String = "",
    val remember: Boolean = false,
) {
    fun validate(): LearningFormValidation {
        val phoneError = when {
            phone.trim().isEmpty() -> "请输入手机号"
            phone.length > LEARNING_PHONE_MAX -> "手机号不能超过 $LEARNING_PHONE_MAX 个字符"
            else -> null
        }
        val passwordError = when {
            password.isEmpty() -> "请输入密码"
            password.length > LEARNING_PASSWORD_MAX -> "密码不能超过 $LEARNING_PASSWORD_MAX 个字符"
            else -> null
        }
        return LearningFormValidation(phoneError, passwordError)
    }

    val canSubmit: Boolean get() = validate().valid

    /** 手机号与密码都不进日志。 */
    override fun toString(): String = "LearningAccountForm(phone=***, password=***, remember=$remember)"
}

internal data class LearningFormValidation(
    val phoneError: String? = null,
    val passwordError: String? = null,
) {
    val valid: Boolean get() = phoneError == null && passwordError == null
    val firstError: String? get() = phoneError ?: passwordError
}

/**
 * 登录/管理页的完整不可变状态。`status` 与 `formIssue` 均为推导属性：
 *  - 有阶段 → Authorizing / AwaitingVerification；
 *  - 否则有错误 → Error；
 *  - 否则 connected && reauthRequired → ReauthRequired；connected → Connected；
 *  - 否则已保存密码 → SavedCredentials；否则 SignedOut。
 */
internal data class LearningAccountState(
    val credentials: LearningCredentials = LearningCredentials(),
    val session: LearningSession = LearningSession(),
    val form: LearningAccountForm = LearningAccountForm(),
    val phase: LearningAuthPhase = LearningAuthPhase.Idle,
    /** 最近一次失败/取消/超时的用户可见文案；下次动作或 dismissError 清除。 */
    val error: String? = null,
    /** 成功等非致命提示；下次动作或 dismissNotice 清除。 */
    val notice: String? = null,
) {
    val status: LearningAccountStatus
        get() = when {
            phase == LearningAuthPhase.Verifying -> LearningAccountStatus.AwaitingVerification
            phase == LearningAuthPhase.Authorizing -> LearningAccountStatus.Authorizing
            error != null -> LearningAccountStatus.Error
            session.connected && session.reauthRequired -> LearningAccountStatus.ReauthRequired
            session.connected -> LearningAccountStatus.Connected
            credentials.saved -> LearningAccountStatus.SavedCredentials
            else -> LearningAccountStatus.SignedOut
        }

    val busy: Boolean get() = phase != LearningAuthPhase.Idle
    val verifying: Boolean get() = phase == LearningAuthPhase.Verifying

    /** 表单内可显示的当前错误；无错误时为 null。 */
    val formIssue: String? get() = error

    /** 设置页「记住密码」开关状态。 */
    val rememberChecked: Boolean get() = credentials.settingsRemember
}
