package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.testing.TEST_NOON
import cn.nynu.campusdemo.testing.TEST_SETTLING
import cn.nynu.campusdemo.testing.TEST_EARLY
import cn.nynu.campusdemo.testing.areasData
import cn.nynu.campusdemo.testing.readData
import cn.nynu.campusdemo.testing.loginRequiredData
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权读/就绪态与刷新状态机的合成测试（假 gateway + 真实 NativeDormPreference/MeterCache 适配器）。
 * 不联网、不访问真实账号/缓存/设备；覆盖授权成功/失败/过期、无本地授权推断、刷新就绪、幂等/并发、迟到回包、重置代次。
 */
class PowerNativeFlowTest {
    @Test fun todaysSavedBalanceSuppressesEveryAutomaticReadButKeepsManualRefreshUsable() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", TEST_NOON)

        f.flow.start(entryRefresh = true)

        assertTrue(f.gateway.calls.isEmpty())
        assertTrue(f.flow.state.canRefresh)
        assertTrue(f.flow.refresh().accepted)
        assertEquals(1, f.gateway.calls(PowerReadKind.Areas).size)
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason)
        f.gateway.reply(0, data = areasData())
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        f.gateway.reply(data = readData("43", TEST_NOON + 1_000L, "A101"))
        assertEquals(43.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertTrue(f.automaticSuccesses.isEmpty())
    }

    @Test fun foregroundAutomaticSuccessIsRecordedOnlyAfterItsReadingIsSaved() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", TEST_NOON - 24 * 60 * 60 * 1000L)
        f.flow.start(entryRefresh = true)
        f.gateway.reply(data = readData("43", TEST_NOON + 1_000L, "A101"))
        assertEquals(listOf(TEST_NOON + 1_000L), f.automaticSuccesses)

        val failedSave = PowerFixture().apply {
            val selected = bindingOf(bundledBuilding, DormRoom("101", "A101"))
            seedBinding(selected)
            seedReading(selected, "45", TEST_NOON - 24 * 60 * 60 * 1000L)
            failMeterWrites = true
        }
        failedSave.flow.start(entryRefresh = true)
        failedSave.gateway.reply(data = readData("43", TEST_NOON + 1_000L, "A101"))
        assertTrue(failedSave.automaticSuccesses.isEmpty())
        assertEquals(45.0, failedSave.flow.state.ledger!!.last!!.power, 0.0)
    }

    @Test fun queuedLedgerWriteDoesNotAcceptSecondRefreshOrWriteAfterOwnerReset() {
        var commit: (() -> Unit)? = null
        val f = PowerFixture(dispatch = PowerLedgerDispatch { work, done -> commit = { done(work()) } })
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.authorize()
        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(data = readData("31", 2000))
        assertTrue(f.flow.state.readingBusy)
        assertEquals(0, f.meterWrites)
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason)
        f.flow.reset()
        requireNotNull(commit).invoke()
        assertEquals(0, f.meterWrites)
        assertNull(f.flow.state.ledger)
        f.authorize()
        f.flow.refresh()
        f.gateway.reply(data = readData("32", 3000))
        requireNotNull(commit).invoke()
        assertFalse(f.flow.state.readingBusy)
        assertEquals(1, f.meterWrites)
        assertEquals(32.0, f.flow.state.ledger!!.last!!.power, 0.0)
    }

    @Test
    fun entryRefreshUsesCachedReadingAndNeverShowsManualProgress() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.flow.start(entryRefresh = true)
        assertFalse(f.flow.state.showAuthorizationCard)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertTrue(f.flow.state.readingBusy)
        assertFalse(f.flow.state.showManualRefreshProgress)
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason)
        f.flow.start(entryRefresh = true)
        assertEquals(1, f.gateway.calls.size)
        f.gateway.reply(data = readData("42", TEST_NOON + 2_000L, "A101"))
        assertEquals(42.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertFalse(f.flow.state.entryRefreshPending)
        assertTrue(f.flow.refresh().accepted)
        assertTrue(f.flow.state.showManualRefreshProgress)
    }

    @Test
    fun entryKeepsQuietStateAcrossCachedRestoreAndDirectRead() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        // Host initial frame (before flow.start runs): quiet pending, no authorization card.
        val firstFrame = f.flow.state.copy(entryRefreshPending = true)
        assertFalse(firstFrame.showAuthorizationCard)
        f.flow.start(entryRefresh = true)
        // Cached binding/reading are visible immediately; the Unknown/Checking card stays hidden.
        assertEquals(binding.raw, f.flow.state.binding?.raw)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertFalse(f.flow.state.showAuthorizationCard)
        assertTrue(f.flow.state.entryRefreshPending)
        assertFalse(f.flow.state.showManualRefreshProgress)
        f.gateway.reply(data = readData("44", TEST_NOON + 2_000L, "A101"))
        assertFalse(f.flow.state.entryRefreshPending)
    }

    @Test
    fun sameDayCachedBalanceDoesNotShowUnknownAuthorizationGateOnReopen() {
        val f = PowerFixture(now = { TEST_NOON })
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", TEST_NOON)

        f.flow.start(entryRefresh = true)

        assertEquals(0, f.gateway.calls.size) // Today's successful balance satisfies automatic entry.
        assertTrue(f.flow.state.authorization === PowerAuthorization.Unknown)
        assertEquals(45.0, f.flow.state.ledger?.last?.power ?: 0.0, 0.0)
        assertFalse(f.flow.state.showAuthorizationCard)
        assertTrue(f.flow.state.canRefresh) // Explicit refresh still checks official authorization.

        assertTrue(f.flow.refresh().accepted)
        assertEquals(PowerReadKind.Areas, f.gateway.calls.single().request.kind)
        assertTrue(f.flow.state.showAuthorizationCard)
    }

    @Test
    fun entryWithoutSavedRoomStaysQuietUntilFirstAuthorizationReply() {
        val f = PowerFixture()
        f.flow.start(entryRefresh = true)
        assertNull(f.flow.state.binding)
        assertNull(f.flow.state.ledger)
        assertTrue(f.flow.state.entryRefreshPending)
        assertFalse(f.flow.state.showAuthorizationCard)
        f.gateway.reply(0, data = areasData())
        assertFalse(f.flow.state.entryRefreshPending)
        assertFalse(f.flow.state.showAuthorizationCard)
        assertTrue(f.flow.state.canPick)
    }

    @Test
    fun quietEntryKeepsCachedReadingOnNetworkFailureButShowsLoginRequired() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.flow.start(entryRefresh = true)
        f.flow.expire(f.gateway.calls.last().ticket.id)
        assertNull(f.flow.state.issue)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertFalse(f.flow.state.entryRefreshPending)
        f.flow.refresh()
        f.gateway.reply(data = null, issue = "需要重新登录", authRequired = true)
        assertTrue(f.flow.state.showAuthorizationCard)
        assertTrue(f.flow.state.authorization is PowerAuthorization.LoginRequired)
    }

    @Test
    fun quietEntryDoesNotReadWithoutRoomOrOfficialAuthorization() {
        PowerFixture().let { f ->
            f.flow.start(entryRefresh = true)
            f.gateway.reply(0, data = areasData())
            assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
            assertTrue(f.flow.state.canPick)
        }
        PowerFixture().let { f ->
            f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
            f.flow.start(entryRefresh = true)
            f.gateway.reply(0, data = loginRequiredData("需要重新登录"), issue = "需要重新登录")
            assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
            assertTrue(f.flow.state.showAuthorizationCard)
        }
    }

    @Test
    fun cachedBindingAndReadingNeverAuthorizeBeforeOfficialAreasReply() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)

        assertTrue(f.flow.start().accepted)
        assertEquals(1, f.gateway.calls.size)
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason)
        assertEquals(1, f.gateway.calls.size)
        assertEquals(PowerReadKind.Areas, f.gateway.calls.single().request.kind)
        assertTrue(f.flow.state.authorization === PowerAuthorization.Checking)
        assertEquals("甲校区 · 甲1楼 · A101", f.flow.state.roomLabel)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertFalse(f.flow.state.canRefresh)
        assertFalse(f.flow.state.canPick)
        assertTrue(f.states.any { it.authorization === PowerAuthorization.Checking })

        // 本地缓存只用于展示：授权未确认时没有任何余额读/选房请求。
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason)
        assertEquals(PowerRejection.NotAuthorized, f.flow.openSelection().reason)
        assertEquals(1, f.gateway.calls.size)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())

        f.gateway.reply(0, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.state.canRefresh)
        assertTrue(f.flow.state.canPick)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(1, f.gateway.calls.size) // 授权成功本身不自动读余额
        assertEquals(0, f.meterWrites)
    }

    @Test
    fun loginRequiredAuthorizationGuidesExistingOfficialFlowThenRecheckSucceeds() {
        val f = PowerFixture()
        f.flow.start()
        val message = "请先在「我的」登录学校账号并勾选记住密码，电费才能自动查询"
        f.gateway.reply(0, data = loginRequiredData(message), issue = message)

        val auth = f.flow.state.authorization
        assertTrue(auth is PowerAuthorization.LoginRequired)
        assertEquals(message, (auth as PowerAuthorization.LoginRequired).message)
        assertFalse(f.flow.state.canRefresh)
        assertFalse(f.flow.state.canPick)
        assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)
        assertEquals(PowerRejection.NotAuthorized, f.flow.openSelection().reason)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())

        // 走现有官方登录后重新确认：新票据；旧票据不再生效。
        assertTrue(f.flow.checkAuthorization().accepted)
        assertEquals(2, f.gateway.calls.size)
        val oldId = f.gateway.calls[0].ticket.id
        val newId = f.gateway.calls[1].ticket.id
        assertNotEquals(oldId, newId)
        assertTrue(f.flow.state.authorization === PowerAuthorization.Checking)
        f.gateway.replyTo(oldId, data = areasData()) // 旧票据回包忽略
        assertTrue(f.flow.state.authorization === PowerAuthorization.Checking)
        f.gateway.reply(1, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.state.canPick)
    }

    @Test
    fun emptyMalformedBusyAndAutoLoginFailuresNeverAuthorize() {
        run {
            val f = PowerFixture()
            f.flow.start()
            f.gateway.reply(0, data = JSONObject().put("areas", JSONArray()).put("buildings", JSONArray()))
            assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_FORMAT), f.flow.state.authorization)
            assertFalse(f.flow.state.canPick)
            assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)
        }
        run {
            val f = PowerFixture()
            f.flow.start()
            f.gateway.reply(0, data = JSONObject().put("areas", "oops").put("buildings", JSONArray()))
            assertTrue(f.flow.state.authorization is PowerAuthorization.Unavailable)
            assertFalse(f.flow.state.canPick)
            f.gateway.reply(0, data = areasData()) // 重复/迟到回包不改变已完成的失败态
            assertTrue(f.flow.state.authorization is PowerAuthorization.Unavailable)
        }
        run {
            val f = PowerFixture()
            f.flow.start()
            f.gateway.reply(
                0,
                data = JSONObject().put("code", "busy").put("error", "正在同步其他数据，请稍后"),
                issue = "正在同步其他数据，请稍后",
            )
            assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.BUSY), f.flow.state.authorization)
        }
        run {
            val f = PowerFixture()
            f.flow.start()
            f.gateway.reply(
                0,
                data = null,
                issue = "自动登录未完成，请手动登录学校账号后重试",
                authRequired = true,
            )
            val auth = f.flow.state.authorization
            assertTrue(auth is PowerAuthorization.LoginRequired)
            assertEquals("自动登录未完成，请手动登录学校账号后重试", (auth as PowerAuthorization.LoginRequired).message)
        }
        run {
            val f = PowerFixture()
            f.flow.start()
            f.gateway.reply(0, data = null, issue = "电费查询超时，请稍后重试")
            assertTrue(f.flow.state.authorization is PowerAuthorization.Unavailable)
            assertFalse(f.flow.state.canPick)
            assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
        }
    }

    @Test
    fun duplicateAuthorizationChecksAndRefusedGatewayDoNotDispatchExtraReads() {
        val f = PowerFixture()
        assertTrue(f.flow.start().accepted)
        assertEquals(PowerRejection.Busy, f.flow.checkAuthorization().reason)
        assertTrue(f.flow.start().accepted) // start 幂等：确认中不再发第二次
        assertEquals(1, f.gateway.calls.size)
        f.gateway.reply(0, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.start().accepted)
        assertEquals(1, f.gateway.calls.size)

        // 宿主拒绝启动官方读/抛异常：不授权、不崩溃、可重试。
        run {
            val g = PowerFixture()
            g.gateway.accept = false
            assertTrue(g.flow.start().accepted)
            assertEquals(0, g.gateway.calls.size)
            assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_UNAVAILABLE), g.flow.state.authorization)
            assertFalse(g.flow.state.canPick)
        }
        run {
            val g = PowerFixture()
            g.gateway.throwOnStart = true
            assertTrue(g.flow.start().accepted)
            assertEquals(0, g.gateway.calls.size)
            assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_UNAVAILABLE), g.flow.state.authorization)
        }
    }

    @Test
    fun authorizationTimeoutIgnoresLateReplyAndAllowsRetry() {
        val f = PowerFixture()
        f.flow.start()
        val ticket = f.gateway.calls.single().ticket
        assertTrue(ticket.id.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        assertTrue(f.flow.expire(ticket.id).accepted)
        assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_TIMEOUT), f.flow.state.authorization)
        f.gateway.reply(0, data = areasData()) // 超时后的迟到成功回包不能授权
        assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_TIMEOUT), f.flow.state.authorization)
        assertEquals(PowerRejection.NotAvailable, f.flow.expire(ticket.id).reason)
        assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)

        assertTrue(f.flow.checkAuthorization().accepted)
        val retry = f.gateway.calls.last().ticket
        assertNotEquals(ticket.id, retry.id)
        f.gateway.reply(f.gateway.calls.lastIndex, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
    }

    @Test
    fun resetInvalidatesPendingAuthorityAndOldGenerationReplies() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.flow.start()
        val old = f.gateway.calls.single().ticket
        assertEquals(0L, old.generation)

        f.flow.reset()
        assertEquals(PowerNativeState(), f.flow.state)
        f.gateway.reply(0, data = areasData()) // 旧代次回包
        assertEquals(PowerNativeState(), f.flow.state)

        f.flow.start()
        val fresh = f.gateway.calls.last().ticket
        assertEquals(1L, fresh.generation)
        assertNotEquals(old.id, fresh.id)
        assertEquals("甲校区 · 甲1楼 · A101", f.flow.state.roomLabel)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertTrue(f.flow.state.authorization === PowerAuthorization.Checking)
        f.gateway.replyTo(old.id, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Checking)
        f.gateway.reply(f.gateway.calls.lastIndex, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
    }

    @Test
    fun resetDuringRefreshDropsLateReadingAndRestartsFromTheSavedCache() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.authorize()
        assertTrue(f.flow.refresh().accepted)
        val readTicket = f.gateway.calls(PowerReadKind.Read).single().ticket
        f.flow.reset()
        assertEquals(PowerNativeState(), f.flow.state)
        f.gateway.replyTo(readTicket.id, data = readData("99", 5_000L)) // 旧代次读数迟到
        assertEquals(PowerNativeState(), f.flow.state)
        assertEquals(0, f.meterWrites)

        f.flow.start()
        assertEquals(1L, f.gateway.calls.last().ticket.generation)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0)
        f.gateway.reply(f.gateway.calls.lastIndex, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(data = readData("99", 6_000L))
        assertEquals(99.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(1, f.meterWrites)
    }

    @Test
    fun refreshRequiresAuthorizationAndBindingThenIsSingleFlight() {
        val f = PowerFixture()
        assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)
        assertTrue(f.gateway.calls.isEmpty())
        f.authorize()
        assertEquals(PowerRejection.NoRoom, f.flow.refresh().reason)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())

        val g = PowerFixture()
        g.seedBinding(g.bindingOf(g.bundledBuilding, DormRoom("101", "A101")))
        g.authorize()
        assertTrue(g.flow.refresh().accepted)
        val readCall = g.gateway.calls(PowerReadKind.Read).single()
        val params = JSONObject(readCall.request.params())
        assertEquals("read", params.getString("mode"))
        assertEquals("1", params.getString("areaId"))
        assertEquals("10", params.getString("buildId"))
        assertEquals("1", params.getString("compCode"))
        assertEquals("101", params.getString("roomId"))
        assertTrue(g.flow.state.readingBusy)

        // 重复点击：不重复发请求。
        assertEquals(PowerRejection.Busy, g.flow.refresh().reason)
        assertEquals(1, g.gateway.calls(PowerReadKind.Read).size)

        g.gateway.reply(data = readData("45", TEST_NOON + 2_000L, "A101"))
        assertFalse(g.flow.state.readingBusy)
        assertEquals("45.00", powerAmount(g.flow.state.ledger!!.last!!.power))
        assertEquals(1, g.meterWrites)
        assertNull(g.flow.state.issue)
        assertEquals("甲校区 · 甲1楼 · A101", g.flow.state.roomLabel)
        assertTrue(g.flow.state.historyReady)
    }

    @Test
    fun refreshFailureCopyPreservesLastReadingAndNeverWrites() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.authorize()
        val before = f.flow.state.ledger!!

        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(
            data = JSONObject().put("code", "busy").put("error", "正在同步其他数据，请稍后"),
            issue = "正在同步其他数据，请稍后",
        )
        assertEquals("正在同步，请稍后重试", f.flow.state.issue)
        assertSame(before, f.flow.state.ledger)
        assertFalse(f.flow.state.readingBusy)

        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(
            data = JSONObject().put("code", "room_missing").put("error", "房间号不在该楼栋列表中"),
            issue = "房间号不在该楼栋列表中",
        )
        assertEquals("找不到房间，请重新选择宿舍", f.flow.state.issue)
        assertSame(before, f.flow.state.ledger)

        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(data = JSONObject().put("power", "not-a-number").put("at", 5L))
        assertEquals("刷新失败，已保留上次读数", f.flow.state.issue)
        assertSame(before, f.flow.state.ledger)
        assertEquals(0, f.meterWrites)

        // 落账失败（宿主缓存写入失败）同样不替换上次读数。
        assertTrue(f.flow.refresh().accepted)
        f.failMeterWrites = true
        f.gateway.reply(data = readData("99", 3_000L))
        assertEquals("刷新失败，已保留上次读数", f.flow.state.issue)
        assertSame(before, f.flow.state.ledger)
        f.failMeterWrites = false
    }

    @Test
    fun malformedReadingWithoutCacheShowsGenericFailure() {
        val f = PowerFixture()
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.authorize()
        assertNull(f.flow.state.ledger)
        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(data = JSONObject().put("power", "bad").put("at", 5L))
        assertEquals("查询失败，请稍后重试", f.flow.state.issue)
        assertNull(f.flow.state.ledger)
        assertFalse(f.flow.state.readingBusy)
        assertEquals(0, f.meterWrites)
    }

    @Test
    fun refreshLoginRequiredDowngradesReadinessAndRecheckRestoresIt() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.authorize()
        val before = f.flow.state.ledger!!
        assertTrue(f.flow.refresh().accepted)
        val message = "请先在「我的」登录学校账号并勾选记住密码，电费才能自动查询"
        f.gateway.reply(data = loginRequiredData(message), issue = message)

        val auth = f.flow.state.authorization
        assertTrue(auth is PowerAuthorization.LoginRequired)
        assertEquals(message, (auth as PowerAuthorization.LoginRequired).message)
        assertFalse(f.flow.state.readingBusy)
        assertNull(f.flow.state.issue)
        assertFalse(f.flow.state.canRefresh)
        assertSame(before, f.flow.state.ledger) // 展示保留，但不代表已授权
        assertEquals(0, f.meterWrites)
        assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)

        assertTrue(f.flow.checkAuthorization().accepted)
        f.gateway.reply(f.gateway.calls.indexOfLast { it.request.kind == PowerReadKind.Areas }, data = areasData())
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.refresh().accepted)
        f.gateway.reply(data = readData("50", 5_000L))
        assertEquals(50.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(1, f.meterWrites)
    }

    @Test
    fun settlingWindowBlocksRefreshBeforeAnyOfficialRequest() {
        for (clock in listOf(TEST_SETTLING, TEST_EARLY)) {
            val f = PowerFixture(now = { clock })
            val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
            f.seedBinding(binding)
            f.seedReading(binding, "45", 1_000L)
            f.authorize()
            val before = f.flow.state.ledger!!
            val result = f.flow.refresh()
            assertFalse(result.accepted)
            assertEquals(PowerRejection.NotAvailable, result.reason)
            assertEquals("22:40–02:30 不可用", f.flow.state.issue)
            assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
            assertSame(before, f.flow.state.ledger)
            assertFalse(f.flow.state.readingBusy)
        }
    }

    @Test
    fun expiredRefreshIgnoresLateReadingAndDoesNotWrite() {
        val f = PowerFixture()
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.authorize()
        assertTrue(f.flow.refresh().accepted)
        val oldTicket = f.gateway.calls(PowerReadKind.Read).single().ticket
        assertTrue(f.flow.expire(oldTicket.id).accepted)
        assertFalse(f.flow.state.readingBusy)
        assertEquals("查询失败，请稍后重试", f.flow.state.issue)
        assertNull(f.flow.state.ledger)

        f.gateway.replyTo(oldTicket.id, data = readData("99", 2_000L))
        assertEquals(0, f.meterWrites)
        assertNull(f.flow.state.ledger)

        assertTrue(f.flow.refresh().accepted)
        val fresh = f.gateway.calls(PowerReadKind.Read).last().ticket
        assertNotEquals(oldTicket.id, fresh.id)
        f.gateway.replyTo(oldTicket.id, data = readData("77", 3_000L))
        assertEquals(0, f.meterWrites)
        assertTrue(f.flow.state.readingBusy)
        f.gateway.replyTo(fresh.id, data = readData("88", 4_000L))
        assertFalse(f.flow.state.readingBusy)
        assertEquals(88.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(1, f.meterWrites)
    }

    @Test
    fun gatewayRefusalLeavesFlowRetryable() {
        val f = PowerFixture()
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.authorize()
        f.gateway.accept = false
        assertTrue(f.flow.refresh().accepted) // 动作被受理，但官方通道未启动 → 失败态、不落账
        assertFalse(f.flow.state.readingBusy)
        assertEquals("查询失败，请稍后重试", f.flow.state.issue)
        assertNull(f.flow.state.ledger)
        assertEquals(1, f.gateway.calls.size) // 仅授权读
        f.gateway.accept = true
        assertTrue(f.flow.refresh().accepted)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
    }

    @Test
    fun concurrentDuplicateRefreshDispatchesOnlyOneOfficialRead() {
        val f = PowerFixture()
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.authorize()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        f.gateway.beforeRead = {
            entered.countDown()
            release.await(2, TimeUnit.SECONDS)
            Unit
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<PowerActionResult> { f.flow.refresh() }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val second = pool.submit<PowerActionResult> { f.flow.refresh() }
            release.countDown()
            assertTrue(first.get(3, TimeUnit.SECONDS).accepted)
            val rejected = second.get(3, TimeUnit.SECONDS)
            assertFalse(rejected.accepted)
            assertEquals(PowerRejection.Busy, rejected.reason)
            assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
            assertTrue(f.flow.state.readingBusy)
        } finally {
            pool.shutdownNow()
        }
    }
}
