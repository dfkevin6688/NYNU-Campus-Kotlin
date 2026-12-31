package cn.nynu.campusdemo.feature.laundry.scan

import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryOrder

/**
 * AND-016 / AND-017：付款确认按“同会话 + 同订单”绑定；仅明确待付且无确认时允许获取付款参数；
 * 已有有效订单号时订单区无需扫码即可显示合法操作，且不伪造 scanned/设备资料。
 */
private val SCAN_ORDER_KEYS = setOf(
    "orderId", "orderDeviceId", "orderPending", "orderStoreId", "orderDeviceTypeId",
    "orderMacAddress", "orderModuleType", "orderServiceSubjectId", "orderAlipayUrl",
    "orderAlipayOrder", "orderPayConfirmed", "homeOrder", "orderSession",
)

class LaundryScanFlowTest {

    private class FakeEditor(private val store: MutableMap<String, Any>) : LaundryScanOrderEditor {
        override fun putString(key: String, value: String): LaundryScanOrderEditor {
            store[key] = value
            return this
        }

        override fun putInt(key: String, value: Int): LaundryScanOrderEditor {
            store[key] = value
            return this
        }

        override fun putBoolean(key: String, value: Boolean): LaundryScanOrderEditor {
            store[key] = value
            return this
        }

        override fun remove(key: String): LaundryScanOrderEditor {
            store.remove(key)
            return this
        }

        override fun removeOrder(): LaundryScanOrderEditor {
            SCAN_ORDER_KEYS.forEach(store::remove)
            return this
        }

        override fun commit(): Boolean = true
    }

    private class FakeSession(private val store: MutableMap<String, Any>) : LaundryScanSessionPort {
        var rev = 1L
        var valid = true
        var tokenValue = "fixture-token"
        var ownsOrder = true
        /** 模拟终态清理/付款确认落盘失败（commit 或门禁失败）。 */
        var failWrites = false

        override fun revision(): Long = rev
        override fun current(expected: Long): Boolean = valid && expected == rev
        override fun token(expected: Long): String = if (current(expected)) tokenValue else ""

        override fun session(): LaundryScanSessionInfo = LaundryScanSessionInfo(
            orderId = if (ownsOrder) store["orderId"] as? String ?: "" else "",
            orderPending = ownsOrder && (store["orderPending"] as? Boolean ?: false),
            phone = "138****0000",
        )

        override fun writeOrder(
            expected: Long,
            token: String,
            orderId: String?,
            action: (LaundryScanOrderEditor) -> Boolean,
        ): Boolean {
            if (failWrites) return false
            if (!current(expected) || token != tokenValue) return false
            if (orderId != null && (store["orderId"] as? String ?: "") != orderId) return false
            return action(FakeEditor(store))
        }
    }

    private class FakePrefs(private val store: MutableMap<String, Any>) : LaundryScanPrefsPort {
        var usageSaves = 0
        override fun getString(key: String, def: String): String = store[key] as? String ?: def
        override fun saveUsage(account: String, orderId: String) {
            if ((store["orderId"] as? String ?: "") == orderId && orderId.isNotEmpty()) usageSaves++
        }
    }

    private class FakeApi : LaundryScanApiPort {
        var detailThrows = false
        var detailMissingData = false
        /** null = 详情 data 缺少 status 字段。 */
        var detailStatus: Any? = 10
        /** null = 详情 data 缺少 remainTime 字段（未返回或非法值时不产生倒计时）。 */
        var detailRemainTime: Any? = null
        var payThrows = false
        var payMissingData = false
        var payStatus: Any? = 3
        var alipayThrows = false
        var alipayReply: JSONObject? = null
        var scanReply: JSONObject? = null
        var programsReply: JSONObject? = null
        var createReply: JSONObject? = null

        var alipayCalls = 0
        var orderDetailCalls = 0
        var lastPayCalls = 0
        var scanCalls = 0
        var programsCalls = 0
        var createCalls = 0

        private fun ok(data: JSONObject? = null): JSONObject {
            val reply = JSONObject().put("code", 0)
            if (data != null) reply.put("data", data)
            return reply
        }

        override fun scan(token: String, qrCode: String): JSONObject {
            scanCalls++
            return scanReply ?: ok(JSONObject().put("result", JSONObject().put("deviceId", "")))
        }

        override fun programs(token: String, deviceId: String): JSONObject {
            programsCalls++
            return programsReply ?: ok(JSONObject())
        }

        override fun createOrder(token: String, body: JSONObject): JSONObject {
            createCalls++
            return createReply ?: ok(JSONObject().put("orderId", "789"))
        }

        override fun orderDetail(token: String, orderId: String): JSONObject {
            orderDetailCalls++
            if (detailThrows) throw IOException("synthetic timeout")
            if (detailMissingData) return JSONObject().put("code", 0)
            val data = JSONObject()
            detailStatus?.let { data.put("status", it) }
            detailRemainTime?.let { data.put("remainTime", it) }
            return ok(data)
        }

        override fun alipay(token: String, orderId: String, subject: String, deviceId: String): JSONObject {
            alipayCalls++
            if (alipayThrows) throw IOException("synthetic timeout")
            alipayReply?.let { return it }
            return ok(JSONObject().put("payInfo", JSONObject().put("url", "alipays://platformapi/startapp?x=1")))
        }

