package cn.nynu.campusdemo.feature.learning

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.FakeGateway

/**
 * 学习通登录/管理最小状态机的核心合成测试：合成手机号/密码 + 假 Gateway/Fake Vault，无网络、无真实凭据。
 * 覆盖：校验与提交防重复、记住/续登/忘记/清除、官方验证阶段、成功/失败/取消/超时、宿主回填与回滚、密码脱敏。
 */
class LearningAccountTest {
    private val phone = "13800000000" // 合成值
    private val secret = "synthetic-secret-42" // 合成值
    private val syncedAt = 1_700_000_000_000L

    /** 镜像 LearningVault 行为的假凭据库（enableRemember/setAuto/forgetPassword/forget 语义与 LearningVault.kt 一致）。 */
    private class FakeStore : LearningCredentialStore {
        var saved = false
        var remember = false
        var autoRenew = false
        var failEnable = false
        var failAutoRenew = false
        var failForgetPassword = false
        var failClear = false
        var enableCalls = 0
        var autoCalls = 0
        var forgetPasswordCalls = 0
        var clearCalls = 0

        /** 模拟官方 AccountSync.completeCredentialSignIn 成功保存密码（LearningVault.save 会同时开启自动续登）。 */
        fun savedByOfficial() {
            saved = true
            remember = false
            autoRenew = true
        }

        @Synchronized
        override fun load() = LearningCredentials(saved = saved, remember = remember, autoRenew = saved && autoRenew)

        @Synchronized
        override fun enableRemember(): Boolean {
            enableCalls++
            if (failEnable) return false
            if (saved) autoRenew = true else remember = true
            return true
        }

        @Synchronized
        override fun setAutoRenew(enabled: Boolean): Boolean {
            autoCalls++
            if (failAutoRenew) return false
            if (enabled && !saved) return false
            autoRenew = enabled
            return true
        }

        @Synchronized
        override fun forgetPassword(): Boolean {
            forgetPasswordCalls++
            if (failForgetPassword) return false
            saved = false
            autoRenew = false
            remember = true
            return true
        }

        @Synchronized
        override fun clear(): Boolean {
            clearCalls++
            if (failClear) return false
            saved = false
            autoRenew = false
            remember = false
            return true
        }
    }

    /** 记录官方请求并允许按任意顺序回填验证/完成/取消的假端口。 */
    private class FakeGateway : LearningAuthGateway {
        data class Start(val request: LearningLoginRequest, val sink: LearningAuthSink)

        private val items = Collections.synchronizedList(mutableListOf<Start>())
        val starts: List<Start> get() = items

        @Volatile var refuseNext = false
        @Volatile var throwOnStart = false
        @Volatile var completeOnStart: LearningAuthOutcome? = null
        @Volatile var cancelResult = false
        @Volatile var completeOnCancel: LearningAuthOutcome? = null
        @Volatile var cancelCalls = 0

        @Synchronized
        override fun start(request: LearningLoginRequest, sink: LearningAuthSink): Boolean {
            if (throwOnStart) throw IllegalStateException("synthetic gateway failure")
            if (refuseNext) {
                refuseNext = false
                return false
            }
            items += Start(request, sink)
            completeOnStart?.let { sink.complete(it) }
            return true
        }

        @Synchronized
        override fun cancel(): Boolean {
            cancelCalls++
            if (!cancelResult) return false
            completeOnCancel?.let { outcome -> items.lastOrNull()?.sink?.complete(outcome) }
            return true
        }

        fun last(): Start = items.last()
        fun verify(visible: Boolean) = last().sink.verification(visible)
        fun complete(outcome: LearningAuthOutcome) = last().sink.complete(outcome)
    }

    private fun machine(
        store: FakeStore = FakeStore(),
        gateway: FakeGateway = FakeGateway(),
        session: LearningSession = LearningSession(),
    ) = LearningAccountMachine(gateway, store, session)

    private fun applied(result: LearningAccountResult): LearningAccountState {
        assertTrue("expected Applied but got $result", result is LearningAccountResult.Applied)
        return (result as LearningAccountResult.Applied).state
    }

    private fun rejected(
        result: LearningAccountResult,
        reason: LearningAccountRejection,
    ): LearningAccountResult.Rejected {
        assertTrue("expected Rejected($reason) but got $result", result is LearningAccountResult.Rejected)
        val rejected = result as LearningAccountResult.Rejected
        assertEquals(reason, rejected.reason)
        return rejected
    }

