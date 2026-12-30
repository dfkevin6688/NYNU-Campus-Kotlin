package cn.nynu.campusdemo.feature.learning

/**
 * 登录/管理状态机。动作同步执行并加锁；`state` 可跨线程读取。宿主回调可来自任意线程，
 * 但不得在 `start()`/`cancel()` 内阻塞等待另一个线程回调，否则会与本模块锁互相等待。
 */
class LearningAccountMachine(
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