        override fun lastPayStatus(token: String, orderId: String): JSONObject {
            lastPayCalls++
            if (payThrows) throw IOException("synthetic timeout")
            if (payMissingData) return JSONObject().put("code", 0)
            val data = JSONObject()
            payStatus?.let { data.put("status", it) }
            return ok(data)
        }

        override fun succeeded(reply: JSONObject): Boolean = reply.optInt("code", -1) == 0
    }

    private inner class Fixture(orderId: String? = "123", pending: Boolean = false) {
        val store = mutableMapOf<String, Any>(
            "orderDeviceId" to "dev1",
            "serviceSubjectId" to "subj1",
            "orderServiceSubjectId" to "subj1",
        )
        val session = FakeSession(store)
        val prefs = FakePrefs(store)
        val api = FakeApi()
        val states = mutableListOf<LaundryScanState>()
        val opened = mutableListOf<String>()
        val completed = mutableListOf<Pair<String, Int>>()
        var openResult = true
        var clockNow = 1_700_000_000_000L
        var nowReads = 0
        var queuedExecutor = false
        val queued = ArrayDeque<Runnable>()
        private val executor = Executor { runnable -> if (queuedExecutor) queued.addLast(runnable) else runnable.run() }

        init {
            if (orderId != null) store["orderId"] = orderId
            if (pending) store["orderPending"] = true
        }

        val controller = newController()
        val state: LaundryScanState get() = states.lastOrNull() ?: LaundryScanState()

        fun drain() {
            while (queued.isNotEmpty()) queued.removeFirst().run()
        }

        fun newController(): LaundryScanController = LaundryScanController(
            session, prefs, api,
            { url -> opened += url; openResult },
            { next -> states += next },
            executor, false, null,
            now = { nowReads++; clockNow },
            onOrderCompleted = { id, status -> completed += id to status },
        )

        fun payOnce() {
            api.detailStatus = 10
            controller.start()
            assertTrue("unpaid status 10 should be payable", laundryScanPayEnabled(state))
            controller.pay()
            assertEquals(1, api.alipayCalls)
            assertTrue(state.awaitingPay)
        }
    }

    private fun Fixture.detailOutcome(variant: String) {
        api.detailThrows = false
        api.detailMissingData = false
        api.detailStatus = 10
        when (variant) {
            "timeout" -> api.detailThrows = true
            "missing-data" -> api.detailMissingData = true
            "missing-status" -> api.detailStatus = null
            "10" -> api.detailStatus = 10
            "17" -> api.detailStatus = 17
            "20" -> api.detailStatus = 20
            "terminal" -> api.detailStatus = 50
            else -> error("unknown variant $variant")
        }
    }

    @Test fun confirmedPaymentNeverReopensPaymentAcrossDetailOutcomesOrReentry() {
        for (variant in listOf("timeout", "missing-data", "missing-status", "10", "17", "20", "terminal")) {
            val f = Fixture()
            f.payOnce()
            f.detailOutcome(variant)
            f.api.payStatus = 3
            f.controller.checkPay()

            assertEquals("[$variant] confirmation itself must not request pay arguments", 1, f.api.alipayCalls)
            assertFalse("[$variant] pay button must stay hidden after confirmation", laundryScanPayVisible(f.state) && variant != "terminal")
            repeat(3) { f.controller.pay() }
            assertEquals("[$variant] repeated clicks must not request pay arguments", 1, f.api.alipayCalls)

            // 主动查询/回前台也只查订单详情，不重新获取付款参数。
            f.controller.onResume()
            f.controller.refreshOrder()
            repeat(2) { f.controller.pay() }
            assertEquals("[$variant] query and resume must not request pay arguments", 1, f.api.alipayCalls)

            when (variant) {
                "timeout", "missing-data" -> {
                    assertTrue(f.state.checkedPay)
                    assertEquals("已确认支付，订单状态更新中，请稍后查询", f.state.message)
                    assertEquals("", f.state.error)
                    assertEquals("123", f.state.orderId)
                }
                "missing-status" -> {
                    assertTrue(f.state.checkedPay)
                    assertEquals(-1, f.state.orderStatus)
                    assertEquals("已确认支付，订单状态更新中，请稍后查询", f.state.message)
                }
                "10" -> {
                    assertTrue(f.state.checkedPay)
                    assertEquals(10, f.state.orderStatus)
                    assertEquals("已确认支付，订单状态更新中，请稍后查询", f.state.message)
                    assertEquals("已支付，等待订单更新", laundryScanStatusLabel(f.state.orderStatus, f.state.checkedPay))
                    val home = JSONObject(f.store["homeOrder"] as String)
                    assertEquals("home summary must reflect confirmed payment", "已支付，等待订单更新", home.getString("label"))
                    assertEquals("123", home.getString("id"))
                }
                "17" -> {
                    assertTrue(f.state.checkedPay)
                    assertEquals(17, f.state.orderStatus)
                    assertEquals("已确认支付，订单状态更新中，请稍后查询", f.state.message)
                    assertEquals("已支付，等待订单更新", laundryScanStatusLabel(f.state.orderStatus, f.state.checkedPay))
                }
                "20" -> {
                    assertTrue(f.state.checkedPay)
                    assertEquals(20, f.state.orderStatus)
                    assertTrue(f.state.awaitingStart)
                    assertFalse(laundryScanPayVisible(f.state))
                    assertTrue(laundryScanReopenVisible(f.state))
                    assertEquals("已支付，请在支付宝小程序中启动洗衣机", f.state.message)
                }
                "terminal" -> {
                    assertEquals("", f.state.orderId)
                    assertFalse(f.state.checkedPay)
                    assertFalse(laundryScanOrderVisible(f.state))
                    assertFalse(laundryScanPayVisible(f.state))
                    assertFalse(laundryScanReopenVisible(f.state))
                    assertNull(f.store["orderId"])
                    assertNull(f.store["orderPayConfirmed"])
                }
            }
            if (variant != "terminal") {
                assertFalse("[$variant] pay visible after confirmation", laundryScanPayVisible(f.state))
                assertFalse("[$variant] pay enabled after confirmation", laundryScanPayEnabled(f.state))
            }

            // 重进面板（新控制器、同会话/同订单/同持久化）：仍不得再次请求付款参数。
            val again = f.newController()
            again.start()
            repeat(3) { again.pay() }
            assertEquals("[$variant] re-entry must not request pay arguments", 1, f.api.alipayCalls)
            if (variant != "terminal") {
                assertFalse("[$variant] re-entry pay visible", laundryScanPayVisible(f.state))
                assertTrue("[$variant] re-entry remains confirmed", f.state.checkedPay)
            }
        }
    }