    private fun fill(
        machine: LearningAccountMachine,
        phone: String = this.phone,
        secret: String = this.secret,
        remember: Boolean = false,
    ) {
        applied(machine.editPhone(phone))
        applied(machine.editPassword(secret))
        applied(machine.setFormRemember(remember))
    }

    /** 1. 校验边界、提交清密码/防重复、忙碌拒绝、toString 脱敏。 */
    @Test
    fun validationBusyGuardAndPasswordHygiene() {
        val gateway = FakeGateway()
        val m = machine(gateway = gateway)
        assertFalse("新装默认不勾选记住密码", m.state.form.remember)
        assertFalse(m.state.rememberChecked)

        assertEquals("请输入手机号", rejected(m.submit(), LearningAccountRejection.InvalidInput).message)
        applied(m.editPhone("1".repeat(129)))
        applied(m.editPassword("x"))
        assertEquals("手机号不能超过 128 个字符", rejected(m.submit(), LearningAccountRejection.InvalidInput).message)
        applied(m.editPhone("   "))
        assertEquals("请输入手机号", rejected(m.submit(), LearningAccountRejection.InvalidInput).message)
        applied(m.editPhone(phone))
        applied(m.editPassword(""))
        assertEquals("请输入密码", rejected(m.submit(), LearningAccountRejection.InvalidInput).message)
        applied(m.editPassword("x".repeat(257)))
        assertEquals("密码不能超过 256 个字符", rejected(m.submit(), LearningAccountRejection.InvalidInput).message)
        assertTrue("校验失败不启动官方流程", gateway.starts.isEmpty())

        // 合法输入：账号 trim、密码原样提交（不 trim）；提交后 state 立即清除密码且不泄露。
        applied(m.editPhone("  $phone  "))
        applied(m.editPassword("  raw secret  "))
        applied(m.setFormRemember(true))
        assertFalse(m.state.toString().contains("raw secret"))
        assertFalse(m.state.toString().contains(phone))
        assertTrue(m.state.toString().contains("password=***"))
        applied(m.submit())
        assertEquals(1, gateway.starts.size)
        val request = gateway.last().request
        assertEquals(phone, request.phone)
        assertEquals("  raw secret  ", request.password)
        assertTrue(request.remember)
        assertEquals("", m.state.form.password)
        assertEquals("  $phone  ", m.state.form.phone)
        assertEquals(LearningAccountStatus.Authorizing, m.state.status)
        assertTrue(m.state.busy)
        for (leak in listOf(phone, "raw secret")) {
            assertFalse(m.state.toString().contains(leak))
            assertFalse(request.toString().contains(leak))
        }
        assertTrue(request.toString().contains("password=***"))

        // 进行中：重复提交与所有修改动作被拒绝，不重复启动，状态不变。
        val running = m.state
        rejected(m.submit(), LearningAccountRejection.Busy)
        rejected(m.editPhone("other"), LearningAccountRejection.Busy)
        rejected(m.editPassword("other"), LearningAccountRejection.Busy)
        rejected(m.setFormRemember(false), LearningAccountRejection.Busy)
        rejected(m.setRemember(false), LearningAccountRejection.Busy)
        rejected(m.setAutoRenew(false), LearningAccountRejection.Busy)
        rejected(m.forgetPassword(), LearningAccountRejection.Busy)
        rejected(m.clearCredentials(), LearningAccountRejection.Busy)
        rejected(m.dismissError(), LearningAccountRejection.Busy)
        rejected(m.dismissNotice(), LearningAccountRejection.Busy)
        rejected(m.updateSession(LearningSession(connected = true)), LearningAccountRejection.Busy)
        rejected(m.cancelVerification(), LearningAccountRejection.NotAvailable)
        assertEquals(running, m.state)
        assertEquals(1, gateway.starts.size)
    }

