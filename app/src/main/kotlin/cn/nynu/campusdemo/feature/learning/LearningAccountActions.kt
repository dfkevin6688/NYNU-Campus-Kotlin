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
internal interface LearningCredentialStore {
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
internal interface LearningAuthGateway {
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
internal interface LearningAuthSink {
    /** 官方验证面板显示/隐藏（`AccountSync.Host.showLearningVerification`）。 */
    fun verification(visible: Boolean)

    /** 官方流程完成/失败/取消/超时；一张票据只接受第一次回调。 */
    fun complete(outcome: LearningAuthOutcome)
}

/** 一次显式登录请求（密码只在交给宿主端口时存在，不进入 state，`toString` 脱敏）。 */
internal data class LearningLoginRequest(
    val phone: String,
    val password: String,
    val remember: Boolean,
) {
    override fun toString(): String =
        "LearningLoginRequest(phone=***, password=***, remember=$remember)"
}

/** 宿主对官方 `AccountSync` 结果的归类。 */
internal sealed interface LearningAuthOutcome {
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
internal enum class LearningAccountRejection {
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

internal sealed interface LearningAccountResult {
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

/**
 * 登录/管理状态机。动作同步执行并加锁；`state` 可跨线程读取。宿主回调可来自任意线程，
 * 但不得在 `start()`/`cancel()` 内阻塞等待另一个线程回调，否则会与本模块锁互相等待。
 */
internal class LearningAccountMachine(
    private val gateway: LearningAuthGateway,
    private val store: LearningCredentialStore,
    session: LearningSession = LearningSession(),
) {
    @Volatile
    var state: LearningAccountState = initialState(store, session)
        private set

    private var sequence = 0L
    private var active: ActiveRun? = null

    // ---------------------------------------------------------------- 表单

    @Synchronized
    fun editPhone(value: String): LearningAccountResult = editForm { it.copy(phone = value) }

    /** 编辑密码；`toString` 始终脱敏，提交时即从 state 清除。 */
    @Synchronized
    fun editPassword(value: String): LearningAccountResult = editForm { it.copy(password = value) }

    /** 表单内「记住密码」勾选；只影响本次 `submit` 的 remember，不直接改 vault。 */
    @Synchronized
    fun setFormRemember(enabled: Boolean): LearningAccountResult = editForm { it.copy(remember = enabled) }

    private fun editForm(change: (LearningAccountForm) -> LearningAccountForm): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        val form = change(current.form)
        if (form == current.form) return LearningAccountResult.Applied(current)
        state = current.copy(form = form, notice = null)
        return LearningAccountResult.Applied(state)
    }

    // ---------------------------------------------------------------- 登录

    /**
     * 提交手机号 + 密码登录。前置：空闲；手机号 trim 后非空且长度 ≤128；密码非空且 ≤256。
     * 提交时清空 state 中的密码、清除旧错误/提示并进入 Authorizing；宿主拒绝启动时回滚（含密码）。
     */
    @Synchronized
    fun submit(): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        val validation = current.form.validate()
        if (!validation.valid) return reject(current, LearningAccountRejection.InvalidInput, validation.firstError)
        val request = LearningLoginRequest(
            phone = current.form.phone.trim(),
            password = current.form.password,
            remember = current.form.remember,
        )
        val run = ActiveRun(++sequence, request.remember)
        active = run
        state = current.copy(
            form = current.form.copy(password = ""),
            phase = LearningAuthPhase.Authorizing,
            error = null,
            notice = null,
        )
        val started = attempt { gateway.start(request, run) }
        if (!started && active === run) {
            active = null
            state = current
            return reject(current, LearningAccountRejection.HostRefused, "无法启动学习通登录，请重试")
        }
        return LearningAccountResult.Applied(state)
    }

    /**
     * 取消官方验证（只在验证面板可见/可见阶段有效）。`gateway.cancel()` 返回 false → 状态不变并拒绝；
     * 返回 true 且宿主未同步回填时，按「已取消验证」本地收尾并忽略迟到回调；取消不置 `reauthRequired`。
     */
    @Synchronized
    fun cancelVerification(): LearningAccountResult {
        val current = state
        val run = active
        if (run == null || current.phase != LearningAuthPhase.Verifying) {
            return reject(current, LearningAccountRejection.NotAvailable, "当前没有可取消的验证")
        }
        val cancelled = attempt { gateway.cancel() }
        if (!cancelled) {
            return if (active !== run) {
                LearningAccountResult.Applied(state) // 取消过程中宿主已同步完成
            } else {
                reject(current, LearningAccountRejection.CancelUnavailable, "当前无法取消验证")
            }
        }
        if (active === run) {
            active = null
            state = state.copy(
                phase = LearningAuthPhase.Idle,
                credentials = readCredentials(store, state.credentials),
                error = "已取消验证",
                notice = null,
            )
        }
        return LearningAccountResult.Applied(state)
    }