    @Test fun unpaidPendingOrderStaysOperableWithDoubleClickGuard() {
        val f = Fixture()
        f.api.detailStatus = 10
        f.controller.start()
        assertTrue(laundryScanOrderVisible(f.state))
        assertTrue(laundryScanPayVisible(f.state))
        assertTrue(laundryScanPayEnabled(f.state))
        assertEquals("订单待支付，请前往支付宝付款", f.state.message)

        f.controller.pay()
        assertEquals(1, f.api.alipayCalls)
        assertTrue(f.state.awaitingPay)
        assertEquals(1, f.opened.size)
        // 等待确认期间再次点击不得重复获取付款参数。
        assertTrue(laundryScanPayVisible(f.state))
        assertFalse(laundryScanPayEnabled(f.state))
        repeat(2) { f.controller.pay() }
        assertEquals(1, f.api.alipayCalls)

        // 查询未确认：仍保持等待确认，不重新开放付款参数。
        f.api.payStatus = 10
        f.controller.checkPay()
        assertFalse(f.state.checkedPay)
        assertTrue(f.state.awaitingPay)
        assertEquals("暂未确认付款，可稍后再查询", f.state.message)
        f.controller.pay()
        assertEquals(1, f.api.alipayCalls)

        // 正常未支付订单重进面板后仍可继续付款（没有被上一单/上次打开支付宝永久锁死）。
        val again = f.newController()
        again.start()
        assertTrue(laundryScanPayEnabled(f.state))
        again.pay()
        assertEquals(2, f.api.alipayCalls)
    }

    @Test fun initialReadFailureOrMissingStatusNeverAllowsPayment() {
        for (mode in listOf("timeout", "missing-data", "missing-status")) {
            val f = Fixture()
            when (mode) {
                "timeout" -> f.api.detailThrows = true
                "missing-data" -> f.api.detailMissingData = true
                "missing-status" -> f.api.detailStatus = null
            }
            f.controller.start()
            assertEquals("[$mode] restored order number", "123", f.state.orderId)
            assertEquals("[$mode] unknown status", -1, f.state.orderStatus)
            assertFalse("[$mode] pay visible", laundryScanPayVisible(f.state))
            assertFalse("[$mode] pay enabled", laundryScanPayEnabled(f.state))
            f.controller.pay()
            f.controller.onResume()
            f.controller.pay()
            assertEquals("[$mode] no payment arguments requested", 0, f.api.alipayCalls)

            // 查询入口保留：详情恢复为明确 10 后可正常操作。
            f.api.detailThrows = false
            f.api.detailMissingData = false
            f.api.detailStatus = 10
            f.controller.refreshOrder()
            assertEquals(10, f.state.orderStatus)
            assertTrue(laundryScanPayEnabled(f.state))
            assertEquals("", f.state.error)
        }
    }

    @Test fun switchingOrderDoesNotInheritPreviousPaymentConfirmation() {
        val f = Fixture()
        f.payOnce()
        f.api.detailStatus = 10
        f.api.payStatus = 3
        f.controller.checkPay()
        assertTrue(f.state.checkedPay)
        assertEquals("123", f.store["orderPayConfirmed"])
        assertEquals(1, f.api.alipayCalls)

        // 扫到另一张已有订单：旧订单确认不得继承，也不得阻止新订单正常待付。
        f.api.scanReply = okWithResult(JSONObject().put("deviceId", "dev2").put("orderId", "456")
            .put("storeId", "s2").put("storeName", "二店").put("deviceName", "2号机")
            .put("deviceTypeId", 2).put("moduleType", 1).put("createOrderEnabled", true))
        f.api.detailStatus = 10
        f.controller.scan("qr-456")
        assertEquals("456", f.state.orderId)
        assertEquals(10, f.state.orderStatus)
        assertFalse("new order must not inherit confirmation", f.state.checkedPay)
        assertNull("old marker must be cleared for new order", f.store["orderPayConfirmed"])
        assertTrue(laundryScanPayVisible(f.state))
        assertTrue(laundryScanPayEnabled(f.state))
        f.controller.pay()
        assertEquals(2, f.api.alipayCalls)

        // 新订单确认后只属于 456，不与 123 混用。
        f.api.detailStatus = 17
        f.api.payStatus = 3
        f.controller.checkPay()
        assertEquals("456", f.store["orderPayConfirmed"])
        assertFalse(laundryScanPayVisible(f.state))
    }