    /** 2. 记住/自动续登依赖、忘记密码、清除凭据、vault 失败不改变状态。 */
    @Test
    fun rememberAutoRenewAndForgetFollowVaultState() {
        val store = FakeStore()
        val m = machine(store, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        assertEquals(LearningAccountStatus.Connected, m.state.status)

        // 未保存密码不能开启自动续登
        val unavailable = rejected(m.setAutoRenew(true), LearningAccountRejection.NotAvailable)
        assertEquals("请先记住密码并成功登录后再开启自动续登", unavailable.message)
        assertEquals(0, store.autoCalls)

        // 开启记住（尚未保存）：只记录偏好，不改会话
        applied(m.setRemember(true))
        assertEquals(1, store.enableCalls)
        assertTrue(m.state.rememberChecked)
        assertTrue(m.state.form.remember)
        assertFalse(m.state.credentials.saved)
        assertFalse(m.state.credentials.canAutoRenew)
        assertEquals(LearningAccountStatus.Connected, m.state.status)
        applied(m.setRemember(true)) // 幂等
        assertEquals(1, store.enableCalls)
        rejected(m.setAutoRenew(true), LearningAccountRejection.NotAvailable)

        // 已有保存密码（官方保存后重新进入/刷新状态）：自动续登可开/可关
        store.saved = true
        store.autoRenew = false
        store.remember = true
        val savedMachine = machine(store, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        assertTrue(savedMachine.state.credentials.saved)
        assertTrue(savedMachine.state.rememberChecked)
        applied(savedMachine.setAutoRenew(true))
        assertTrue(savedMachine.state.credentials.autoRenew)
        assertTrue(savedMachine.state.credentials.canAutoRenew)
        applied(savedMachine.setAutoRenew(true)) // 幂等
        assertEquals(1, store.autoCalls)
        applied(savedMachine.setAutoRenew(false))
        assertFalse(savedMachine.state.credentials.autoRenew)
        assertEquals(2, store.autoCalls)

        // 关闭记住：清除保存密码、自动续登与偏好
        applied(savedMachine.setRemember(false))
        assertEquals(1, store.clearCalls)
        assertFalse(savedMachine.state.rememberChecked)
        assertFalse(savedMachine.state.form.remember)
        assertFalse(savedMachine.state.credentials.saved)
        applied(savedMachine.setRemember(false)) // 幂等
        assertEquals(1, store.clearCalls)

        // 忘记已保存密码：清密码/自动续登，保留记住偏好；不动会话/缓存
        store.saved = true
        store.autoRenew = true
        store.remember = false
        val forgot = machine(store, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        assertEquals(LearningAccountStatus.SavedCredentials, machine(store).state.status)
        applied(forgot.forgetPassword())
        assertEquals(1, store.forgetPasswordCalls)
        assertFalse(forgot.state.credentials.saved)
        assertFalse(forgot.state.credentials.autoRenew)
        assertTrue(forgot.state.rememberChecked) // remember 标记保留 → 等下次密码登录成功后再保存
        assertTrue(forgot.state.form.remember)
        assertEquals(LearningAccountStatus.Connected, forgot.state.status)
        applied(forgot.forgetPassword()) // 已无保存密码 → 幂等
        assertEquals(1, store.forgetPasswordCalls)

        // vault 失败：StoreFailed，状态不变
        val enableStore = FakeStore().apply { failEnable = true }
        val enableMachine = machine(enableStore)
        val beforeEnable = enableMachine.state
        val enableFail = rejected(enableMachine.setRemember(true), LearningAccountRejection.StoreFailed)
        assertEquals("无法开启密码保存，请重试", enableFail.message)
        assertEquals(beforeEnable, enableMachine.state)

        val clearStore = FakeStore().apply { saved = true; failClear = true }
        val clearMachine = machine(clearStore)
        val beforeClear = clearMachine.state
        val clearFail = rejected(clearMachine.setRemember(false), LearningAccountRejection.StoreFailed)
        assertEquals("无法清除已保存的密码，请重试", clearFail.message)
        assertEquals(beforeClear, clearMachine.state)

        val autoStore = FakeStore().apply { saved = true; failAutoRenew = true }
        val autoMachine = machine(autoStore)
        val beforeAuto = autoMachine.state
        val autoFail = rejected(autoMachine.setAutoRenew(true), LearningAccountRejection.StoreFailed)
        assertEquals("无法更新自动续登设置，请重试", autoFail.message)
        assertEquals(beforeAuto, autoMachine.state)
    }

    /** 3. 官方验证阶段 + 成功（含 remembered=false 与“不记住时清旧密码”）。 */
    @Test
    fun officialVerificationLifecycleAndSuccessOutcomes() {
        // 需官方验证 → 待验证 → 隐藏面板继续 → 成功
        val store = FakeStore()
        val gateway = FakeGateway()
        val m = machine(store, gateway)
        fill(m, remember = true)
        applied(m.submit())
        gateway.verify(true)
        assertEquals(LearningAccountStatus.AwaitingVerification, m.state.status)
        assertTrue(m.state.verifying)
        assertNull(m.state.error)
        gateway.verify(true) // 重复信号幂等
        assertEquals(LearningAccountStatus.AwaitingVerification, m.state.status)
        gateway.verify(false)
        assertEquals(LearningAccountStatus.Authorizing, m.state.status)
        assertFalse(m.state.verifying)
        // 官方 AccountSync 保存密码，宿主回填 remembered/syncedAt
        store.savedByOfficial()
        gateway.complete(LearningAuthOutcome.Success(remembered = true, syncedAt = syncedAt))
        assertEquals(LearningAccountStatus.Connected, m.state.status)
        assertTrue(m.state.session.connected)
        assertFalse(m.state.session.reauthRequired)
        assertEquals(syncedAt, m.state.session.lastSyncedAt)
        assertTrue(m.state.credentials.saved)
        assertTrue(m.state.credentials.autoRenew)
        assertTrue(m.state.rememberChecked)
        assertTrue(m.state.form.remember)
        assertEquals("", m.state.form.password)
        assertEquals("登录成功", m.state.notice)
        assertNull(m.state.error)
        assertNull(m.state.formIssue)
        // 迟到/重复完成忽略
        gateway.last().sink.complete(LearningAuthOutcome.Failed("迟到", reauthRequired = true))
        assertEquals(LearningAccountStatus.Connected, m.state.status)
        assertNull(m.state.error)

        // remembered=false：登录成功但本次没保存密码
        val store2 = FakeStore()
        val gateway2 = FakeGateway()
        val m2 = machine(store2, gateway2)
        fill(m2, remember = true)
        applied(m2.submit())
        gateway2.complete(LearningAuthOutcome.Success(remembered = false, syncedAt = syncedAt))
        assertEquals(LearningAccountStatus.Connected, m2.state.status)
        assertEquals("登录成功，但本次没有保存密码", m2.state.notice)
        assertFalse(m2.state.credentials.saved)
        assertFalse(m2.state.form.remember)

        // 本次明确不记住密码：成功后清掉本机旧的保存密码
        val store3 = FakeStore().apply {
            saved = true
            autoRenew = true
            remember = false
        }
        val gateway3 = FakeGateway()
        val m3 = machine(store3, gateway3)
        assertEquals(LearningAccountStatus.SavedCredentials, m3.state.status)
        fill(m3, remember = false)
        applied(m3.submit())
        assertFalse(gateway3.last().request.remember)
        gateway3.complete(LearningAuthOutcome.Success(remembered = null, syncedAt = syncedAt))
        assertEquals(1, store3.clearCalls)
        assertFalse(m3.state.credentials.saved)
        assertFalse(m3.state.credentials.autoRenew)
        assertFalse(m3.state.rememberChecked)
        assertFalse(m3.state.form.remember)
        assertEquals(LearningAccountStatus.Connected, m3.state.status)
        assertEquals("登录成功", m3.state.notice)
    }

    /** 3b. 记住新密码但保存失败时，同样清掉本机旧账号密码，避免旧凭据在换号后残留。 */
    @Test
    fun rememberedSaveFailureClearsOldAccountCredential() {
        val store = FakeStore().apply {
            saved = true
            autoRenew = true
            remember = true
        }
        val gateway = FakeGateway()
        val m = machine(store, gateway)
        fill(m, phone = "13900000001", remember = true)
        applied(m.submit())
        assertTrue(gateway.last().request.remember)
        gateway.complete(LearningAuthOutcome.Success(remembered = false, syncedAt = syncedAt))
        assertEquals(1, store.clearCalls)
        assertFalse(store.saved)
        assertFalse(store.autoRenew)
        assertEquals("登录成功，但本次没有保存密码", m.state.notice)
        assertEquals(LearningAccountStatus.Connected, m.state.status)
    }

    /** 3c. 不记住且清除旧密码失败：失败可重试，重试成功后恢复无凭据状态。 */
    @Test
    fun failedOldCredentialClearRemainsRecoverable() {
        val store = FakeStore().apply {
            saved = true
            autoRenew = true
            failClear = true
        }
        val gateway = FakeGateway()
        val m = machine(store, gateway)
        fill(m, remember = false)
        applied(m.submit())
        gateway.complete(LearningAuthOutcome.Success(remembered = null, syncedAt = syncedAt))
        assertEquals(1, store.clearCalls)
        assertTrue(store.saved)
        assertEquals("登录成功，但未能清除本机旧密码", m.state.notice)
        store.failClear = false
        applied(m.clearCredentials())
        assertFalse(store.saved)
        assertFalse(m.state.credentials.saved)
        assertEquals(2, store.clearCalls)
    }

    /** 4. 取消验证（本地收尾/宿主回填/不可取消）与超时：都是错误，不强制重新登录。 */
    @Test
    fun cancelAndTimeoutAreErrorsWithoutForcingReauth() {
        // gateway.cancel 返回 true 但未回调 → 模块本地收尾并忽略迟到回调
        val gateway = FakeGateway().apply { cancelResult = true }
        val m = machine(gateway = gateway, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        fill(m)
        applied(m.submit())
        rejected(m.cancelVerification(), LearningAccountRejection.NotAvailable) // 验证面板尚未出现
        assertEquals(0, gateway.cancelCalls)
        gateway.verify(true)
        assertEquals(LearningAccountStatus.AwaitingVerification, m.state.status)
        applied(m.cancelVerification())
        assertEquals(1, gateway.cancelCalls)
        assertEquals(LearningAccountStatus.Error, m.state.status)
        assertEquals("已取消验证", m.state.error)
        assertTrue(m.state.session.connected)
        assertFalse(m.state.session.reauthRequired)
        assertEquals(syncedAt, m.state.session.lastSyncedAt)
        assertFalse(m.state.busy)
        rejected(m.cancelVerification(), LearningAccountRejection.NotAvailable)
        gateway.last().sink.complete(LearningAuthOutcome.Success(syncedAt = syncedAt)) // 迟到完成忽略
        assertEquals(LearningAccountStatus.Error, m.state.status)
        applied(m.dismissError())
        assertEquals(LearningAccountStatus.Connected, m.state.status)

        // 宿主同步回填 Cancelled：保留宿主文案
        val gateway2 = FakeGateway().apply {
            cancelResult = true
            completeOnCancel = LearningAuthOutcome.Cancelled("用户取消了验证")
        }
        val m2 = machine(gateway = gateway2, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        fill(m2)
        applied(m2.submit())
        gateway2.verify(true)
        applied(m2.cancelVerification())
        assertEquals("用户取消了验证", m2.state.error)
        assertFalse(m2.state.session.reauthRequired)
        assertFalse(m2.state.busy)

        // gateway.cancel 返回 false → 状态不变、仍是等待验证
        val gateway3 = FakeGateway().apply { cancelResult = false }
        val m3 = machine(gateway = gateway3)
        fill(m3)
        applied(m3.submit())
        gateway3.verify(true)
        val waiting = m3.state
        val unavailable = rejected(m3.cancelVerification(), LearningAccountRejection.CancelUnavailable)
        assertEquals("当前无法取消验证", unavailable.message)
        assertEquals(waiting, m3.state)
        assertEquals(LearningAccountStatus.AwaitingVerification, m3.state.status)

        // 验证超时：错误，不置 reauthRequired；清除错误后回到原连接状态
        val gateway4 = FakeGateway()
        val m4 = machine(gateway = gateway4, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        fill(m4)
        applied(m4.submit())
        gateway4.verify(true)
        gateway4.complete(LearningAuthOutcome.TimedOut())
        assertEquals(LearningAccountStatus.Error, m4.state.status)
        assertEquals("验证超时，请重试", m4.state.error)
        assertTrue(m4.state.session.connected)
        assertFalse(m4.state.session.reauthRequired)
        applied(m4.dismissError())
        assertEquals(LearningAccountStatus.Connected, m4.state.status)
        assertEquals(syncedAt, m4.state.session.lastSyncedAt)
    }

    /** 5. 失败归类（需要重新登录 vs 普通失败）、清除错误、宿主会话回填、空错误文案回退。 */
    @Test
    fun failuresReauthRequiredAndSessionFactUpdates() {
        // 需要重新登录：错误优先展示；清除错误后回到 ReauthRequired；缓存/同步时间保留
        val gateway = FakeGateway()
        val m = machine(gateway = gateway, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        fill(m)
        applied(m.submit())
        gateway.complete(LearningAuthOutcome.Failed("密码错误，请重新登录", reauthRequired = true))
        assertEquals(LearningAccountStatus.Error, m.state.status)
        assertEquals("密码错误，请重新登录", m.state.error)
        assertEquals("密码错误，请重新登录", m.state.formIssue)
        assertTrue(m.state.session.connected)
        assertTrue(m.state.session.reauthRequired)
        assertEquals(syncedAt, m.state.session.lastSyncedAt)
        assertNull(m.state.notice)
        applied(m.dismissError())
        assertEquals(LearningAccountStatus.ReauthRequired, m.state.status)
        assertNull(m.state.formIssue)

        // 普通失败（网络等）：不置 reauthRequired；清除错误后回到 Connected
        val gateway2 = FakeGateway()
        val m2 = machine(gateway = gateway2, session = LearningSession(connected = true, lastSyncedAt = syncedAt))
        fill(m2)
        applied(m2.submit())
        gateway2.complete(LearningAuthOutcome.Failed("网络连接失败，请重试", reauthRequired = false))
        assertEquals(LearningAccountStatus.Error, m2.state.status)
        assertEquals("网络连接失败，请重试", m2.state.error)
        assertFalse(m2.state.session.reauthRequired)
        assertTrue(m2.state.session.connected)
        applied(m2.dismissError())
        assertEquals(LearningAccountStatus.Connected, m2.state.status)

        // 宿主回填 native 缓存变化；进行中拒绝
        applied(m2.updateSession(LearningSession(connected = true, reauthRequired = true, lastSyncedAt = syncedAt)))
        assertEquals(LearningAccountStatus.ReauthRequired, m2.state.status)
        applied(m2.updateSession(m2.state.session)) // 幂等
        applied(m2.updateSession(LearningSession(connected = true, lastSyncedAt = syncedAt)))
        assertEquals(LearningAccountStatus.Connected, m2.state.status)
        fill(m2, remember = true)
        applied(m2.submit())
        rejected(m2.updateSession(LearningSession()), LearningAccountRejection.Busy)
        // 空失败文案回退
        gateway2.complete(LearningAuthOutcome.Failed("   ", reauthRequired = false))
        assertEquals("登录失败，请重试", m2.state.error)
    }

    /** 6. 宿主拒绝/异常回滚、start 内同步完成、迟到回调、并发提交只启动一次。 */
    @Test
    fun hostRefusalSynchronousCompletionStaleCallbacksAndConcurrentSubmit() {
        // 宿主拒绝启动：回滚到提交前（密码仍在），随后可重试
        val gateway = FakeGateway().apply { refuseNext = true }
        val m = machine(gateway = gateway)
        fill(m)
        val before = m.state
        val refused = rejected(m.submit(), LearningAccountRejection.HostRefused)
        assertEquals("无法启动学习通登录，请重试", refused.message)
        assertEquals(before, m.state)
        assertEquals(secret, m.state.form.password)
        assertEquals(LearningAccountStatus.SignedOut, m.state.status)
        assertTrue(gateway.starts.isEmpty())
        applied(m.submit())
        assertEquals(1, gateway.starts.size)

        // gateway.start 抛异常同样回滚
        val throwing = FakeGateway().apply { throwOnStart = true }
        val mThrow = machine(gateway = throwing)
        fill(mThrow)
        val beforeThrow = mThrow.state
        rejected(mThrow.submit(), LearningAccountRejection.HostRefused)
        assertEquals(beforeThrow, mThrow.state)
        assertTrue(throwing.starts.isEmpty())

        // start 内同步完成：提交返回即为成功状态；之后迟到回调忽略
        val store2 = FakeStore().apply { savedByOfficial() }
        val gateway2 = FakeGateway().apply {
            completeOnStart = LearningAuthOutcome.Success(remembered = true, syncedAt = syncedAt)
        }
        val m2 = machine(store2, gateway2)
        fill(m2, remember = true)
        val result = applied(m2.submit())
        assertEquals(LearningAccountStatus.Connected, result.status)
        assertTrue(m2.state.session.connected)
        assertEquals(syncedAt, m2.state.session.lastSyncedAt)
        assertFalse(m2.state.busy)
        gateway2.last().sink.verification(true)
        gateway2.last().sink.complete(LearningAuthOutcome.Failed("迟到", reauthRequired = true))
        assertEquals(LearningAccountStatus.Connected, m2.state.status)
        assertNull(m2.state.error)

        // 并发提交：只有一个真正启动官方流程，其余 Busy
        val gateway3 = FakeGateway()
        val m3 = machine(gateway = gateway3)
        fill(m3)
        val threads = 8
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        val results = Collections.synchronizedList(mutableListOf<LearningAccountResult>())
        try {
            repeat(threads) {
                pool.execute {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    results += m3.submit()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(threads, results.size)
        assertEquals(1, results.count { it is LearningAccountResult.Applied })
        assertEquals(
            threads - 1,
            results.count { it is LearningAccountResult.Rejected && it.reason == LearningAccountRejection.Busy },
        )
        assertEquals(1, gateway3.starts.size)
        assertEquals(LearningAccountStatus.Authorizing, m3.state.status)
    }
}
