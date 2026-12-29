package cn.nynu.campusdemo.feature.laundry.scan

import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        var openResult = true

        init {
            if (orderId != null) store["orderId"] = orderId
            if (pending) store["orderPending"] = true
        }

        val controller = newController()
        val state: LaundryScanState get() = states.lastOrNull() ?: LaundryScanState()

        fun newController(): LaundryScanController = LaundryScanController(
            session, prefs, api,
            { url -> opened += url; openResult },
            { next -> states += next },
            Executor { it.run() }, false, null,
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
}