    @Test fun staleSessionRepliesCannotMutateNewOrder() {
        val f = Fixture()
        f.api.detailStatus = 10
        f.controller.start()
        assertTrue(laundryScanPayEnabled(f.state))
        val before = f.state
        // 账号切换/退出：vault 修订变化，新账号名下另有订单。
        f.session.rev = 2L
        f.store["orderId"] = "999"
        f.store["orderPayConfirmed"] = "999"

        f.api.detailStatus = 20
        f.controller.refreshOrder()
        f.controller.checkPay()
        f.controller.pay()
        assertEquals("stale session must not request payment arguments", 0, f.api.alipayCalls)
        assertEquals("stale session must not touch new account's order", "999", f.store["orderId"])
        assertEquals("999", f.store["orderPayConfirmed"])
        // 旧面板状态未被旧回包改写（仍停留在切号前快照，且 busy 已释放）。
        assertEquals("123", f.state.orderId)
        assertEquals(before.orderStatus, f.state.orderStatus)
        assertFalse(f.state.busy)
    }

    @Test fun restoredOrderAreaWorksWithoutScanningAndNeverFabricatesDeviceData() {
        // 10 明确未支付：可继续付款 + 查询。
        val pending = Fixture()
        pending.api.detailStatus = 10
        pending.controller.start()
        assertFalse("restore must not fake scanned", pending.state.scanned)
        assertTrue(laundryScanOrderVisible(pending.state))
        assertEquals("", pending.state.deviceId)
        assertTrue(pending.state.programs.isEmpty())
        assertTrue(laundryScanPayVisible(pending.state))
        assertTrue(laundryScanPayEnabled(pending.state))

        // 17 仅核对：可查询，不可付款。
        val confirming = Fixture()
        confirming.api.detailStatus = 17
        confirming.controller.start()
        assertTrue(laundryScanOrderVisible(confirming.state))
        assertFalse(laundryScanPayVisible(confirming.state))
        assertEquals("123", confirming.state.orderId)
        confirming.controller.pay()
        assertEquals(0, confirming.api.alipayCalls)

        // 20 可返回启动，不可付款。
        val paid = Fixture()
        paid.api.detailStatus = 20
        paid.controller.start()
        assertTrue(laundryScanOrderVisible(paid.state))
        assertTrue(laundryScanReopenVisible(paid.state))
        assertFalse(laundryScanPayVisible(paid.state))
        paid.controller.pay()
        assertEquals(0, paid.api.alipayCalls)

        // 超时仍可查询，查询成功后恢复合法操作。
        val slow = Fixture()
        slow.api.detailThrows = true
        slow.controller.start()
        assertTrue(laundryScanOrderVisible(slow.state))
        assertFalse(laundryScanPayVisible(slow.state))
        assertTrue(slow.state.error.isNotBlank())
        slow.api.detailThrows = false
        slow.api.detailStatus = 10
        slow.controller.refreshOrder()
        assertEquals(10, slow.state.orderStatus)
        assertEquals("", slow.state.error)
        assertTrue(laundryScanPayVisible(slow.state))

        // 终态不显示支付，并清理订单区。
        val done = Fixture()
        done.api.detailStatus = 51
        done.controller.start()
        assertFalse(laundryScanOrderVisible(done.state))
        assertFalse(laundryScanPayVisible(done.state))
        assertFalse(laundryScanReopenVisible(done.state))
        assertNull(done.store["orderId"])
        assertTrue(done.state.message.contains("订单已结束"))
    }

    @Test fun pendingMarkerWithoutOrderIdStaysUntouchedAndCannotCreateOrder() {
        val f = Fixture(orderId = null, pending = true)
        f.controller.start()
        assertEquals("", f.state.orderId)
        assertFalse(laundryScanOrderVisible(f.state))
        assertFalse(laundryScanPayVisible(f.state))
        assertFalse(f.state.scanned)
        assertEquals("存在待核对的下单记录，请重新扫码查询已有订单", f.state.message)
        assertEquals(true, f.store["orderPending"])

        f.controller.pay()
        f.controller.createOrder()
        assertEquals(0, f.api.alipayCalls)
        assertEquals(0, f.api.createCalls)
        assertEquals("pending marker must not be cleared on restore", true, f.store["orderPending"])
        assertNull(f.store["orderId"])
    }

