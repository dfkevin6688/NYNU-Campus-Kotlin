package cn.nynu.campusdemo.feature.laundry

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * U净原生第一片的 JVM 合成测试：假宿主（会话/官方登录/退出/旧路径）+ 假读取（真实查询回调），
 * 全部为合成手机号、合成洗衣房与合成设备；无网络、无真实凭据、不碰 WebView/Activity。
 *
 * 覆盖：未登录/授权中/就绪/不可用/失败/加载；昵称掩码；登录未确认不伪造 Ready；退出登录需宿主确认；
 * 服务时段与 2005/401；进度订单交还旧页；附近片区/楼栋/楼层真实查询、换层/刷新/重复点击/迟到回包/取消；
 * 收藏只读解析与真实状态刷新；洗衣房设备只读与缺失/空数据；扫码委托旧路径；重置/关闭/取消。
 */
class LaundrySliceMachineTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(day: Int = 16, hour: Int = 12, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(shanghai).toInstant().toEpochMilli()

    private val openTime = at()
    private val phone = "13800000000" // 合成手机号

    private class FakeHost : LaundryHostPort {
        var session = LaundryHostSession(signedIn = true, phone = "13800000000", checkoutEnabled = true)
        var sessionReads = 0
        var sessionThrows = false
        var openSignInResult = true
        var cancelResult = true
        var signOutResult = true
        var legacyResult = true
        var openSignInCalls = 0
        var cancelCalls = 0
        var signOutCalls = 0
        val legacyCalls = mutableListOf<LaundryLegacyTarget>()

        override fun session(): LaundryHostSession {
            sessionReads++
            if (sessionThrows) throw IllegalStateException("synthetic session failure")
            return session
        }

        override fun openOfficialSignIn(): Boolean {
            openSignInCalls++
            return openSignInResult
        }

        override fun cancelOfficialSignIn(): Boolean {
            cancelCalls++
            return cancelResult
        }

        override fun signOut(): Boolean {
            signOutCalls++
            return signOutResult
        }

        override fun openLegacy(target: LaundryLegacyTarget): Boolean {
            legacyCalls += target
            return legacyResult
        }
    }

    private class FakeReads : LaundryReadGateway {
        data class Call(val kind: String, val key: String, val sink: LaundryReadSink)

        val calls = mutableListOf<String>()
        val pending = mutableListOf<Call>()
        var refuseNext = false
        /** 设置后，read* 内同步回包（用于验证锁可重入的同步回调）。返回 null 则保持挂起。 */
        var auto: ((String, String) -> LaundryReadReply?)? = null

        override fun readBuilding(keyword: String, sink: LaundryReadSink): Boolean = handle("building", keyword, sink)
        override fun readEastNearby(sink: LaundryReadSink): Boolean = handle("east", "", sink)
        override fun readStoreAvailability(storeId: String, deviceTypeId: Int, name: String, sink: LaundryReadSink): Boolean =
            handle("store", "$storeId|$deviceTypeId|$name", sink)
        override fun readFavorites(sink: LaundryReadSink): Boolean = handle("favorites", "", sink)

        private fun handle(kind: String, key: String, sink: LaundryReadSink): Boolean {
            calls += "$kind:$key"
            if (refuseNext) {
                refuseNext = false
                return false
            }
            auto?.invoke(kind, key)?.let { reply ->
                sink.complete(reply)
                return true
            }
            pending += Call(kind, key, sink)
            return true
        }

        fun take(kind: String, key: String? = null): Call {
            val index = pending.indexOfFirst { it.kind == kind && (key == null || it.key == key) }
            check(index >= 0) { "no pending $kind:$key; have ${pending.map { it.kind + ":" + it.key }}" }
            return pending.removeAt(index)
        }

        fun complete(kind: String, key: String? = null, reply: LaundryReadReply) = take(kind, key).sink.complete(reply)
    }

    @Test fun firstResumeBeforeOrAfterCreationNeverDuplicatesVaultRead() {
        for (resumeFirst in listOf(true,false)) {
            val f=Fixture()
            val gate=LaundryResumeGate()
            val resumed={gate.onResume { f.machine.refreshSession() }}
            if(resumeFirst) resumed()
            f.machine.start()
            if(!resumeFirst) resumed()
            assertEquals(1,f.host.sessionReads)
            resumed()
            assertEquals(2,f.host.sessionReads)
        }
    }

    private inner class Fixture {
        var now: Long = openTime
        val host = FakeHost()
        val reads = FakeReads()
        val states = mutableListOf<LaundrySliceState>()
        val machine = LaundrySliceMachine(host, reads, clock = { now }, zone = shanghai, onState = { states += it })

        /** 宿主已登录，启动到 Ready。 */
        fun ready(): Fixture {
            host.session = LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true)
            val result = machine.start()
            assertTrue("start should be accepted", result.accepted)
            assertTrue("gate should be Ready but was ${machine.state.gate}", machine.state.gate is LaundryGate.Ready)
            return this
        }

        /** 附近已真实加载“东区 8号楼”：s1 在 2 楼、s2 在 1 楼。 */
        fun loadedEight(): Fixture {
            ready()
            assertTrue(machine.openNearby().accepted)
            assertTrue(machine.selectArea(LaundryArea.EAST).accepted)
            assertTrue(machine.selectBuilding("8号楼").accepted)
            reads.take("building", "东区8").sink.complete(okStores(
                storeRow("s1", "东区-8号楼2楼1号机", 1, 2),
                storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
            ))
            val nearby = machine.state.nearby
            assertTrue(nearby.loaded)
            assertEquals(listOf("s2", "s1"), nearby.rows.map { it.storeId })
            return this
        }
    }

    private fun storeRow(
        id: String,
        name: String,
        free: Any? = 2,
        total: Any? = 4,
        distance: Any? = null,
        category: Int = 1,
    ): JSONObject = laundryStoreRow(id, name, free, total, distance, category)

    private fun okStores(vararg rows: JSONObject): LaundryReadReply =
        LaundryReadReply.Ok(JSONObject().put("storeList", JSONArray().apply { rows.forEach(::put) }))

    private fun deviceRow(name: String, free: Any?, total: Any?, wait: Any? = null): JSONObject =
        JSONObject().put("device", JSONObject().apply {
            put("deviceTypeName", name)
            if (free != null) put("free", free)
            if (total != null) put("total", total)
            if (wait != null) put("waitTime", wait)
        })

    private fun okDevices(vararg rows: JSONObject): LaundryReadReply =
        LaundryReadReply.Ok(JSONObject().put("devices", JSONArray().apply { rows.forEach(::put) }))

    private fun rawFavorites(washers: String = "[]", stores: String = "[]"): LaundryReadReply =
        LaundryReadReply.Ok(JSONObject().put("washers", washers).put("stores", stores))

    private fun rejected(result: LaundryActionResult): LaundryActionResult.Rejected {
        assertTrue("expected rejection, got $result", result is LaundryActionResult.Rejected)
        return result as LaundryActionResult.Rejected
    }

    // ---------------------------------------------------------------- 会话与登录入口

    @Test fun signedOutNeverBecomesReadyWithoutHostSession() {
        val f = Fixture()
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        assertTrue(f.machine.start().accepted)
        val signedOut = f.machine.state.gate as LaundryGate.SignedOut
        assertEquals("138****0000", signedOut.maskedPhone)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.reads.calls.isEmpty())
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openNearby()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openFavorites()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.scan()).reason)

        // 打开官方登录只进入授权中，绝不直接 Ready。
        assertTrue(f.machine.openSignIn().accepted)
        assertEquals(LaundryGate.Authorizing, f.machine.state.gate)
        assertEquals(1, f.host.openSignInCalls)
        assertEquals(LaundryRejection.Busy, rejected(f.machine.openSignIn()).reason)
        assertEquals(1, f.host.openSignInCalls)

        // 宿主会话仍是未登录：重复授权（如宿主提前返回）不能伪造 Ready。
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(f.machine.state.notice!!.contains("尚未完成"))

        // 只有宿主读出 signedIn 才进入 Ready。
        f.host.session = LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true)
        assertTrue(f.machine.refreshSession().accepted)
        val ready = f.machine.state.gate as LaundryGate.Ready
        assertEquals("138****0000", ready.maskedPhone)
        assertTrue(ready.checkoutEnabled)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.notice == null)
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openSignIn()).reason)
        assertTrue(f.reads.calls.isEmpty())
    }

    @Test fun openSignInFailureKeepsSignedOutWithNotice() {
        val f = Fixture()
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        f.machine.start()
        f.host.openSignInResult = false
        val failed = rejected(f.machine.openSignIn())
        assertEquals(LaundryRejection.HostRefused, failed.reason)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(f.machine.state.notice!!.contains("无法打开"))
        // 再试成功才进入授权中。
        f.host.openSignInResult = true
        assertTrue(f.machine.openSignIn().accepted)
        assertEquals(LaundryGate.Authorizing, f.machine.state.gate)
        assertNull(f.machine.state.notice)
    }

    @Test fun cancelSignInHonorsHostRefusalAndNeverFakesReady() {
        val f = Fixture()
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        f.machine.start()
        f.machine.openSignIn()
        f.host.cancelResult = false
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.cancelSignIn()).reason)
        assertEquals(LaundryGate.Authorizing, f.machine.state.gate)
        assertTrue(f.host.cancelCalls == 1)

        f.host.cancelResult = true
        assertTrue(f.machine.cancelSignIn().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("已取消登录。", f.machine.state.notice)

        // 取消后的迟到/刷新：宿主会话仍未登录 → 保持未登录；宿主确认登录 → 才 Ready。
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        f.host.session = LaundryHostSession(signedIn = true, phone = phone)
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
    }

    @Test fun sessionReadFailureIsFailedNotSignedOutAndRetryRecovers() {
        val f = Fixture()
        f.host.session = LaundryHostSession(signedIn = true, phone = phone)
        f.host.sessionThrows = true
        val first = rejected(f.machine.start())
        assertEquals(LaundryRejection.HostFailed, first.reason)
        assertEquals(LaundryGate.Failed("登录状态读取失败，请重试。"), f.machine.state.gate)
        assertTrue(f.reads.calls.isEmpty())
        // 再次失败仍是 Failed（不会被当作未登录）。
        assertTrue(f.machine.refreshSession() is LaundryActionResult.Rejected)
        assertEquals(LaundryGate.Failed("登录状态读取失败，请重试。"), f.machine.state.gate)
        f.host.sessionThrows = false
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
    }

    @Test fun readyRefreshFailureKeepsPageWhileFailedSessionNeverFakesReady() {
        val f = Fixture().loadedEight()
        f.host.sessionThrows = true
        val failed = rejected(f.machine.refreshSession())
        assertEquals(LaundryRejection.HostFailed, failed.reason)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals("登录状态刷新失败，请稍后重试。", f.machine.state.notice)
        assertEquals(2, f.machine.state.nearby.rows.size)
        // 失败提示不清空真实结果，也不改变登录态。
        f.host.sessionThrows = false
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertNull(f.machine.state.notice)
    }

    @Test fun pendingOrderHandsOffToLegacyWithoutFakingOrderState() {
        val f = Fixture()
        f.host.session = LaundryHostSession(signedIn = true, phone = phone, orderPending = true)
        assertTrue(f.machine.start().accepted)
        val unavailable = f.machine.state.gate as LaundryGate.Unavailable
        assertTrue(unavailable.reason.contains("订单"))
        assertEquals(LaundryLegacyTarget.PendingOrder, unavailable.legacy)
        assertTrue(f.reads.calls.isEmpty())
        assertTrue(f.machine.openNearby() is LaundryActionResult.Rejected)

        f.host.legacyResult = false
        assertEquals(LaundryRejection.HostRefused, rejected(f.machine.openLegacy()).reason)
        assertTrue(f.machine.state.notice!!.contains("无法打开原 U净页面"))
        f.host.legacyResult = true
        assertTrue(f.machine.openLegacy().accepted)
        assertEquals(
            listOf<LaundryLegacyTarget>(LaundryLegacyTarget.PendingOrder, LaundryLegacyTarget.PendingOrder),
            f.host.legacyCalls,
        )

        f.host.session = LaundryHostSession(signedIn = true, phone = phone)
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)

        // 已有订单号同样交还旧页（第一片不处理订单）。
        f.host.session = LaundryHostSession(signedIn = true, phone = phone, orderId = "123456")
        assertTrue(f.machine.refreshSession().accepted)
        val again = f.machine.state.gate as LaundryGate.Unavailable
        assertEquals(LaundryLegacyTarget.PendingOrder, again.legacy)
    }

    @Test fun closedServiceWindowBlocksEntryAndRecoversWhenWindowOpens() {
        val f = Fixture()
        f.now = at(hour = 22, minute = 30)
        f.host.session = LaundryHostSession(signedIn = true, phone = phone)
        assertTrue(f.machine.start().accepted)
        val gate = f.machine.state.gate as LaundryGate.Unavailable
        assertEquals(LaundryServiceWindow.CLOSED_REASON, gate.reason)
        assertNull(gate.legacy)
        assertTrue(f.reads.calls.isEmpty())
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openNearby()).reason)

        // 服务不可用但已登录时仍可退出（退出必须由宿主确认）。
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        assertTrue(f.machine.signOut().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("已退出 U净登录。", f.machine.state.notice)

        // 06:00 后重新检查恢复就绪。
        val g = Fixture()
        g.now = at(hour = 5, minute = 59)
        g.host.session = LaundryHostSession(signedIn = true, phone = phone)
        g.machine.start()
        assertTrue(g.machine.state.gate is LaundryGate.Unavailable)
        g.now = at(day = 17, hour = 6, minute = 0)
        assertTrue(g.machine.refreshSession().accepted)
        assertTrue(g.machine.state.gate is LaundryGate.Ready)
        assertTrue(g.reads.calls.isEmpty())
    }

    @Test fun actionAtClosingBoundaryTransitionsToUnavailableWithoutQuery() {
        val f = Fixture().ready()
        f.now = at(hour = 22, minute = 30)
        val result = rejected(f.machine.openNearby())
        assertEquals(LaundryRejection.NotAvailable, result.reason)
        assertEquals(LaundryGate.Unavailable(LaundryServiceWindow.CLOSED_REASON), f.machine.state.gate)
        assertTrue(f.reads.calls.isEmpty())
    }

    @Test fun signOutRequiresHostConfirmationAndClearsNativeView() {
        val f = Fixture().loadedEight()
        f.host.signOutResult = false
        assertEquals(LaundryRejection.HostFailed, rejected(f.machine.signOut()).reason)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals("退出登录失败，请重试。", f.machine.state.notice)

        // 宿主说成功但会话仍为已登录：不伪造退出成功。
        f.host.signOutResult = true
        assertEquals(LaundryRejection.HostFailed, rejected(f.machine.signOut()).reason)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals("退出登录未完成，请重试。", f.machine.state.notice)

        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        assertTrue(f.machine.signOut().accepted)
        val signedOut = f.machine.state.gate as LaundryGate.SignedOut
        assertEquals("138****0000", signedOut.maskedPhone)
        assertEquals("已退出 U净登录。", f.machine.state.notice)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertEquals(3, f.host.signOutCalls)
    }

    @Test fun unauthorizedReadDropsToSignedOutAndIgnoresLateReply() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        f.machine.selectBuilding("8号楼")
        val call = f.reads.take("building", "东区8")
        // 宿主按现有 401 语义清理了失效会话后，读取端口返回 Unauthorized。
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        call.sink.complete(LaundryReadReply.Unauthorized)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("登录已过期，请重新登录。", f.machine.state.notice)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        // 迟到/重复回包不得复活旧列表或绕过登录门禁。
        call.sink.complete(okStores(storeRow("late", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(f.reads.calls.size == 1)
    }

    @Test fun scanningDelegatesToLegacyWithoutFakingDeviceState() {
        val f = Fixture().ready()
        f.host.legacyResult = false
        val refused = rejected(f.machine.scan())
        assertEquals(LaundryRejection.HostRefused, refused.reason)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.notice!!.contains("无法打开扫码入口"))
        assertTrue(f.machine.state.store == null)
        f.host.legacyResult = true
        assertTrue(f.machine.scan().accepted)
        assertEquals(listOf<LaundryLegacyTarget>(LaundryLegacyTarget.Scan, LaundryLegacyTarget.Scan), f.host.legacyCalls)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertTrue(f.reads.calls.isEmpty())
    }

    @Test fun actionsBeforeReadyAreRejectedWithoutSideEffects() {
        val f = Fixture()
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openNearby()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openFavorites()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.signOut()).reason)
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openSignIn()).reason)
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openLegacy()).reason)
        assertTrue(f.reads.calls.isEmpty())
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        f.machine.start()
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openNearby()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.refreshNearby()).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.openFavorite("store:x")).reason)
        assertEquals(LaundryRejection.NotReady, rejected(f.machine.refreshStore()).reason)
        assertTrue(f.reads.calls.isEmpty())
    }

    // ---------------------------------------------------------------- 附近：真实查询与导航

    @Test fun nearbyQueriesOnlyAfterBuildingAndProjectsRealReply() {
        val f = Fixture().ready()
        assertTrue(f.machine.openNearby().accepted)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals(LaundryArea.NONE, f.machine.state.nearby.area)
        assertTrue(f.reads.calls.isEmpty())
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.refreshNearby()).reason)

        assertTrue(f.machine.selectArea(LaundryArea.EAST).accepted)
        assertTrue(f.reads.calls.isEmpty())
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.selectFloor("1")).reason)

        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        assertEquals(listOf("building:东区8"), f.reads.calls)
        assertEquals("东区 8号楼", f.machine.state.nearby.buildingLabel)
        assertTrue(f.machine.state.nearby.loading)
        assertFalse(f.machine.state.nearby.loaded)

        f.reads.take("building", "东区8").sink.complete(okStores(
            storeRow("s1", "东区-8号楼2楼1号机", 1, 2),
            storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
            storeRow("s3", "东区-8号楼2楼2号机", null, null),
            storeRow("other", "东区-6号楼1楼1号机"),
        ))
        val nearby = f.machine.state.nearby
        assertFalse(nearby.loading)
        assertTrue(nearby.loaded)
        assertEquals(listOf("s2", "s1", "s3"), nearby.rows.map { it.storeId })
        assertEquals(listOf("s2", "s1", "s3"), nearby.visibleRows.map { it.storeId })
        assertEquals(listOf("1", "2"), nearby.floors)
        assertEquals(openTime, nearby.updatedAt)
        assertNull(nearby.issue)
        assertEquals("东区 8 1楼 1号机", nearby.rows[0].title)
        assertEquals("空闲 3 占用 2", nearby.rows[0].status)
        assertEquals("空闲数待确认", nearby.rows[2].status)
    }

    @Test fun floorChangeAlwaysIssuesRealQueryAndUsesFreshReply() {
        val f = Fixture().loadedEight()
        val before = f.reads.calls.size
        assertTrue(f.machine.selectFloor("2").accepted)
        assertEquals(before + 1, f.reads.calls.size)
        assertEquals("building:东区8", f.reads.calls.last())
        assertTrue(f.machine.state.nearby.loading)
        assertEquals("2", f.machine.state.nearby.floor)
        assertTrue(f.machine.state.nearby.loaded)
        assertEquals(listOf("s1"), f.machine.state.nearby.visibleRows.map { it.storeId })

        // 同楼栋的完整回包（各楼层都有）；换层后只展示选中楼层的行。
        f.reads.take("building", "东区8").sink.complete(okStores(
            storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
            storeRow("s3", "东区-8号楼2楼2号机", 0, 1),
            storeRow("s4", "东区-8号楼1楼2号机", 1, 4),
        ))
        val nearby = f.machine.state.nearby
        assertFalse(nearby.loading)
        assertEquals(listOf("s2", "s4", "s3"), nearby.rows.map { it.storeId })
        assertEquals(listOf("s3"), nearby.visibleRows.map { it.storeId })
        assertEquals("占用", nearby.visibleRows.single().status)
        assertEquals(listOf("1", "2"), nearby.floors)
        assertEquals(openTime, nearby.updatedAt)

        // 重复点击同一楼层：幂等且不再发请求。
        val afterFloor = f.reads.calls.size
        assertTrue(f.machine.selectFloor("2").accepted)
        assertEquals(afterFloor, f.reads.calls.size)

        // 不存在的楼层选项被拒绝，不发请求。
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.selectFloor("9")).reason)
        assertEquals(afterFloor, f.reads.calls.size)

        // 回到 1 楼：再次真实查询，展示新回包。
        assertTrue(f.machine.selectFloor("1").accepted)
        assertEquals(afterFloor + 1, f.reads.calls.size)
        f.reads.take("building", "东区8").sink.complete(okStores(
            storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
        ))
        assertEquals(listOf("s2"), f.machine.state.nearby.visibleRows.map { it.storeId })
        assertEquals(listOf("1"), f.machine.state.nearby.floors)
    }

    @Test fun floorSelectionWithoutMatchingRowsIsKnownEmptyNotFabricated() {
        val f = Fixture().loadedEight()
        assertTrue(f.machine.selectFloor("2").accepted)
        f.reads.take("building", "东区8").sink.complete(okStores(
            storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
        ))
        val nearby = f.machine.state.nearby
        assertTrue(nearby.loaded)
        assertFalse(nearby.loading)
        assertEquals("2", nearby.floor)
        assertTrue(nearby.visibleRows.isEmpty())
        assertEquals(listOf("s2"), nearby.rows.map { it.storeId })
        // 已选楼层仍保留为选项（可切回全部或其它层）。
        assertEquals(listOf("1", "2"), nearby.floors)
    }

    @Test fun rapidFloorSwitchesKeepOnlyLatestReplyAndIgnoreLateReply() {
        val f = Fixture().loadedEight()
        assertTrue(f.machine.selectFloor("2").accepted)
        assertTrue(f.machine.selectFloor("1").accepted)
        assertEquals(listOf("building:东区8", "building:东区8", "building:东区8"), f.reads.calls)
        val first = f.reads.take("building", "东区8")
        val second = f.reads.take("building", "东区8")

        // 最新选择（1 楼）先回：被接受。
        second.sink.complete(okStores(storeRow("latest", "东区-8号楼1楼2号机", 1, 1)))
        assertEquals("1", f.machine.state.nearby.floor)
        assertEquals(listOf("latest"), f.machine.state.nearby.visibleRows.map { it.storeId })
        assertFalse(f.machine.state.nearby.loading)

        // 较早的 2 楼回包迟到：被忽略，不覆盖最新选择与结果。
        first.sink.complete(okStores(storeRow("stale", "东区-8号楼2楼1号机", 0, 1)))
        assertEquals("1", f.machine.state.nearby.floor)
        assertEquals(listOf("latest"), f.machine.state.nearby.rows.map { it.storeId })
        assertEquals(listOf("latest"), f.machine.state.nearby.visibleRows.map { it.storeId })
    }

    @Test fun refreshNearbyCoalescesDuplicateTapsKeepsRowsOnFailureAndRetries() {
        val f = Fixture().loadedEight()
        val before = f.reads.calls.size
        assertTrue(f.machine.refreshNearby().accepted)
        assertEquals(before + 1, f.reads.calls.size)
        val duplicate = rejected(f.machine.refreshNearby())
        assertEquals(LaundryRejection.Busy, duplicate.reason)
        assertEquals(before + 1, f.reads.calls.size)

        f.reads.take("building", "东区8").sink.complete(LaundryReadReply.Failed("网络异常，请稍后重试。"))
        val failed = f.machine.state.nearby
        assertFalse(failed.loading)
        assertTrue(failed.loaded)
        assertEquals(listOf("s2", "s1"), failed.rows.map { it.storeId })
        assertEquals("网络异常，请稍后重试。（显示上次结果）", failed.issue)
        // 失败保留的是上一次真实结果，不是新数据。
        assertEquals(2, failed.rows.size)

        // 重试（再次真实查询）成功后清掉错误并更新结果。
        assertTrue(f.machine.refreshNearby().accepted)
        f.reads.take("building", "东区8").sink.complete(okStores(
            storeRow("s1", "东区-8号楼2楼1号机", 2, 4),
        ))
        val refreshed = f.machine.state.nearby
        assertNull(refreshed.issue)
        assertEquals(listOf("s1"), refreshed.rows.map { it.storeId })
        assertEquals("空闲 2 占用 2", refreshed.rows.single().status)
        assertTrue(refreshed.updatedAt == openTime)
    }

    @Test fun newBuildingFailureNeverShowsOldBuildingRows() {
        val f = Fixture().loadedEight()
        assertTrue(f.machine.selectBuilding("6号楼").accepted)
        val loading = f.machine.state.nearby
        assertEquals("东区 6号楼", loading.buildingLabel)
        assertTrue(loading.loading)
        assertFalse(loading.loaded)
        assertTrue(loading.rows.isEmpty())
        assertTrue(loading.floors.isEmpty())
        assertEquals(listOf("building:东区8", "building:东区6"), f.reads.calls)

        f.reads.take("building", "东区6").sink.complete(LaundryReadReply.Failed("请求太频繁，请稍后重试"))
        val failed = f.machine.state.nearby
        assertFalse(failed.loading)
        assertFalse(failed.loaded)
        assertTrue(failed.rows.isEmpty())
        assertTrue(failed.visibleRows.isEmpty())
        assertEquals("请求太频繁，请稍后重试", failed.issue)
        assertFalse("不应把旧楼栋结果显示为新楼栋结果", failed.issue!!.contains("显示上次结果"))

        // 重试真实查询后才有数据。
        assertTrue(f.machine.refreshNearby().accepted)
        f.reads.take("building", "东区6").sink.complete(okStores(
            storeRow("six", "东区-6号楼1楼1号机", 1, 2),
        ))
        val loaded = f.machine.state.nearby
        assertTrue(loaded.loaded)
        assertEquals("东区 6号楼", loaded.buildingLabel)
        assertEquals(listOf("six"), loaded.rows.map { it.storeId })
        assertNull(loaded.issue)
    }

    @Test fun fallbackKeywordsFollowExistingIndexOrder() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.WEST)
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        assertEquals(listOf("building:西区8"), f.reads.calls)
        // 普通楼栋（对齐当前宿舍目录的整栋楼名）：主查询为空才补查带连字符关键词。
        f.reads.take("building", "西区8").sink.complete(okStores())
        assertEquals(listOf("building:西区8", "building:西区-8"), f.reads.calls)
        assertTrue(f.machine.state.nearby.loading)
        assertFalse(f.machine.state.nearby.loaded)
        f.reads.take("building", "西区-8").sink.complete(okStores(
            storeRow("fb", "西区8A5楼1", 2, 4),
        ))
        val west = f.machine.state.nearby
        assertTrue(west.loaded)
        assertEquals(listOf("fb"), west.rows.map { it.storeId })
        assertEquals("西区 8号楼", west.buildingLabel)
        assertEquals("空闲 2 占用 2", west.rows.single().status)
        assertTrue(west.rows.single().title.startsWith("西区 8A"))

        // 普通楼栋：主查询非空就不补查。
        f.machine.selectArea(LaundryArea.EAST)
        assertTrue(f.machine.selectBuilding("4号楼").accepted)
        assertEquals("building:东区4", f.reads.calls.last())
        f.reads.take("building", "东区4").sink.complete(okStores(
            storeRow("four", "东区-4号楼1楼1号机", 1, 2),
        ))
        assertEquals(listOf("four"), f.machine.state.nearby.rows.map { it.storeId })
        assertTrue(f.machine.state.nearby.loaded)
        assertEquals("building:东区4", f.reads.calls.last())

        // 普通楼栋：主查询为空才补查带连字符关键词。
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        assertEquals("building:东区8", f.reads.calls.last())
        f.reads.take("building", "东区8").sink.complete(okStores())
        assertEquals("building:东区-8", f.reads.calls.last())
        f.reads.take("building", "东区-8").sink.complete(okStores(
            storeRow("eight", "东区-8号楼2楼1号机", 1, 3),
        ))
        val east = f.machine.state.nearby
        assertTrue(east.loaded)
        assertEquals(listOf("eight"), east.rows.map { it.storeId })
    }

    @Test fun otherNearbyUsesEastQueryDistanceAndNoFloorFilter() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        assertTrue(f.machine.selectBuilding("其他").accepted)
        assertEquals(listOf("east:"), f.reads.calls)
        assertTrue(f.machine.state.nearby.other)
        f.reads.take("east").sink.complete(okStores(
            storeRow("one", "7B5楼1", 4, 8, distance = 0.25),
            storeRow("two", "8号楼2楼3号机", null, 0, distance = 1.5),
            storeRow("area", "西区-7B5楼1"),
        ))
        val nearby = f.machine.state.nearby
        assertTrue(nearby.loaded)
        assertEquals(listOf("one", "two"), nearby.rows.map { it.storeId })
        assertEquals("约 250 米", nearby.rows[0].detail)
        assertEquals("约 1500 米", nearby.rows[1].detail)
        assertEquals("暂无可查设备", nearby.rows[1].status)
        assertTrue(nearby.floors.isEmpty())
        assertTrue(nearby.visibleRows.size == 2)
        // 其他洗衣点不支持楼层；刷新走真实 eastNearbyStores。
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.selectFloor("1")).reason)
        val before = f.reads.calls.size
        assertTrue(f.machine.refreshNearby().accepted)
        assertEquals(before + 1, f.reads.calls.size)
        assertEquals("east:", f.reads.calls.last())
        f.reads.take("east").sink.complete(okStores())
        assertTrue(f.machine.state.nearby.loaded)
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertTrue(f.machine.state.nearby.issue == null)
    }

    @Test fun areaChangeClearsOldRowsAndIgnoresOldBuildingReply() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        assertTrue(f.machine.selectArea(LaundryArea.EAST).accepted)
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        // 在途时重复点同一楼栋：幂等，不重复请求。
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        assertEquals(listOf("building:东区8"), f.reads.calls)
        // 同楼栋已有结果后再点：不重复请求。
        val call = f.reads.take("building", "东区8")
        call.sink.complete(okStores(storeRow("s1", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.nearby.loaded)
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        assertEquals(listOf("building:东区8"), f.reads.calls)

        // 换片区：清空旧楼栋/楼层/结果，不发查询；旧回包作废。
        assertTrue(f.machine.selectBuilding("6号楼").accepted)
        val sixCall = f.reads.take("building", "东区6")
        assertTrue(f.machine.selectArea(LaundryArea.WEST).accepted)
        val cleared = f.machine.state.nearby
        assertEquals(LaundryArea.WEST, cleared.area)
        assertEquals("", cleared.building)
        assertFalse(cleared.loading)
        assertFalse(cleared.loaded)
        assertTrue(cleared.rows.isEmpty())
        assertTrue(cleared.floors.isEmpty())
        sixCall.sink.complete(okStores(storeRow("late", "东区-6号楼1楼1号机")))
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertEquals("", f.machine.state.nearby.building)
    }

    @Test fun backDuringQueryCancelsAndReenterQueriesAgain() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        val call = f.reads.take("building", "东区8")
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertFalse(f.machine.state.nearby.loading)
        assertFalse(f.machine.state.nearby.loaded)
        assertEquals("8号楼", f.machine.state.nearby.building)
        call.sink.complete(okStores(storeRow("late", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertFalse(f.machine.state.nearby.loaded)

        // 再次进入：已选楼栋但没有结果 → 自动重新真实查询。
        assertTrue(f.machine.openNearby().accepted)
        assertEquals(listOf("building:东区8", "building:东区8"), f.reads.calls)
        assertTrue(f.machine.state.nearby.loading)
        f.reads.take("building", "东区8").sink.complete(okStores(storeRow("s1", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.nearby.loaded)
        assertEquals(listOf("s1"), f.machine.state.nearby.rows.map { it.storeId })
    }

    @Test fun refreshFailureOnNewTargetStillReportsRefusal() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        f.reads.refuseNext = true
        val refused = rejected(f.machine.selectBuilding("8号楼"))
        assertEquals(LaundryRejection.HostFailed, refused.reason)
        val nearby = f.machine.state.nearby
        assertFalse(nearby.loading)
        assertFalse(nearby.loaded)
        assertTrue(nearby.rows.isEmpty())
        assertEquals("读取请求没有发出，请稍后重试。", nearby.issue)
        // 重试按钮走真实查询。
        assertTrue(f.machine.refreshNearby().accepted)
        assertEquals(listOf("building:东区8", "building:东区8"), f.reads.calls)
        f.reads.take("building", "东区8").sink.complete(okStores(storeRow("s1", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.nearby.loaded)
        assertNull(f.machine.state.nearby.issue)
    }

    // ---------------------------------------------------------------- 洗衣房只读页

    @Test fun openingNearbyStoreReadsRealAvailabilityAndKeepsOrigin() {
        val f = Fixture().loadedEight()
        assertTrue(f.machine.openNearbyStore("s2").accepted)
        assertEquals(LaundryScreen.STORE, f.machine.state.screen)
        val store = f.machine.state.store!!
        assertEquals(LaundryStoreOrigin.NEARBY, store.origin)
        assertEquals("s2", store.store.id)
        assertTrue(store.loading)
        assertNull(store.display)
        assertEquals("store:s2|0|东区-8号楼1楼1号机", f.reads.calls.last())
        // 已离开附近：重复打开/在途刷新都被拒绝，不重复发请求。
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openNearbyStore("s1")).reason)
        assertEquals(LaundryRejection.Busy, rejected(f.machine.refreshStore()).reason)

        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(okDevices(
            deviceRow("滚筒", 0, 2, 8),
            deviceRow("波轮", 1, 3, 5),
            deviceRow("烘干机", 3, 3),
        ))
        val loaded = f.machine.state.store!!
        assertTrue(loaded.loaded)
        assertFalse(loaded.loading)
        assertNull(loaded.issue)
        assertEquals(openTime, loaded.updatedAt)
        val display = loaded.display
        assertNotNull(display)
        assertEquals("洗衣房", display!!.status)
        assertEquals("设备状态", display!!.title)
        assertEquals(
            listOf("滚筒 · 空闲 0 占用 2 · 预计等 8 分钟", "波轮 · 空闲 1 占用 2", "上次刷新 12:00"),
            display!!.lines,
        )

        // 刷新：真实重查；重复点被拒绝；失败保留上次展示并注明。
        assertTrue(f.machine.refreshStore().accepted)
        assertEquals("store:s2|0|东区-8号楼1楼1号机", f.reads.calls.last())
        assertEquals(LaundryRejection.Busy, rejected(f.machine.refreshStore()).reason)
        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(LaundryReadReply.Failed("网络异常，请稍后重试。"))
        val failed = f.machine.state.store!!
        assertFalse(failed.loading)
        assertEquals(display, failed.display)
        assertEquals("网络异常，请稍后重试。（显示上次结果）", failed.issue)
        assertTrue(f.machine.state.nearby.loaded)

        // 返回恢复来源页（附近状态保留），再到首页。
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertNull(f.machine.state.store)
        assertEquals(listOf("s2", "s1"), f.machine.state.nearby.rows.map { it.storeId })
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertFalse(f.machine.back())
    }

    @Test fun storeMissingOrEmptyDevicesNeverBecomeFree() {
        val f = Fixture().loadedEight()
        f.machine.openNearbyStore("s2")
        // 缺少 devices 数组：是读取失败，不是“没有设备/空闲”。
        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(LaundryReadReply.Ok(JSONObject()))
        val missing = f.machine.state.store!!
        assertFalse(missing.loading)
        assertFalse(missing.loaded)
        assertNull(missing.display)
        assertEquals("U净没有返回这间洗衣房的设备状态，请刷新重试。", missing.issue)

        // 重试成功但 devices 为空：展示空状态并明确提示，不写成空闲。
        assertTrue(f.machine.refreshStore().accepted)
        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(LaundryReadReply.Ok(
            JSONObject().put("devices", JSONArray()),
        ))
        val empty = f.machine.state.store!!
        assertTrue(empty.loaded)
        assertEquals("U净暂未返回可显示的洗衣机状态。", empty.issue)
        assertNotNull(empty.display)
        assertEquals(listOf("上次刷新 12:00"), empty.display!!.lines)

        // 计数异常：保留行但只显示待确认。
        assertTrue(f.machine.refreshStore().accepted)
        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(okDevices(
            deviceRow("滚筒", 3, 2),
        ))
        val invalid = f.machine.state.store!!
        assertNull(invalid.issue)
        assertEquals(listOf("滚筒 · 空闲数待确认", "上次刷新 12:00"), invalid.display!!.lines)
    }

    @Test fun storeUnauthorizedAndUnavailableResetToGateStates() {
        val f = Fixture().loadedEight()
        f.machine.openNearbyStore("s2")
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        f.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(LaundryReadReply.Unauthorized)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertNull(f.machine.state.store)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)

        val g = Fixture().loadedEight()
        g.machine.openNearbyStore("s2")
        g.reads.take("store", "s2|0|东区-8号楼1楼1号机").sink.complete(LaundryReadReply.Unavailable("洗衣机已停用（每日 22:30–次日 06:00），请 06:00 后再使用"))
        val unavailable = g.machine.state.gate as LaundryGate.Unavailable
        assertTrue(unavailable.reason.contains("22:30"))
        assertNull(unavailable.legacy)
        assertEquals(LaundryScreen.HOME, g.machine.state.screen)
        assertNull(g.machine.state.store)
    }

    // ---------------------------------------------------------------- 收藏

    private val favoritesWashers = """[
        {"id":"w1","name":"滚筒 1号","store":"东区-8号楼2楼1号机","storeId":"s1","qrCode":"SECRET-QR"},
        {"id":"w2","name":"波轮 2号","store":"","storeId":""}
    ]"""
    private val favoritesStores = """[
        {"id":"s1","name":"东区-8号楼2楼1号机","total":1,"deviceTypeId":3},
        {"id":"s2","name":"西区-7B5楼1","deviceTypeId":0}
    ]"""

    @Test fun delayedFavoritesNavigateToRequestedKeyUnlessThePageRetired() {
        val f = Fixture().ready()
        f.machine.openFavorites("washer:w1")
        f.reads.take("favorites").sink.complete(rawFavorites(favoritesWashers, favoritesStores))
        assertEquals(LaundryScreen.STORE, f.machine.state.screen)
        assertEquals("s1", f.machine.state.store?.store?.id)
        assertEquals(1, f.reads.calls.count { it.startsWith("store:") })
        val other = Fixture().ready()
        other.machine.openFavorites("washer:w1")
        val late = other.reads.take("favorites")
        other.machine.back()
        late.sink.complete(rawFavorites(favoritesWashers, favoritesStores))
        assertEquals(LaundryScreen.HOME, other.machine.state.screen)
        assertEquals(0, other.reads.calls.count { it.startsWith("store:") })
    }

    @Test fun twoWashersInOneRoomShareOneAvailabilityReadPerRefresh() {
        val f = Fixture().ready()
        f.machine.openFavorites()
        f.reads.take("favorites").sink.complete(rawFavorites(washers = """[
          {"id":"w1","name":"1","store":"东区8","storeId":"room"},
          {"id":"w2","name":"2","store":"东区8","storeId":"room"}
        ]"""))
        f.reads.take("store").sink.complete(okDevices(deviceRow("滚筒", 1, 2)))
        assertEquals(1, f.reads.calls.count { it.startsWith("store:") })
        assertFalse(f.machine.state.favorites.loading)
        assertEquals("空闲 1 占用 1", f.machine.state.favorites.statuses["washer:w2"])
    }

    @Test fun favoritesLoadReadOnlyListAndRefreshStatusesWithRealReads() {
        val f = Fixture().ready()
        assertTrue(f.machine.openFavorites().accepted)
        assertEquals(LaundryScreen.FAVORITES, f.machine.state.screen)
        assertEquals(listOf("favorites:"), f.reads.calls)
        assertTrue(f.machine.state.favorites.loading)
        assertTrue(f.machine.state.favorites.items.isEmpty())

        f.reads.take("favorites").sink.complete(rawFavorites(favoritesWashers, favoritesStores))
        val loading = f.machine.state.favorites
        // 复用既有 laundrySaved 口径：店铺 s1 已被洗衣机 w1 覆盖，不重复列出；只保留 s2。
        assertEquals(listOf("washer:w1", "washer:w2", "store:s2"), loading.items.map { it.key })
        assertEquals("查询中…", loading.statuses["washer:w1"])
        assertEquals("请在原页面查看设备状态", loading.statuses["washer:w2"])
        assertEquals("查询中…", loading.statuses["store:s2"])
        assertTrue(loading.loading)
        assertFalse(loading.toString().contains("SECRET-QR"))

        // 真实查询顺序：w1 先查所属店铺 s1（deviceTypeId 0），再查店铺收藏 s2。
        assertEquals("store", f.reads.pending[0].kind)
        assertEquals("s1|0|东区-8号楼2楼1号机", f.reads.pending[0].key)
        f.reads.take("store", "s1|0|东区-8号楼2楼1号机").sink.complete(okDevices(
            deviceRow("滚筒", 2, 5),
        ))
        assertEquals("空闲 2 占用 3", f.machine.state.favorites.statuses["washer:w1"])
        assertEquals("s2|0|西区-7B5楼1", f.reads.pending.single().key)
        f.reads.take("store", "s2|0|西区-7B5楼1").sink.complete(LaundryReadReply.Ok(
            JSONObject().put("devices", JSONArray()),
        ))
        val done = f.machine.state.favorites
        assertFalse(done.loading)
        assertTrue(done.loaded)
        assertEquals("空闲 2 占用 3", done.statuses["washer:w1"])
        assertEquals("请在原页面查看设备状态", done.statuses["washer:w2"])
        assertEquals("状态待确认", done.statuses["store:s2"])
        assertNull(done.issue)
        assertEquals(openTime, done.updatedAt)

        // 洗衣机收藏：原生打开所属洗衣房（真实 storeAvailability）；缺少洗衣房信息时明确拒绝，不再走旧页。
        assertTrue(f.machine.openFavorite("washer:w1").accepted)
        assertEquals(LaundryScreen.STORE, f.machine.state.screen)
        assertEquals(LaundryStoreOrigin.FAVORITES, f.machine.state.store!!.origin)
        f.reads.take("store", "s1|0|东区-8号楼2楼1号机").sink.complete(okDevices(deviceRow("滚筒", 2, 5)))
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.FAVORITES, f.machine.state.screen)
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openFavorite("washer:w2")).reason)
        assertTrue(f.machine.state.favorites.issue!!.contains("缺少洗衣房信息"))
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openFavorite("washer:missing")).reason)

        // 店铺收藏：原生只读页，真实 storeAvailability；返回恢复收藏状态。
        assertTrue(f.machine.openFavorite("store:s2").accepted)
        assertEquals(LaundryScreen.STORE, f.machine.state.screen)
        assertEquals(LaundryStoreOrigin.FAVORITES, f.machine.state.store!!.origin)
        assertEquals("store:s2|0|西区-7B5楼1", f.reads.calls.last())
        f.reads.take("store", "s2|0|西区-7B5楼1").sink.complete(okDevices(
            deviceRow("滚筒", 2, 5),
        ))
        assertEquals("洗衣房", f.machine.state.store!!.display!!.status)
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.FAVORITES, f.machine.state.screen)
        assertEquals("空闲 2 占用 3", f.machine.state.favorites.statuses["store:s2"])
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
    }

    @Test fun favoritesRefreshRejectsDuplicatesAndReportsAllFailures() {
        val f = Fixture().ready()
        f.machine.openFavorites()
        f.reads.take("favorites").sink.complete(rawFavorites("[]", """[{"id":"s1","name":"东区-8号楼2楼1号机","deviceTypeId":3}]"""))
        f.reads.take("store", "s1|3|东区-8号楼2楼1号机").sink.complete(okDevices(deviceRow("滚筒", 1, 4)))
        assertEquals("空闲 1 占用 3", f.machine.state.favorites.statuses["store:s1"])
        assertNull(f.machine.state.favorites.issue)
        assertEquals(openTime, f.machine.state.favorites.updatedAt)

        f.now = openTime + 60_000
        assertTrue(f.machine.refreshFavorites().accepted)
        assertEquals("查询中…", f.machine.state.favorites.statuses["store:s1"])
        assertTrue(f.machine.state.favorites.loading)
        val calls = f.reads.calls.size
        assertEquals(LaundryRejection.Busy, rejected(f.machine.refreshFavorites()).reason)
        assertEquals(calls, f.reads.calls.size)
        f.reads.take("store", "s1|3|东区-8号楼2楼1号机").sink.complete(LaundryReadReply.Failed("请求太频繁，请稍后重试"))
        val failed = f.machine.state.favorites
        assertFalse(failed.loading)
        assertEquals("查询失败", failed.statuses["store:s1"])
        assertEquals("请求太频繁，请稍后重试", failed.issue)
        assertEquals(openTime, failed.updatedAt) // 无成功刷新，不推进更新时间

        // 再刷新成功：恢复真实状态并推进更新时间。
        assertTrue(f.machine.refreshFavorites().accepted)
        f.reads.take("store", "s1|3|东区-8号楼2楼1号机").sink.complete(okDevices(deviceRow("滚筒", 2, 4)))
        val refreshed = f.machine.state.favorites
        assertNull(refreshed.issue)
        assertEquals("空闲 2 占用 2", refreshed.statuses["store:s1"])
        assertEquals(openTime + 60_000, refreshed.updatedAt)
    }

    @Test fun emptyFavoritesReloadFromHostAndNoLiveQueryItemsDoNotRead() {
        val f = Fixture().ready()
        assertTrue(f.machine.openFavorites().accepted)
        f.reads.take("favorites").sink.complete(rawFavorites())
        var favorites = f.machine.state.favorites
        assertTrue(favorites.loaded)
        assertFalse(favorites.loading)
        assertTrue(favorites.items.isEmpty())
        assertEquals(openTime, favorites.updatedAt)
        assertTrue(f.reads.pending.isEmpty())

        // 空收藏刷新：重读收藏列表。
        assertTrue(f.machine.refreshFavorites().accepted)
        assertEquals(listOf("favorites:", "favorites:"), f.reads.calls)
        f.reads.take("favorites").sink.complete(rawFavorites(
            washers = """[{"id":"w2","name":"波轮 2号","store":"","storeId":""}]""",
        ))
        favorites = f.machine.state.favorites
        assertEquals(listOf("washer:w2"), favorites.items.map { it.key })
        assertFalse(favorites.loading)
        assertEquals("请在原页面查看设备状态", favorites.statuses["washer:w2"])
        assertEquals(openTime, favorites.updatedAt)
        assertTrue(f.reads.pending.isEmpty())
        // 只有洗衣机且无 storeId：不发起任何 storeAvailability 请求。
        assertEquals(listOf("favorites:", "favorites:"), f.reads.calls)

        // 打开无 storeId 的洗衣机收藏：原生明确拒绝（不再走旧页）。
        assertEquals(LaundryRejection.NotAvailable, rejected(f.machine.openFavorite("washer:w2")).reason)
        assertTrue(f.machine.state.favorites.issue!!.contains("缺少洗衣房信息"))
        assertEquals(LaundryScreen.FAVORITES, f.machine.state.screen)
    }

    @Test fun favoritesRefusalMalformedPayloadAndBackDuringRefresh() {
        val f = Fixture().ready()
        f.reads.refuseNext = true
        val refused = rejected(f.machine.openFavorites())
        assertEquals(LaundryRejection.HostFailed, refused.reason)
        assertEquals(LaundryScreen.FAVORITES, f.machine.state.screen)
        assertFalse(f.machine.state.favorites.loading)
        assertEquals("收藏暂时无法读取，请稍后重试。", f.machine.state.favorites.issue)

        // 重试：空列表刷新重读；畸形数据不猜测内容，按空收藏展示并提示。
        assertTrue(f.machine.refreshFavorites().accepted)
        f.reads.take("favorites").sink.complete(rawFavorites(washers = "not-json", stores = "[]"))
        val malformed = f.machine.state.favorites
        assertTrue(malformed.loaded)
        assertTrue(malformed.items.isEmpty())
        assertFalse(malformed.loading)
        assertEquals("收藏数据格式异常，已按空收藏展示，请刷新重试。", malformed.issue)
        assertTrue(f.reads.pending.isEmpty())

        // 进入收藏并收到列表；在途状态查询时返回：迟到回包被忽略。
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.openFavorites().accepted)
        assertEquals(listOf("favorites:", "favorites:", "favorites:"), f.reads.calls)
        f.reads.take("favorites").sink.complete(rawFavorites("[]", """[{"id":"s1","name":"东区-8号楼2楼1号机","deviceTypeId":3}]"""))
        val query = f.reads.take("store", "s1|3|东区-8号楼2楼1号机")
        assertTrue(f.machine.back())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertFalse(f.machine.state.favorites.loading)
        query.sink.complete(okDevices(deviceRow("滚筒", 0, 1)))
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertEquals("查询中…", f.machine.state.favorites.statuses["store:s1"])
    }

    @Test fun homeFavoritesAreReadOnlyAndLateHomeRepliesCannotOpenADifferentPage() {
        val f = Fixture().ready()
        assertTrue(f.machine.refreshHomeFavorites().accepted)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertEquals(LaundryRejection.Busy, rejected(f.machine.refreshHomeFavorites()).reason)
        f.reads.take("favorites").sink.complete(rawFavorites("[]", """[{"id":"s1","name":"东区-8号楼2楼1号机","deviceTypeId":3}]"""))
        f.reads.take("store", "s1|3|东区-8号楼2楼1号机").sink.complete(okDevices(deviceRow("滚筒", 1, 1)))
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.favorites.loaded)
        assertFalse(f.machine.state.favorites.loading)
        assertTrue(f.host.legacyCalls.isEmpty())

        assertTrue(f.machine.refreshHomeFavorites().accepted)
        val old = f.reads.take("favorites")
        assertTrue(f.machine.openNearby().accepted)
        old.sink.complete(rawFavorites("[]", """[{"id":"s2","name":"不应覆盖的迟到回包"}]"""))
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertTrue(f.machine.back())
        assertEquals(listOf("store:s1"), f.machine.state.favorites.items.map { it.key })
        assertFalse(f.machine.state.favorites.loading)
    }

    @Test fun savedWasherResolutionRequiresExactOneRecordAndARealQrField() {
        assertEquals("fixture-unique-qr", savedLaundryWasherQr(
            """[{"id":"w1","qrCode":"fixture-unique-qr"},{"id":"w2","qrCode":"another-qr"}]""", "w1"))
        assertNull(savedLaundryWasherQr("""[{"id":"w2","qrCode":"another-qr"}]""", "w1"))
        assertNull(savedLaundryWasherQr("""[{"id":"w1","qrCode":"qr"},{"id":"w1","qrCode":"another-qr"}]""", "w1"))
        assertNull(savedLaundryWasherQr("""[{"id":"w1","qrCode":"a\nb"}]""", "w1"))
        assertNull(savedLaundryWasherQr("""[{"id":"w1","storeId":"w1"}]""", "w1"))
    }

    @Test fun favoritesListUnauthorizedAndWasherLegacyRefusal() {
        val f = Fixture().ready()
        f.machine.openFavorites()
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        f.reads.take("favorites").sink.complete(LaundryReadReply.Unauthorized)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("登录已过期，请重新登录。", f.machine.state.notice)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)

        val g = Fixture().ready()
        g.machine.openFavorites()
        g.reads.take("favorites").sink.complete(rawFavorites(
            washers = """[{"id":"w1","name":"滚筒 1号","store":"东区-8号楼2楼1号机","storeId":""}]""",
        ))
        assertEquals(LaundryRejection.NotAvailable, rejected(g.machine.openFavorite("washer:w1")).reason)
        assertEquals(LaundryScreen.FAVORITES, g.machine.state.screen)
        assertTrue(g.machine.state.favorites.issue!!.contains("缺少洗衣房信息"))
    }

    // ---------------------------------------------------------------- 并发/同步回调/重置/关闭

    @Test fun synchronousReadCallbacksInsideReadAreAccepted() {
        val f = Fixture().ready()
        f.reads.auto = { kind, key ->
            when {
                kind == "building" && key == "东区8" -> okStores(storeRow("sync", "东区-8号楼2楼1号机", 1, 2))
                else -> null
            }
        }
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        val result = f.machine.selectBuilding("8号楼")
        assertTrue(result.accepted)
        val nearby = f.machine.state.nearby
        assertFalse(nearby.loading)
        assertTrue(nearby.loaded)
        assertEquals(listOf("sync"), nearby.rows.map { it.storeId })
        assertEquals(listOf("building:东区8"), f.reads.calls)
        assertTrue(f.reads.pending.isEmpty())
    }

    @Test fun refreshSessionWhileReadyKeepsScreenButExternalSignOutResets() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        assertTrue(f.machine.selectBuilding("8号楼").accepted)
        val call = f.reads.take("building", "东区8")
        // 宿主仍为已登录：刷新会话不打断页面与在途查询。
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals(LaundryArea.EAST, f.machine.state.nearby.area)
        assertTrue(f.machine.state.nearby.loading)
        call.sink.complete(okStores(storeRow("s1", "东区-8号楼2楼1号机")))
        assertTrue(f.machine.state.nearby.loaded)
        assertEquals(listOf("s1"), f.machine.state.nearby.rows.map { it.storeId })

        // 再次发起在途查询后，宿主报告外部退出：回到未登录并丢弃旧回包。
        assertTrue(f.machine.selectFloor("2").accepted)
        val late = f.reads.take("building", "东区8")
        // 外部退出（会话失效）：回到未登录并丢弃旧回包。
        f.host.session = LaundryHostSession(signedIn = false, phone = phone)
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("登录状态已失效，请重新登录。", f.machine.state.notice)
        late.sink.complete(okStores(storeRow("late", "东区-8号楼2楼2号机")))
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
    }

    @Test fun resetAndCloseDiscardInFlightReadsAndLateReplies() {
        val f = Fixture().ready()
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        f.machine.selectBuilding("8号楼")
        val buildingCall = f.reads.take("building", "东区8")
        assertTrue(f.machine.reset().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertEquals(LaundryArea.NONE, f.machine.state.nearby.area)
        assertTrue(f.machine.state.nearby.rows.isEmpty())
        // 重置前的迟到回包被忽略。
        buildingCall.sink.complete(okStores(storeRow("late", "东区-8号楼2楼1号机")))
        assertEquals(LaundryScreen.HOME, f.machine.state.screen)
        assertTrue(f.machine.state.nearby.rows.isEmpty())

        // 关闭后：动作被拒绝、迟到回包被忽略、返回交宿主。
        f.machine.openFavorites()
        val listCall = f.reads.take("favorites")
        f.machine.close()
        assertFalse(f.machine.back())
        assertEquals(LaundryRejection.Closed, rejected(f.machine.openNearby()).reason)
        assertEquals(LaundryRejection.Closed, rejected(f.machine.refreshSession()).reason)
        listCall.sink.complete(rawFavorites("[]", """[{"id":"s1","name":"东区-8号楼2楼1号机"}]"""))
        assertTrue(f.machine.state.favorites.items.isEmpty())
        assertTrue(f.reads.pending.isEmpty())
    }

    @Test fun stateCallbackPublishesChangesForCompose() {
        val f = Fixture().ready()
        val published = f.states.toList()
        assertTrue(published.isNotEmpty())
        assertEquals(LaundryGate.Ready("138****0000", true), published.last().gate)
        f.machine.openNearby()
        f.machine.selectArea(LaundryArea.EAST)
        f.machine.selectBuilding("8号楼")
        assertTrue(f.states.last().nearby.loading)
        f.reads.take("building", "东区8").sink.complete(okStores(storeRow("s1", "东区-8号楼2楼1号机")))
        assertTrue(f.states.last().nearby.loaded)
        assertFalse(f.states.last().nearby.loading)
        // 状态快照彼此独立，不会被后续变化就地修改。
        assertSame(published.last(), f.states[published.size - 1])
    }
    @Test fun pendingOrderKeepsReadyPageContextAndRestoresItAfterOrderClears() {
        val f = Fixture().loadedEight()
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        val rowsBefore = f.machine.state.nearby.rows

        // 订单写入后宿主回前台重读会话：门禁切到待处理订单，但原页面与列表上下文保留在状态中。
        f.host.session = LaundryHostSession(signedIn = true, phone = phone, orderId = "123456")
        assertTrue(f.machine.refreshSession().accepted)
        val pending = f.machine.state.gate as LaundryGate.Unavailable
        assertEquals(LaundryLegacyTarget.PendingOrder, pending.legacy)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals(rowsBefore, f.machine.state.nearby.rows)

        // 订单终态清理后再次刷新会话：回到原附近列表页面与同一份已加载列表，而不是被重置回首页。
        f.host.session = LaundryHostSession(signedIn = true, phone = phone)
        assertTrue(f.machine.refreshSession().accepted)
        assertTrue(f.machine.state.gate is LaundryGate.Ready)
        assertEquals(LaundryScreen.NEARBY, f.machine.state.screen)
        assertEquals(rowsBefore, f.machine.state.nearby.rows)
        assertEquals("东区 8号楼", f.machine.state.nearby.buildingLabel)
    }

}