    // ---------------------------------------------------------------- 凭据设置

    /**
     * 设置页「记住密码」开关：开 → `store.enableRemember()`（未保存时仅记录待保存偏好）；
     * 关 → `store.clear()`（清密码、自动续登与记住偏好）。已是目标状态时幂等返回当前状态。
     */
    @Synchronized
    fun setRemember(enabled: Boolean): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (enabled == current.credentials.settingsRemember) return LearningAccountResult.Applied(current)
        if (enabled) {
            if (!attempt { store.enableRemember() }) {
                return reject(current, LearningAccountRejection.StoreFailed, "无法开启密码保存，请重试")
            }
        } else if (!attempt { store.clear() }) {
            return reject(current, LearningAccountRejection.StoreFailed, "无法清除已保存的密码，请重试")
        }
        val credentials = readCredentials(store, current.credentials)
        state = current.copy(
            credentials = credentials,
            form = current.form.copy(remember = credentials.settingsRemember),
            error = null,
            notice = null,
        )
        return LearningAccountResult.Applied(state)
    }

    /**
     * 自动续登开关：只有已保存密码时可开启（否则 `NotAvailable`）；关闭总是允许。
     * 只改开关，实际续登仍由宿主在打开服务时用官方 `AccountSync` 完成。
     */
    @Synchronized
    fun setAutoRenew(enabled: Boolean): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (enabled == current.credentials.autoRenew) return LearningAccountResult.Applied(current)
        if (enabled && !current.credentials.canAutoRenew) {
            return reject(current, LearningAccountRejection.NotAvailable, "请先记住密码并成功登录后再开启自动续登")
        }
        if (!attempt { store.setAutoRenew(enabled) }) {
            return reject(current, LearningAccountRejection.StoreFailed, "无法更新自动续登设置，请重试")
        }
        val credentials = readCredentials(store, current.credentials)
        state = current.copy(credentials = credentials, error = null, notice = null)
        return LearningAccountResult.Applied(state)
    }

    /**
     * 忘记已保存密码（保留记住偏好，下次密码登录成功后重新保存）；未保存时幂等无操作。
     * 不清会话/缓存：会话仍有效时状态保持 Connected。
     */
    @Synchronized
    fun forgetPassword(): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (!current.credentials.saved) return LearningAccountResult.Applied(current)
        if (!attempt { store.forgetPassword() }) {
            return reject(current, LearningAccountRejection.StoreFailed, "无法清除已保存的密码，请重试")
        }
        val credentials = readCredentials(store, current.credentials)
        state = current.copy(
            credentials = credentials,
            form = current.form.copy(remember = credentials.settingsRemember),
            error = null,
            notice = null,
        )
        return LearningAccountResult.Applied(state)
    }