    @Test fun normalScanAndFavoriteEntryStillWork() {
        val f = Fixture(orderId = null)
        f.api.scanReply = okWithResult(JSONObject().put("deviceId", "devA").put("orderId", "")
            .put("storeId", "s1").put("storeName", "一店").put("deviceName", "A1")
            .put("deviceTypeId", 2).put("moduleType", 1).put("createOrderEnabled", true))
        f.api.programsReply = JSONObject().put("code", 0).put("data", JSONObject()
            .put("storeId", "s1").put("deviceTypeId", 2).put("moduleType", 1)
            .put("isWashTemperatureEnable", false).put("isForceDetergent", false)
            .put("deviceWashModel", JSONArray().put(JSONObject().put("workModelId", 7)
                .put("workModelName", "标准洗").put("time", "30").put("cents", 300).put("isDefault", 1))))
        f.api.detailStatus = 10
        f.controller.scan("qr-A")
        assertTrue(f.state.scanned)
        assertEquals("devA", f.state.deviceId)
        assertEquals(1, f.state.programs.size)
        assertFalse(laundryScanOrderVisible(f.state))

        f.controller.createOrder()
        assertEquals(1, f.api.createCalls)
        assertEquals("789", f.state.orderId)
        assertEquals(10, f.state.orderStatus)
        assertTrue(laundryScanPayVisible(f.state))
        assertTrue(laundryScanPayEnabled(f.state))
        assertFalse("new order has no confirmation", f.state.checkedPay)
    }

    @Test fun screenOrderAreaIsIndependentFromScanFlagAndUsesSharedPolicy() {
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val file = roots.map { File(it, "cn/nynu/campusdemo/feature/laundry/scan/LaundryScanScreen.kt") }
            .firstOrNull { it.isFile } ?: error("LaundryScanScreen.kt not found from ${File(".").absolutePath}")
        val source = file.readText()
        assertTrue(source.contains("laundryScanOrderVisible(state)"))
        assertTrue(source.contains("laundryScanPayVisible(state)"))
        assertTrue(source.contains("laundryScanPayEnabled(state)"))
        assertTrue(source.contains("laundryScanReopenVisible(state)"))
        assertTrue(source.contains("laundryScanStatusLabel(it, state.checkedPay)"))
        assertFalse("old status<0 pay condition must be gone", source.contains("state.orderStatus == 10 || state.orderStatus < 0"))
        assertFalse("local duplicated status label must be gone", source.contains("private fun orderStatusLabel"))
        // 订单区位于 scanned 设备块之外：扫不到码的恢复路径也能显示。
        val scannedAt = source.indexOf("if (state.scanned) {")
        val orderAt = source.indexOf("if (laundryScanOrderVisible(state)) {")
        assertTrue(scannedAt >= 0 && orderAt > scannedAt)
        val deviceBlock = source.substring(scannedAt, orderAt)
        assertTrue("order area must not be nested inside scanned block", deviceBlock.count { it == '{' } == deviceBlock.count { it == '}' })
        assertTrue("scanned block only wraps device/program area", deviceBlock.contains("确认下单") && !deviceBlock.contains("查询支付 / 订单状态"))
    }

    private fun okWithResult(result: JSONObject): JSONObject =
        JSONObject().put("code", 0).put("data", JSONObject().put("result", result))

    // ---------------------------------------------------------------- LAUNDRY-01 剩余时间 / 查单节奏 / 终态自动返回

    @Test fun paidOrderShowsServerRemainingThenTerminalAutoCompletesOnce() {
        val f = Fixture()
        f.clockNow = 1_700_000_000_000L
        f.api.detailStatus = 10
        f.controller.start()
        assertTrue(laundryScanPayEnabled(f.state))
        f.controller.pay()
        assertTrue(f.state.awaitingPay)

        // 支付等待 → 服务端确认付款（lastPayStatus=3）后转订单详情复查，进入待启动。
        f.api.detailStatus = 20
        f.api.detailRemainTime = 600 // 待启动阶段即使回包带 remainTime，也不能提前开始倒计时
        f.api.payStatus = 3
        f.controller.checkPay()
        assertEquals(20, f.state.orderStatus)
        assertTrue(f.state.checkedPay)
        assertFalse(f.state.awaitingPay)
        assertTrue(f.state.awaitingStart)
        assertEquals("已支付，待启动", laundryScanStatusLabel(f.state.orderStatus, f.state.checkedPay))
        assertEquals(0L, f.state.remainUntil)
        assertEquals(0L, JSONObject(f.store["homeOrder"] as String).getLong("remainUntil"))
        assertEquals("已支付，待启动", JSONObject(f.store["homeOrder"] as String).getString("label"))

        // 回到应用后开始洗衣：服务端 status=40 且 remainTime=600 秒；同一份回包只换算一次。
        f.clockNow = 1_700_000_100_000L
        f.api.detailStatus = 40
        f.api.detailRemainTime = 600
        f.nowReads = 0
        f.controller.onResume()
        assertEquals(40, f.state.orderStatus)
        assertEquals("洗衣中", laundryScanStatusLabel(f.state.orderStatus, f.state.checkedPay))
        assertEquals(f.clockNow + 600_000L, f.state.remainUntil)
        assertEquals("UI 与持久化共用同一次换算", 1, f.nowReads)
        val home = JSONObject(f.store["homeOrder"] as String)
        assertEquals(f.state.remainUntil, home.getLong("remainUntil"))
        assertEquals("洗衣中", home.getString("label"))
        assertEquals("剩余 10 分钟", laundryScanRemainingText(f.state.remainUntil, 40, f.clockNow))
        assertEquals("剩余 1 分钟", laundryScanRemainingText(f.state.remainUntil, 40, f.state.remainUntil - 60_000L))
        assertEquals("不足 1 分钟", laundryScanRemainingText(f.state.remainUntil, 40, f.state.remainUntil - 30_000L))
        assertEquals(8_000L, laundryScanOrderPollDelayMs(f.state, f.state.remainUntil - 8_000L))
        assertEquals(LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(f.state, f.clockNow))

        // 服务端明确返回终态 50：清理本地订单摘要/付款确认/关联记录，并只发出一次完成事件。
        f.api.detailStatus = 50
        f.api.detailRemainTime = null
        f.controller.refreshOrder(silent = true)
        assertEquals("", f.state.orderId)
        assertEquals(50, f.state.orderStatus)
        assertFalse(f.state.checkedPay)
        assertFalse(f.state.awaitingStart)
        assertEquals(0L, f.state.remainUntil)
        assertFalse(laundryScanOrderVisible(f.state))
        assertTrue(f.state.message.contains("订单已结束"))
        assertNull(f.store["orderId"])
        assertNull(f.store["homeOrder"])
        assertNull(f.store["orderPayConfirmed"])
        assertNull(f.store["orderPending"])
        assertNull(f.store["orderSession"])
        assertEquals(listOf("123" to 50), f.completed)

        // 之后重复回前台/复查既不会复活订单，也不会再次回调完成事件或重新请求付款。
        f.controller.refreshOrder(silent = true)
        f.controller.onResume()
        assertEquals(listOf("123" to 50), f.completed)
        assertEquals("", f.state.orderId)
        assertEquals(1, f.api.alipayCalls)
    }

    @Test fun terminalCleanupFailureKeepsOrderAndEmitsNoCompletionEvent() {
        val f = Fixture()
        f.clockNow = 1_700_000_000_000L
        f.api.detailStatus = 40
        f.api.detailRemainTime = 120
        f.controller.start()
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 120_000L, f.state.remainUntil)
        val messageBefore = f.state.message

        // 终态清理持久化失败：不当成已完成、不回调完成事件，保留本地订单与当前可确认的状态。
        f.session.failWrites = true
        f.api.detailStatus = 50
        f.controller.refreshOrder(silent = true)
        assertEquals("123", f.store["orderId"])
        assertNotNull(f.store["homeOrder"])
        assertEquals("123", f.state.orderId)
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 120_000L, f.state.remainUntil)
        assertEquals(messageBefore, f.state.message)
        assertTrue(f.completed.isEmpty())

        // 持久化恢复后重试成功：才清理并回调一次。
        f.session.failWrites = false
        f.controller.refreshOrder(silent = true)
        assertNull(f.store["orderId"])
        assertNull(f.store["homeOrder"])
        assertEquals("", f.state.orderId)
        assertEquals(50, f.state.orderStatus)
        assertEquals(listOf("123" to 50), f.completed)
    }

    @Test fun closingPanelHandsOrderToPendingWatcherWhichStillRecoversOnTerminal() {
        val f = Fixture()
        f.clockNow = 1_700_000_000_000L
        f.api.detailStatus = 40
        f.api.detailRemainTime = 120
        f.controller.start()
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 120_000L, f.state.remainUntil)

        // 用户普通关闭订单弹窗：面板控制器关闭，订单记录保留；待处理页的 watcher 接管查单。
        f.controller.close()
        val watcher = f.newController()
        watcher.start()
        assertEquals("123", f.state.orderId)
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 120_000L, f.state.remainUntil)
        assertTrue(f.completed.isEmpty())

        // watcher 继续按节奏复查；服务端返回终态后才清理并回调完成事件（宿主据此刷新会话回到原页面）。
        f.api.detailStatus = 51
        f.api.detailRemainTime = null
        watcher.refreshOrder(silent = true)
        assertEquals("", f.state.orderId)
        assertEquals(51, f.state.orderStatus)
        assertNull(f.store["orderId"])
        assertNull(f.store["homeOrder"])
        assertEquals(listOf("123" to 51), f.completed)
        watcher.close()
    }

    @Test fun missingOrInvalidRemainTimeAndQueryFailureNeverFabricateCountdownOrCompletion() {
        val f = Fixture()
        f.clockNow = 1_700_000_000_000L
        f.api.detailStatus = 40
        f.api.detailRemainTime = null
        f.controller.start()
        assertEquals(40, f.state.orderStatus)
        assertEquals(0L, f.state.remainUntil)
        assertNull(laundryScanRemainingText(f.state.remainUntil, f.state.orderStatus, f.clockNow))
        assertEquals(0L, JSONObject(f.store["homeOrder"] as String).getLong("remainUntil"))

        for (bad in listOf<Any>(-5, 0, "abc", JSONObject.NULL)) {
            f.api.detailRemainTime = bad
            f.controller.refreshOrder(silent = true)
            assertEquals("[$bad] invalid remainTime must not create deadline", 0L, f.state.remainUntil)
            assertEquals(40, f.state.orderStatus)
        }

        // 有效时间后查询失败：保留当前可确认的状态与截止时间，不显示错误、不视作完成。
        f.api.detailRemainTime = 90
        f.controller.refreshOrder(silent = true)
        val deadline = f.state.remainUntil
        assertEquals(f.clockNow + 90_000L, deadline)
        val messageBefore = f.state.message
        f.api.detailThrows = true
        f.controller.refreshOrder(silent = true)
        assertEquals(40, f.state.orderStatus)
        assertEquals(deadline, f.state.remainUntil)
        assertEquals(messageBefore, f.state.message)
        assertEquals("", f.state.error)
        assertTrue(f.completed.isEmpty())
        assertNotNull(f.store["orderId"])
        assertFalse(f.state.busy)

        // 恢复联网后按节奏重试：服务器仍显示运行但给出新的剩余时间 → 更新截止时间，仍不算完成。
        f.api.detailThrows = false
        f.clockNow += 30_000L
        f.api.detailRemainTime = 120
        f.controller.refreshOrder(silent = true)
        assertEquals(f.clockNow + 120_000L, f.state.remainUntil)
        assertEquals(40, f.state.orderStatus)
        assertTrue(f.completed.isEmpty())
        assertEquals("123", f.store["orderId"])
    }

    @Test fun repeatedResumeAndInFlightQueriesNeverRunSameOrderConcurrently() {
        val f = Fixture()
        f.clockNow = 1_700_000_000_000L
        f.api.detailStatus = 40
        f.api.detailRemainTime = 300
        f.controller.start()
        val callsAfterStart = f.api.orderDetailCalls
        f.queuedExecutor = true
        try {
            // 多次回前台/定时触发：只发出一个订单详情请求，静默复查不闪 busy。
            f.controller.refreshOrder(silent = true)
            f.controller.onResume()
            f.controller.refreshOrder(silent = true)
            assertEquals(1, f.queued.size)
            assertEquals(callsAfterStart, f.api.orderDetailCalls)
            assertFalse("silent recheck must not flash busy", f.state.busy)
            f.drain()
            assertEquals(callsAfterStart + 1, f.api.orderDetailCalls)
            assertEquals(f.clockNow + 300_000L, f.state.remainUntil)

            // 前一次完成后的下一次回前台立即复查，仍是一次一个请求。
            f.api.detailRemainTime = 280
            f.clockNow += 20_000L
            f.controller.onResume()
            assertEquals(1, f.queued.size)
            f.drain()
            assertEquals(callsAfterStart + 2, f.api.orderDetailCalls)
            assertEquals(f.clockNow + 280_000L, f.state.remainUntil)
            assertFalse(f.state.busy)
        } finally {
            f.queuedExecutor = false
            f.drain()
        }
    }

    @Test fun staleTerminalReplyAfterAccountSwitchOrOrderChangeCannotClearOrComplete() {
        val f = Fixture()
        f.api.detailStatus = 10
        f.controller.start()
        // 切号：旧会话回执（终态）不得清理新账号的订单，也不得触发完成事件。
        f.session.rev = 2L
        f.store["orderId"] = "999"
        f.store["orderPayConfirmed"] = "999"
        f.store["homeOrder"] = JSONObject().put("id", "999").put("label", "洗衣中").put("remainUntil", 1L).toString()
        f.api.detailStatus = 50
        f.controller.refreshOrder(silent = true)
        assertEquals("999", f.store["orderId"])
        assertEquals("999", f.store["orderPayConfirmed"])
        assertNotNull(f.store["homeOrder"])
        assertEquals("123", f.state.orderId)
        assertTrue(f.completed.isEmpty())

        // 同会话切到另一张订单后，旧订单的迟到终态回包也不能清理新订单或回调完成事件。
        val g = Fixture()
        g.api.detailStatus = 20
        g.controller.start()
        g.api.detailStatus = 50
        g.queuedExecutor = true
        g.controller.refreshOrder(silent = true) // 旧订单 123 的复查在途
        g.store["orderId"] = "456"
        g.store["homeOrder"] = JSONObject().put("id", "456").put("label", "洗衣中").toString()
        g.drain()
        assertEquals("456", g.store["orderId"])
        assertNotNull(g.store["homeOrder"])
        assertEquals("123", g.state.orderId)
        assertTrue(g.completed.isEmpty())
    }

    @Test fun pendingPageAndPanelShareSinglePollingOwnerAndCountdownPolicy() {
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        fun source(rel: String): String = roots.map { File(it, rel) }.firstOrNull { it.isFile }?.readText()
            ?: error("$rel not found from ${File(".").absolutePath}")
        val slice = source("cn/nynu/campusdemo/feature/laundry/LaundrySliceScreen.kt")
        val scanScreen = source("cn/nynu/campusdemo/feature/laundry/scan/LaundryScanScreen.kt")

        // 订单面板提升到门禁分支之外；待处理页只在面板关闭后接管查单，避免两处同时轮询同一订单。
        assertTrue(slice.contains("orderPanel by remember"))
        assertTrue(slice.contains("LaundryPendingOrderWatcher("))
        assertTrue(slice.contains("if (orderPanel == null && pending?.legacy == LaundryLegacyTarget.PendingOrder)"))
        // 收藏、首页扫码、待处理页三个入口都打开同一个顶层订单面板。
        assertTrue(slice.contains("LaundryOrderPanelRequest(favoriteDeviceId = entry.id)"))
        assertTrue(slice.contains("LaundryOrderPanelRequest(initialQr = qr)"))
        assertTrue(slice.contains("orderPanel = LaundryOrderPanelRequest()"))
        assertEquals(
            "only one LaundryScanPanel call site",
            1,
            Regex("LaundryScanPanel\\(").findAll(slice).count(),
        )
        assertFalse("pending page must not host a second panel", slice.contains("if (orderOpen)"))

        // 面板与待处理页统一走同一轮询/倒计时策略。
        assertTrue(scanScreen.contains("LaundryScanOrderPolling(controller, state)"))
        assertTrue(scanScreen.contains("laundryScanShouldPollOrder(current)"))
        assertTrue(scanScreen.contains("laundryScanOrderPollDelayMs(current"))
        assertTrue(scanScreen.contains("laundryScanRemainingText(remainUntil, remainStatus, now)"))
        assertTrue(scanScreen.contains("remainingText"))
        // 倒计时归零触发一次复查，终态仍只由服务端状态决定。
        assertTrue(scanScreen.contains("controller.refreshOrder(silent = true)"))
        assertTrue(scanScreen.contains("LaundryPendingOrderWatcher"))
    }


    // ---------------------------------------------------------------- 二轮补修：恢复的 17 状态继续自动核对

    @Test fun restored17WithoutLocalConfirmationPollsTo40ThenTerminalAutoCompletes() {
        val f = Fixture(orderId = "123")
        f.clockNow = 1_700_000_000_000L
        // 本机付款确认尚未写入（如冷启动/重进面板），第一次 orderDetail 返回 17。
        assertNull(f.store["orderPayConfirmed"])
        f.api.detailStatus = 17
        f.controller.start()
        assertEquals(17, f.state.orderStatus)
        assertEquals("123", f.state.orderId)
        assertFalse("no local payment confirmation is invented", f.state.checkedPay)
        assertNull(f.store["orderPayConfirmed"])
        assertFalse(laundryScanPayVisible(f.state))
        assertFalse(laundryScanPayEnabled(f.state))
        assertTrue("restored 17 must keep polling without local confirmation", laundryScanShouldPollOrder(f.state))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(f.state, f.clockNow))
        f.controller.pay()
        assertEquals("17 is not payable", 0, f.api.alipayCalls)

        // 下一拍（6 秒节奏）：服务端从 17 走到 20，仍接着核对。
        f.clockNow += LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS
        f.api.detailStatus = 20
        f.controller.refreshOrder(silent = true)
        assertEquals(20, f.state.orderStatus)
        assertTrue(laundryScanShouldPollOrder(f.state))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(f.state, f.clockNow))

        // 再一拍：20 → 40（洗衣中），显示服务端换算的剩余时间。
        f.clockNow += LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS
        f.api.detailStatus = 40
        f.api.detailRemainTime = 600
        f.controller.refreshOrder(silent = true)
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 600_000L, f.state.remainUntil)
        assertEquals("洗衣中", laundryScanStatusLabel(f.state.orderStatus, f.state.checkedPay))
        assertEquals("剩余 10 分钟", laundryScanRemainingText(f.state.remainUntil, 40, f.clockNow))
        assertEquals("洗衣中", JSONObject(f.store["homeOrder"] as String).getString("label"))
        assertEquals(f.state.remainUntil, JSONObject(f.store["homeOrder"] as String).getLong("remainUntil"))
        assertTrue(laundryScanShouldPollOrder(f.state))
        assertTrue(f.completed.isEmpty())

        // 最后一拍：服务端明确 50，清理持久化成功后只回调一次完成事件（宿主收起面板回到原页面）。
        f.api.detailStatus = 50
        f.api.detailRemainTime = null
        f.controller.refreshOrder(silent = true)
        assertEquals("", f.state.orderId)
        assertEquals(50, f.state.orderStatus)
        assertFalse(laundryScanShouldPollOrder(f.state))
        assertNull(f.store["orderId"])
        assertNull(f.store["homeOrder"])
        assertNull(f.store["orderPayConfirmed"])
        assertEquals(listOf("123" to 50), f.completed)
        // 之后不再复活或重复回调。
        f.controller.refreshOrder(silent = true)
        assertEquals(listOf("123" to 50), f.completed)
    }

    @Test fun pendingWatcherWithoutPanelRecoversRestored17ThroughToTerminal() {
        // 弹窗从未打开：本机只有已存订单号，没有付款确认；待处理页的 watcher 接管查单。
        val f = Fixture(orderId = "123")
        f.clockNow = 1_700_000_000_000L
        assertNull(f.store["orderPayConfirmed"])
        f.api.detailStatus = 17
        val watcher = f.newController()
        watcher.start()
        assertEquals(17, f.state.orderStatus)
        assertEquals("123", f.state.orderId)
        assertFalse(f.state.checkedPay)
        assertTrue("pending page must keep polling 17", laundryScanShouldPollOrder(f.state))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(f.state, f.clockNow))

        f.clockNow += LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS
        f.api.detailStatus = 40
        f.api.detailRemainTime = 300
        watcher.refreshOrder(silent = true)
        assertEquals(40, f.state.orderStatus)
        assertEquals(f.clockNow + 300_000L, f.state.remainUntil)
        assertEquals("剩余 5 分钟", laundryScanRemainingText(f.state.remainUntil, 40, f.clockNow))
        assertTrue(f.completed.isEmpty())

        f.api.detailStatus = 50
        f.api.detailRemainTime = null
        watcher.refreshOrder(silent = true)
        assertEquals("", f.state.orderId)
        assertEquals(50, f.state.orderStatus)
        assertNull(f.store["orderId"])
        assertNull(f.store["homeOrder"])
        assertEquals(listOf("123" to 50), f.completed)
        watcher.close()
    }

}