    /** 清除全部本机凭据（密码、自动续登、记住偏好）；不清会话/缓存。无凭据时幂等无操作。 */
    @Synchronized
    fun clearCredentials(): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (!current.credentials.settingsRemember && !current.credentials.autoRenew) {
            return LearningAccountResult.Applied(current)
        }
        if (!attempt { store.clear() }) {
            return reject(current, LearningAccountRejection.StoreFailed, "无法清除已保存的密码，请重试")
        }
        val credentials = readCredentials(store, current.credentials)
        state = current.copy(
            credentials = credentials,
            form = current.form.copy(remember = credentials.settingsRemember),
            error = null,
            notice = null,
        )
        return LearningAccountResult.Applied(state)
    }

    // ---------------------------------------------------------------- 提示/宿主事实

    /** 清除错误（回到基础状态）；空闲时幂等。 */
    @Synchronized
    fun dismissError(): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (current.error == null) return LearningAccountResult.Applied(current)
        state = current.copy(error = null)
        return LearningAccountResult.Applied(state)
    }

    /** 清除提示；空闲时幂等。 */
    @Synchronized
    fun dismissNotice(): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (current.notice == null) return LearningAccountResult.Applied(current)
        state = current.copy(notice = null)
        return LearningAccountResult.Applied(state)
    }

    /** 宿主确认的提示（如「刷新登录状态」结果）；清除错误，保留会话与凭据事实。进行中拒绝。 */
    @Synchronized
    fun showNotice(message: String): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        state = current.copy(notice = message, error = null)
        return LearningAccountResult.Applied(state)
    }

    /** 宿主回填 native 缓存/会话事实（如前台同步标记需要重新登录、外部退出清空缓存）；进行中拒绝。 */
    @Synchronized
    fun updateSession(session: LearningSession): LearningAccountResult {
        val current = state
        if (current.busy) return reject(current, LearningAccountRejection.Busy, BUSY)
        if (session == current.session) return LearningAccountResult.Applied(current)
        state = current.copy(session = session)
        return LearningAccountResult.Applied(state)
    }

    // ---------------------------------------------------------------- 宿主回调

    @Synchronized
    private fun onVerification(runId: Long, visible: Boolean) {
        val run = active
        if (run == null || run.id != runId) return
        if (visible) {
            if (state.phase == LearningAuthPhase.Verifying) return
            state = state.copy(phase = LearningAuthPhase.Verifying, error = null, notice = null)
        } else {
            if (state.phase != LearningAuthPhase.Verifying) return
            state = state.copy(phase = LearningAuthPhase.Authorizing, notice = null)
        }
    }

    /**
     * 官方结果回填：只接受当前票据第一次回调。成功 → 已连接并清 `reauthRequired`、采用 `syncedAt`、回读凭据；
     * 登录成功但请求未记住密码时，清除本机旧的已保存密码（与「不记住」一致）；`remembered === false` 给提示。
     * 失败/取消/超时 → 写入错误；仅 `Failed(reauthRequired=true)` 置 `session.reauthRequired`。
     * 错误/取消/超时不清会话或缓存；所有结果都重新读取 `store.load()`。
     */
    @Synchronized
    private fun onComplete(runId: Long, outcome: LearningAuthOutcome) {
        val run = active
        if (run == null || run.id != runId) return
        active = null
        val current = state
        var credentials = readCredentials(store, current.credentials)
        var session = current.session
        var error: String? = null
        var notice: String? = null
        var form = current.form
        when (outcome) {
            is LearningAuthOutcome.Success -> {
                // 本次不记住，或记住但新密码未保存成功：清掉本机旧密码，避免旧账号凭据在新登录后残留。
                if ((!run.remember || outcome.remembered == false) &&
                    (credentials.saved || credentials.remember || credentials.autoRenew)
                ) {
                    if (attempt { store.clear() }) {
                        credentials = readCredentials(store, credentials)
                    } else if (!run.remember) {
                        notice = "登录成功，但未能清除本机旧密码"
                    } else {
                        notice = "登录成功，但未能清除旧密码"
                    }
                }
                if (notice == null) {
                    notice = if (outcome.remembered == false) "登录成功，但本次没有保存密码" else "登录成功"
                }
                session = session.copy(
                    connected = true,
                    reauthRequired = false,
                    lastSyncedAt = outcome.syncedAt?.takeIf { it > 0 } ?: session.lastSyncedAt,
                )
                form = form.copy(password = "", remember = credentials.settingsRemember)
            }
            is LearningAuthOutcome.Failed -> {
                error = outcome.message.trim().ifEmpty { "登录失败，请重试" }
                if (outcome.reauthRequired) session = session.copy(reauthRequired = true)
            }
            is LearningAuthOutcome.Cancelled -> {
                error = outcome.message.trim().ifEmpty { "已取消验证" }
            }
            is LearningAuthOutcome.TimedOut -> {
                error = outcome.message.trim().ifEmpty { "验证超时，请重试" }
            }
        }
        state = current.copy(
            phase = LearningAuthPhase.Idle,
            credentials = credentials,
            session = session,
            form = form,
            error = error,
            notice = notice,
        )
    }

    // ---------------------------------------------------------------- 内部

    private inner class ActiveRun(
        val id: Long,
        val remember: Boolean,
    ) : LearningAuthSink {
        override fun verification(visible: Boolean) = onVerification(id, visible)
        override fun complete(outcome: LearningAuthOutcome) = onComplete(id, outcome)
    }

    private fun reject(
        current: LearningAccountState,
        reason: LearningAccountRejection,
        message: String?,
    ): LearningAccountResult.Rejected = LearningAccountResult.Rejected(current, reason, message)

    private companion object {
        const val BUSY = "登录流程进行中，请稍候"

        fun initialState(store: LearningCredentialStore, session: LearningSession): LearningAccountState {
            val credentials = readCredentials(store, LearningCredentials())
            return LearningAccountState(
                credentials = credentials,
                session = session,
                form = LearningAccountForm(remember = credentials.settingsRemember),
            )
        }

        fun readCredentials(
            store: LearningCredentialStore,
            fallback: LearningCredentials,
        ): LearningCredentials = try {
            store.load()
        } catch (_: Exception) {
            fallback
        }

        fun attempt(work: () -> Boolean): Boolean = try {
            work()
        } catch (_: Exception) {
            false
        }
    }
}
