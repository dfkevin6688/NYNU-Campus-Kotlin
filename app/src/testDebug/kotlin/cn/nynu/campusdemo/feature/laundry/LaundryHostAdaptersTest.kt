package cn.nynu.campusdemo.feature.laundry

import java.net.SocketTimeoutException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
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
 * 宿主适配器 + 入口组件的 JVM 合成测试：
 *  - 假 `LaundrySessionBackend`（Vault/prefs 语义）、假 `LaundryUjingReader`（上游回包）、假 `LaundryLegacyChannel`
 *    （旧页 `evaluateJavascript` / 显隐）；不联网、不读真实 Vault、不实例化 WebView/Activity；
 *  - 覆盖：会话映射/订单标记、退出确认、401 清理（匹配/失效 token）、各 read 映射与失败、超时/网络异常、
 *    收藏原始字符串与失败、旧页脚本/显隐/取消、时段与待确认订单、刷新、并发/迟到/取消。
 */
class LaundryHostAdaptersTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")
    private val phone = "13800000000" // 合成手机号

    private fun at(day: Int = 16, hour: Int = 12, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(shanghai).toInstant().toEpochMilli()

    private val openTime = at()

    private val direct = Executor { it.run() }

    private class ManualExecutor : Executor {
        val tasks = mutableListOf<Runnable>()
        override fun execute(command: Runnable) {
            tasks += command
        }

        fun run(index: Int = 0) {
            check(index in tasks.indices) { "no queued task $index (have ${tasks.size})" }
            tasks.removeAt(index).run()
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeAt(0).run()
        }
    }

    private class FakeSessionBackend : LaundrySessionBackend {
        var session = LaundryHostSession(signedIn = false, phone = "13800000000")
        var token = ""
        var sessionThrows = false
        var signOutResult = true
        var expireResult = true
        var sessionCalls = 0
        var tokenCalls = 0
        var signOutCalls = 0
        val expireCalls = mutableListOf<String>()

        override fun session(): LaundryHostSession {
            sessionCalls++
            if (sessionThrows) throw IllegalStateException("synthetic session failure")
            return session
        }

        override fun token(): String {
            tokenCalls++
            return token
        }

        override fun signOut(): Boolean {
            signOutCalls++
            if (!signOutResult) return false
            token = ""
            session = session.copy(signedIn = false, orderId = "", orderPending = false)
            return true
        }

        override fun expire(token: String): Boolean {
            expireCalls += token
            if (!expireResult) return false
            if (!UjingSessionRules.tokenMatches(this.token, token)) return false
            this.token = ""
            session = session.copy(signedIn = false, orderId = "", orderPending = false)
            return true
        }
    }

    private class FakeReader : LaundryUjingReader {
        val calls = mutableListOf<String>()
        var building: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0).put("data", JSONObject()) }
        var east: (String) -> JSONObject = { JSONObject().put("code", 0).put("data", JSONObject()) }
        var store: (String, String, Int, String) -> JSONObject = { _, _, _, _ -> JSONObject().put("code", 0).put("data", JSONObject()) }

        override fun buildingStores(token: String, keyword: String): JSONObject {
            calls += "building:$token:$keyword"
            return building(token, keyword)
        }

        override fun eastNearbyStores(token: String): JSONObject {
            calls += "east:$token"
            return east(token)
        }

        override fun storeAvailability(token: String, storeId: String, deviceTypeId: Int, name: String): JSONObject {
            calls += "store:$token:$storeId:$deviceTypeId:$name"
            return store(token, storeId, deviceTypeId, name)
        }
    }

    /** 假旧页通道：按脚本内容回放 `evaluateJavascript` 的 JSON 编码结果；记录脚本与显隐。 */
    private class FakeChannel : LaundryLegacyChannel {
        val scripts = mutableListOf<String>()
        val visibility = mutableListOf<Boolean>()
        var evaluateAvailable = true
        var showAvailable = true
        var washersRaw: String? = "[]"
        var storesRaw: String? = "[]"
        var favoritesBroken = false

        override fun evaluate(script: String, callback: (String?) -> Unit): Boolean {
            if (!evaluateAvailable) return false
            scripts += script
            val value = if (script == LaundryLegacyScripts.READ_FAVORITES) {
                if (favoritesBroken) {
                    JSONObject.quote("") // 旧页 catch 后返回空串 → 解析失败
                } else {
                    val payload = JSONObject()
                    payload.put("washers", washersRaw ?: JSONObject.NULL)
                    payload.put("stores", storesRaw ?: JSONObject.NULL)
                    JSONObject.quote(payload.toString())
                }
            } else {
                JSONObject.quote("open")
            }
            callback(value)
            return true
        }

        override fun showLegacy(visible: Boolean): Boolean {
            if (!showAvailable) return false
            visibility += visible
            return true
        }
    }

    private fun storeRow(id: String, name: String, free: Any? = 2, total: Any? = 4): JSONObject =
        JSONObject().apply {
            put("id", id)
            put("name", name)
            put("storeInfo", JSONArray().put(JSONObject().apply {
                put("category", 1)
                if (free != null) put("access", free)
                if (total != null) put("num", total)
            }))
        }

    private fun okStores(vararg rows: JSONObject): JSONObject =
        JSONObject().put("code", 0).put("data", JSONObject().put("storeList", JSONArray().apply { rows.forEach(::put) }))

    private fun deviceRow(name: String, free: Any?, total: Any?, wait: Any? = null): JSONObject =
        JSONObject().put("device", JSONObject().apply {
            put("deviceTypeName", name)
            if (free != null) put("free", free)
            if (total != null) put("total", total)
            if (wait != null) put("waitTime", wait)
        })

    private fun okDevices(vararg rows: JSONObject): JSONObject =
        JSONObject().put("code", 0).put("data", JSONObject().put("devices", JSONArray().apply { rows.forEach(::put) }))

    private class Recorder : LaundryReadSink {
        val replies = mutableListOf<LaundryReadReply>()
        override fun complete(reply: LaundryReadReply) {
            replies += reply
        }
    }

    private inner class Stack(
        val executor: Executor = direct,
        val now: () -> Long = { openTime },
    ) {
        val backend = FakeSessionBackend()
        val reader = FakeReader()
        val channel = FakeChannel()
        val legacy = WebViewLaundryLegacyControl(channel)
        val gateway = UjingReadGateway(backend, reader, legacy, executor)
        val machine = LaundrySliceMachine(
            host = UjingHostPort(backend, legacy),
            reads = gateway,
            clock = now,
            zone = shanghai,
        )

        fun ready(token: String = "tok-1"): Stack {
            backend.token = token
            backend.session = LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true)
            assertTrue(machine.start().accepted)
            assertTrue("gate is ${machine.state.gate}", machine.state.gate is LaundryGate.Ready)
            return this
        }
    }

    private fun rejected(result: LaundryActionResult): LaundryActionResult.Rejected {
        assertTrue("expected rejection, got $result", result is LaundryActionResult.Rejected)
        return result as LaundryActionResult.Rejected
    }

    // ---------------------------------------------------------------- 会话规则 / 端口委托

    @Test fun sessionRulesMirrorVaultAndOrderPrefSemantics() {
        assertEquals(
            LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true, orderId = "123456", orderPending = true),
            UjingSessionRules.session(phone, "tok", true, "123456", true),
        )
        // token 为空：未登录；phone 保留作“上次账号”掩码提示；订单标记不生效。
        assertEquals(
            LaundryHostSession(signedIn = false, phone = phone, checkoutEnabled = false, orderId = "", orderPending = false),
            UjingSessionRules.session(phone, "", false, "123456", true),
        )
        assertTrue(UjingSessionRules.tokenMatches("tok", "tok"))
        assertFalse(UjingSessionRules.tokenMatches(null, "tok"))
        assertFalse(UjingSessionRules.tokenMatches("", ""))
        assertFalse(UjingSessionRules.tokenMatches("old", "tok"))
        assertEquals("ujing", UjingSessionRules.PREFS)
        assertEquals(
            setOf(
                "orderId", "orderDeviceId", "orderPending", "orderStoreId", "orderDeviceTypeId",
                "orderMacAddress", "orderModuleType", "orderServiceSubjectId", "orderAlipayUrl", "orderAlipayOrder",
                "orderPayConfirmed",
            ),
            UjingSessionRules.ORDER_KEYS.toSet(),
        )
    }

    @Test fun hostPortDelegatesToSessionBackendAndLegacyControl() {
        val backend = FakeSessionBackend().apply {
            token = "tok"
            session = LaundryHostSession(signedIn = true, phone = phone)
        }
        val legacyCalls = mutableListOf<String>()
        val legacy = object : LaundryLegacyControl {
            override fun readFavorites(callback: (LaundryFavoritesRaw?) -> Unit): Boolean = false
            override fun openOfficialSignIn(): Boolean { legacyCalls += "signIn"; return true }
            override fun cancelOfficialSignIn(): Boolean { legacyCalls += "cancel"; return true }
            override fun openLegacy(target: LaundryLegacyTarget): Boolean { legacyCalls += "legacy:$target"; return true }
        }
        val port = UjingHostPort(backend, legacy)
        assertEquals(backend.session, port.session())
        assertEquals(1, backend.sessionCalls)
        assertTrue(port.openOfficialSignIn())
        assertTrue(port.cancelOfficialSignIn())
        assertTrue(port.openLegacy(LaundryLegacyTarget.Scan))
        assertTrue(port.openLegacy(LaundryLegacyTarget.FavoriteWasher("w1")))
        assertTrue(port.openLegacy(LaundryLegacyTarget.PendingOrder))
        assertEquals(listOf("signIn", "cancel", "legacy:Scan", "legacy:FavoriteWasher(id=w1)", "legacy:PendingOrder"), legacyCalls)
        assertTrue(port.signOut())
        assertEquals(1, backend.signOutCalls)
        assertFalse(backend.session.signedIn)
        assertEquals("", backend.token)
    }

    // ---------------------------------------------------------------- 真实读取网关映射

    @Test fun readGatewayUsesExistingUjingReaderAndMapsReplies() {
        val backend = FakeSessionBackend().apply {
            token = "tok-1"
            session = LaundryHostSession(signedIn = true, phone = phone)
        }
        val reader = FakeReader()
        val gateway = UjingReadGateway(backend, reader, WebViewLaundryLegacyControl(FakeChannel()), direct)

        reader.building = { _, keyword ->
            okStores(storeRow("s1", "东区-8号楼2楼1号机", 1, 2), storeRow("s2", "东区-8号楼1楼1号机", 3, 5))
        }
        val building = Recorder()
        assertTrue(gateway.readBuilding("东区8", building))
        val buildingReply = building.replies.single() as LaundryReadReply.Ok
        assertEquals(2, buildingReply.data.getJSONArray("storeList").length())
        assertEquals(listOf("building:tok-1:东区8"), reader.calls)

        reader.east = { okStores(storeRow("o", "7B5楼1", 4, 8)) }
        val east = Recorder()
        assertTrue(gateway.readEastNearby(east))
        assertEquals(1, (east.replies.single() as LaundryReadReply.Ok).data.getJSONArray("storeList").length())
        assertEquals("east:tok-1", reader.calls.last())

        reader.store = { _, storeId, _, _ -> okDevices(deviceRow("滚筒", 2, 4), deviceRow("波轮", 1, 3)) }
        val store = Recorder()
        assertTrue(gateway.readStoreAvailability("s1", 3, "东区-8号楼2楼1号机", store))
        assertEquals(2, (store.replies.single() as LaundryReadReply.Ok).data.getJSONArray("devices").length())
        assertEquals("store:tok-1:s1:3:东区-8号楼2楼1号机", reader.calls.last())

        // 2005 / 已停用 → Unavailable（复用 CampusServiceMessages 文案），不清理会话。
        reader.building = { _, _ -> JSONObject().put("code", 2005).put("msg", "fixture") }
        val stopped = Recorder()
        assertTrue(gateway.readBuilding("东区8", stopped))
        val stoppedReply = stopped.replies.single() as LaundryReadReply.Unavailable
        assertTrue(stoppedReply.reason.contains("22:30"))
        assertTrue(backend.expireCalls.isEmpty())
        assertTrue(backend.session.signedIn)

        // 限流/格式异常/未知错误沿用现有错误码映射。
        for ((code, expected) in listOf(429 to "请求太频繁，请稍后重试", -999 to "U净返回了无法读取的结果")) {
            reader.building = { _, _ -> JSONObject().put("code", code) }
            val sink = Recorder()
            assertTrue(gateway.readBuilding("东区8", sink))
            assertEquals(LaundryReadReply.Failed(expected), sink.replies.single())
        }
        reader.building = { _, _ -> JSONObject().put("code", 1002).put("msg", "合成参数错误") }
        val malformed = Recorder()
        gateway.readBuilding("东区8", malformed)
        assertEquals(LaundryReadReply.Failed("请求参数不对"), malformed.replies.single())

        // 网络异常/超时：只给失败文案，不清理会话、不推断成功。
        reader.building = { _, _ -> throw IllegalStateException("synthetic transport failure") }
        val broken = Recorder()
        assertTrue(gateway.readBuilding("东区8", broken))
        assertEquals(LaundryReadReply.Failed("网络异常，请稍后重试"), broken.replies.single())
        reader.building = { _, _ -> throw SocketTimeoutException("synthetic timeout") }
        val timeout = Recorder()
        assertTrue(gateway.readBuilding("东区8", timeout))
        assertEquals(LaundryReadReply.Failed("U净请求超时，请稍后重试"), timeout.replies.single())
        assertTrue(backend.expireCalls.isEmpty())
        assertTrue(backend.session.signedIn)
    }

    @Test fun readGateway401CleansOnlyMatchingToken() {
        // 仍匹配：清理 Vault/订单并回填 Unauthorized。
        val backend = FakeSessionBackend().apply {
            token = "tok-old"
            session = LaundryHostSession(signedIn = true, phone = phone)
        }
        val reader = FakeReader().apply { building = { _, _ -> JSONObject().put("code", 401) } }
        val gateway = UjingReadGateway(backend, reader, WebViewLaundryLegacyControl(FakeChannel()), direct)
        val sink = Recorder()
        assertTrue(gateway.readBuilding("东区8", sink))
        assertEquals(LaundryReadReply.Unauthorized, sink.replies.single())
        assertEquals(listOf("tok-old"), backend.expireCalls)
        assertFalse(backend.session.signedIn)
        assertEquals("", backend.token)

        // 请求期间已换新 token：只清理旧 token（不匹配→不清理新会话），仍如实回填 Unauthorized。
        val staleBackend = FakeSessionBackend().apply {
            token = "tok-old"
            session = LaundryHostSession(signedIn = true, phone = phone)
        }
        val staleReader = FakeReader().apply {
            building = { _, _ ->
                staleBackend.token = "tok-new"
                staleBackend.session = staleBackend.session.copy(signedIn = true, phone = phone)
                JSONObject().put("code", 401)
            }
        }
        val staleGateway = UjingReadGateway(staleBackend, staleReader, WebViewLaundryLegacyControl(FakeChannel()), direct)
        val staleSink = Recorder()
        assertTrue(staleGateway.readBuilding("东区8", staleSink))
        assertEquals(LaundryReadReply.Unauthorized, staleSink.replies.single())
        assertEquals(listOf("tok-old"), staleBackend.expireCalls)
        assertEquals("tok-new", staleBackend.token)
        assertTrue(staleBackend.session.signedIn)
    }

    @Test fun readGatewayRejectsEmptyTokenAndRefusalWithoutCallingReader() {
        // 无 token：不再发上游请求，直接按 401 处理；没有可清理的会话。
        val backend = FakeSessionBackend().apply { token = ""; session = LaundryHostSession(signedIn = false, phone = phone) }
        val reader = FakeReader()
        val gateway = UjingReadGateway(backend, reader, WebViewLaundryLegacyControl(FakeChannel()), direct)
        val sink = Recorder()
        assertTrue(gateway.readBuilding("东区8", sink))
        assertEquals(LaundryReadReply.Unauthorized, sink.replies.single())
        assertTrue(reader.calls.isEmpty())
        assertTrue(backend.expireCalls.isEmpty())

        // executor 拒绝：返回 false 且不回调（状态机按“读取请求没有发出”提示）。
        val rejecting = Executor { throw RejectedExecutionException("synthetic") }
        val refused = UjingReadGateway(backend, reader, WebViewLaundryLegacyControl(FakeChannel()), rejecting)
        val noReply = Recorder()
        assertFalse(refused.readBuilding("东区8", noReply))
        assertTrue(noReply.replies.isEmpty())
        assertTrue(reader.calls.isEmpty())
    }

    @Test fun readGatewayValidatesBuildingAndStoreIdsLikeExistingHost() {
        val backend = FakeSessionBackend().apply {
            token = "tok"
            session = LaundryHostSession(signedIn = true, phone = phone)
        }
        val reader = FakeReader()
        val gateway = UjingReadGateway(backend, reader, WebViewLaundryLegacyControl(FakeChannel()), direct)

        // 与既有 HostLaundryReadUi 相同的参数口径：非法楼栋关键词/洗衣房编号不发上游请求。
        for (bad in listOf("", "0", "1a", "1000", "北区-3", "\u00a01\u00a0")) {
            val sink = Recorder()
            assertTrue(gateway.readBuilding(bad, sink))
            assertEquals(LaundryReadReply.Failed("请先选择具体宿舍楼"), sink.replies.single())
        }
        for (bad in listOf("", " sample", "sample ", "A".repeat(129), "字")) {
            val sink = Recorder()
            assertTrue(gateway.readStoreAvailability(bad, 0, "name", sink))
            assertEquals(LaundryReadReply.Failed("洗衣房编号无效"), sink.replies.single())
        }
        assertTrue(reader.calls.isEmpty())
        assertTrue(backend.expireCalls.isEmpty())

        // 合法关键词（含连字符回退/楼层楼栋样式）与最长合法编号真实读取；关键词 trim 后发送。
        reader.building = { _, _ -> JSONObject().put("code", 0).put("data", JSONObject()) }
        for (keyword in listOf("东区8", "东区-8", "西区-7B", "西区7B", "中区7A")) {
            val sink = Recorder()
            assertTrue(gateway.readBuilding(keyword, sink))
            assertTrue(sink.replies.single() is LaundryReadReply.Ok)
        }
        val trimmed = Recorder()
        assertTrue(gateway.readBuilding(" 东区-8 ", trimmed))
        assertTrue(trimmed.replies.single() is LaundryReadReply.Ok)
        assertEquals("building:tok:东区-8", reader.calls.last())
        val store = Recorder()
        assertTrue(gateway.readStoreAvailability("A".repeat(128), 3, "东区-8号楼2楼1号机", store))
        assertTrue(store.replies.single() is LaundryReadReply.Ok)
        assertEquals("store:tok:${"A".repeat(128)}:3:东区-8号楼2楼1号机", reader.calls.last())

        // 会话优先：空 token 时即使参数非法也按未登录（401）处理，不误报参数错误、不发请求。
        backend.token = ""
        val before = reader.calls.size
        val noToken = Recorder()
        assertTrue(gateway.readStoreAvailability("bad id", 0, "name", noToken))
        assertEquals(LaundryReadReply.Unauthorized, noToken.replies.single())
        assertEquals(before, reader.calls.size)
    }

    // ---------------------------------------------------------------- 收藏只读 / 旧页逃生口

    @Test fun readFavoritesUsesRawLegacyStringsAndMapsFailures() {
        val backend = FakeSessionBackend()
        val channel = FakeChannel().apply {
            washersRaw = """[{"id":"w1","name":"滚筒 1号","store":"东区-8号楼2楼1号机","storeId":"s1","qrCode":"SECRET-QR"}]"""
            storesRaw = """[{"id":"s1","name":"东区-8号楼2楼1号机","total":1,"deviceTypeId":3},{"id":"s2","name":"西区-7B5楼1","deviceTypeId":0}]"""
        }
        val gateway = UjingReadGateway(backend, FakeReader(), WebViewLaundryLegacyControl(channel), direct)

        val ok = Recorder()
        assertTrue(gateway.readFavorites(ok))
        val data = (ok.replies.single() as LaundryReadReply.Ok).data
        assertEquals(channel.washersRaw, data.optString("washers"))
        assertEquals(channel.storesRaw, data.optString("stores"))
        // 适配器只透传原始字符串；二维码不会进入解析后的状态（由数据层的只读解析丢弃）。
        val decoded = decodeLaundryLegacyFavorites(data)
        // 适配器原样透传；数据层复用 laundrySaved：被洗衣机 w1 覆盖的店铺 s1 不重复列出。
        assertEquals(listOf("washer:w1", "store:s2"), decoded.items.map { it.key })
        assertFalse(decoded.items.toString().contains("SECRET-QR"))
        assertTrue(channel.scripts.single() == LaundryLegacyScripts.READ_FAVORITES)

        // 旧页读取异常（JS catch 返回空串）→ 可重试的失败文案。
        channel.favoritesBroken = true
        val broken = Recorder()
        assertTrue(gateway.readFavorites(broken))
        assertEquals(LaundryReadReply.Failed("收藏暂时无法读取，请稍后重试。"), broken.replies.single())

        // 旧页未就绪/不可用：不发起且不回调。
        channel.evaluateAvailable = false
        val unavailable = Recorder()
        assertFalse(gateway.readFavorites(unavailable))
        assertTrue(unavailable.replies.isEmpty())

        // localStorage 两个键都不存在：是空收藏，不是失败。
        channel.evaluateAvailable = true
        channel.favoritesBroken = false
        channel.washersRaw = null
        channel.storesRaw = null
        val empty = Recorder()
        assertTrue(gateway.readFavorites(empty))
        val emptyData = (empty.replies.single() as LaundryReadReply.Ok).data
        val emptyDecoded = decodeLaundryLegacyFavorites(emptyData)
        assertFalse(emptyDecoded.malformed)
        assertTrue(emptyDecoded.items.isEmpty())
    }

    @Test fun legacyReplyParsingNeverGuessesMalformedContent() {
        assertEquals("hello", decodeLegacyJsValue(JSONObject.quote("hello")))
        assertEquals("", decodeLegacyJsValue(JSONObject.quote("")))
        assertNull(decodeLegacyJsValue("null"))
        assertNull(decodeLegacyJsValue(null))
        assertNull(decodeLegacyJsValue(""))
        assertNull(decodeLegacyJsValue("""{"washers":null}"""))
        assertNull(decodeLegacyJsValue("not-json"))

        val payload = JSONObject().put("washers", "[]").put("stores", """[{"id":"s1","name":"西区-7B5楼1"}]""")
        assertEquals(
            LaundryFavoritesRaw("[]", """[{"id":"s1","name":"西区-7B5楼1"}]"""),
            parseLegacyFavoritesReply(JSONObject.quote(payload.toString())),
        )
        val nulls = JSONObject().put("washers", JSONObject.NULL).put("stores", JSONObject.NULL)
        assertEquals(LaundryFavoritesRaw(null, null), parseLegacyFavoritesReply(JSONObject.quote(nulls.toString())))
        assertNull(parseLegacyFavoritesReply(JSONObject.quote(JSONObject().put("washers", "[]").toString())))
        assertNull(parseLegacyFavoritesReply(JSONObject.quote(JSONObject().put("washers", 1).put("stores", "[]").toString())))
        assertNull(parseLegacyFavoritesReply(JSONObject.quote("")))
        assertNull(parseLegacyFavoritesReply(JSONObject.quote("not-json")))
        assertNull(parseLegacyFavoritesReply(null))
    }

    @Test fun legacyControlScriptsAreReadOnlyEscapeHatches() {
        val channel = FakeChannel().apply { washersRaw = "[]"; storesRaw = "[]" }
        val control = WebViewLaundryLegacyControl(channel)

        // 收藏只读：只读两个键，绝不写/删；无 setItem/removeItem/clear。
        var favorites: LaundryFavoritesRaw? = null
        assertTrue(control.readFavorites { favorites = it })
        assertEquals(LaundryFavoritesRaw("[]", "[]"), favorites)
        assertEquals(LaundryLegacyScripts.READ_FAVORITES, channel.scripts.single())
        for (script in listOf(LaundryLegacyScripts.READ_FAVORITES, LaundryLegacyScripts.OPEN_SIGN_IN, LaundryLegacyScripts.OPEN_SCAN, LaundryLegacyScripts.OPEN_FAVORITES)) {
            assertFalse("script must not write storage: $script", script.contains("setItem") || script.contains("removeItem") || script.contains("localStorage.clear"))
        }
        assertTrue(LaundryLegacyScripts.READ_FAVORITES.contains("nynu-ujing-washers-v1"))
        assertTrue(LaundryLegacyScripts.READ_FAVORITES.contains("nynu-ujing-stores-v1"))
        assertTrue(LaundryLegacyScripts.READ_FAVORITES.contains("localStorage.getItem"))
        assertFalse(LaundryLegacyScripts.READ_FAVORITES.contains("qrCode"))

        // 官方登录入口：显示旧页 + 旧页 init（已有登录表单时不重复 init）。
        channel.scripts.clear()
        channel.visibility.clear()
        assertTrue(control.openOfficialSignIn())
        assertEquals(listOf(true), channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SIGN_IN), channel.scripts)
        assertTrue(LaundryLegacyScripts.OPEN_SIGN_IN.contains("#ujing-phone"))
        assertTrue(LaundryLegacyScripts.OPEN_SIGN_IN.contains("ujing.init"))

        // 取消：只隐藏旧页，不写旧页状态。
        channel.scripts.clear()
        assertTrue(control.cancelOfficialSignIn())
        assertEquals(listOf(true, false), channel.visibility)
        assertTrue(channel.scripts.isEmpty())

        // 旧路径目标：显示旧页 + 旧页既有动作（不新增动作）。
        channel.scripts.clear()
        channel.visibility.clear()
        assertTrue(control.openLegacy(LaundryLegacyTarget.Scan))
        assertEquals(listOf(true), channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SCAN), channel.scripts)
        assertTrue(LaundryLegacyScripts.OPEN_SCAN.contains("ujing-scan"))
        assertTrue(LaundryLegacyScripts.OPEN_SCAN.contains("window.nynuAction"))
        assertTrue(LaundryLegacyScripts.OPEN_SCAN.contains("ujing.init"))

        channel.scripts.clear()
        channel.visibility.clear()
        assertTrue(control.openLegacy(LaundryLegacyTarget.FavoriteWasher("w1")))
        assertEquals(listOf(true), channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_FAVORITES), channel.scripts)
        assertTrue(LaundryLegacyScripts.OPEN_FAVORITES.contains("ujing-favorites"))

        channel.scripts.clear()
        channel.visibility.clear()
        assertTrue(control.openLegacy(LaundryLegacyTarget.PendingOrder))
        assertEquals(listOf(true), channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SIGN_IN), channel.scripts)

        // 旧页不可用：不伪装打开/取消成功。
        channel.scripts.clear()
        channel.visibility.clear()
        channel.showAvailable = false
        assertFalse(control.openOfficialSignIn())
        assertFalse(control.cancelOfficialSignIn())
        assertFalse(control.openLegacy(LaundryLegacyTarget.Scan))
        assertTrue(channel.visibility.isEmpty())
        assertTrue(channel.scripts.isEmpty())
    }

    // ---------------------------------------------------------------- 全栈（状态机 + 真实适配器 + 假后端/假旧页）

    @Test fun stackSessionLoginLogoutAndOrderHandoff() {
        // 未登录 → 官方登录入口 → 只有宿主会话确认才 Ready。
        val s = Stack()
        s.backend.session = LaundryHostSession(signedIn = false, phone = phone)
        assertTrue(s.machine.start().accepted)
        val signedOut = s.machine.state.gate as LaundryGate.SignedOut
        assertEquals("138****0000", signedOut.maskedPhone)
        assertTrue(s.channel.scripts.isEmpty())
        assertTrue(s.channel.visibility.isEmpty())

        assertTrue(s.machine.openSignIn().accepted)
        assertEquals(LaundryGate.Authorizing, s.machine.state.gate)
        assertEquals(listOf(true), s.channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SIGN_IN), s.channel.scripts)
        assertTrue(s.reader.calls.isEmpty())

        // 官方流程返回：未登录时不能进入 Ready；宿主确认会话后才 Ready。
        assertTrue(s.machine.refreshSession().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(s.machine.state.notice!!.contains("尚未完成"))

        assertTrue(s.machine.openSignIn().accepted)
        s.backend.token = "tok-new"
        s.backend.session = LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true)
        assertTrue(s.machine.refreshSession().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertEquals("138****0000", (s.machine.state.gate as LaundryGate.Ready).maskedPhone)
        // 宿主从旧页回到原生：隐藏旧页 + refreshSession。
        s.channel.showLegacy(false)
        assertTrue(s.machine.refreshSession().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertEquals(false, s.channel.visibility.last())

        // 退出：宿主失败/会话仍已登录时不伪造退出；清除后重读确认。
        s.backend.signOutResult = false
        assertEquals(LaundryRejection.HostFailed, rejected(s.machine.signOut()).reason)
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertEquals("退出登录失败，请重试。", s.machine.state.notice)
        s.backend.signOutResult = true
        assertTrue(s.machine.signOut().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("已退出 U净登录。", s.machine.state.notice)
        assertEquals("", s.backend.token)
        assertFalse(s.backend.session.signedIn)
        assertEquals(2, s.backend.signOutCalls)

        // 取消官方登录：旧页隐藏 + 回到未登录（迟到会话仍不能伪造 Ready）。
        val c = Stack()
        c.backend.session = LaundryHostSession(signedIn = false, phone = phone)
        c.machine.start()
        assertTrue(c.machine.openSignIn().accepted)
        assertTrue(c.machine.cancelSignIn().accepted)
        assertTrue(c.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("已取消登录。", c.machine.state.notice)
        assertEquals(listOf(true, false), c.channel.visibility)

        // 待确认订单/已有订单：交还旧页；旧页显示 + init；订单清掉后重读才 Ready。
        val o = Stack()
        o.backend.token = "tok-o"
        o.backend.session = LaundryHostSession(signedIn = true, phone = phone, orderPending = true)
        assertTrue(o.machine.start().accepted)
        val pending = o.machine.state.gate as LaundryGate.Unavailable
        assertEquals(LaundryLegacyTarget.PendingOrder, pending.legacy)
        assertTrue(o.machine.openLegacy().accepted)
        assertEquals(listOf(true), o.channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SIGN_IN), o.channel.scripts)
        assertTrue(o.machine.state.gate is LaundryGate.Unavailable)
        o.backend.session = LaundryHostSession(signedIn = true, phone = phone)
        assertTrue(o.machine.refreshSession().accepted)
        assertTrue(o.machine.state.gate is LaundryGate.Ready)
        o.backend.session = LaundryHostSession(signedIn = true, phone = phone, orderId = "123456")
        assertTrue(o.machine.refreshSession().accepted)
        assertEquals(LaundryLegacyTarget.PendingOrder, (o.machine.state.gate as LaundryGate.Unavailable).legacy)
    }

    @Test fun stackNearbyReadsRunOnExecutorAndLateOrCancelledRepliesAreDropped() {
        val manual = ManualExecutor()
        val s = Stack(executor = manual).ready(token = "tok")
        assertTrue(s.machine.openNearby().accepted)
        assertTrue(s.machine.selectArea(LaundryArea.EAST).accepted)
        assertTrue(s.machine.selectBuilding("8号楼").accepted)
        assertTrue(s.machine.state.nearby.loading)
        assertEquals(1, manual.tasks.size)
        assertTrue(s.reader.calls.isEmpty()) // 读取在 executor 上，未运行前不发请求

        s.reader.building = { _, _ ->
            okStores(storeRow("s1", "东区-8号楼2楼1号机", 1, 2), storeRow("s2", "东区-8号楼1楼1号机", 3, 5))
        }
        manual.run()
        assertEquals(listOf("building:tok:东区8"), s.reader.calls)
        val loaded = s.machine.state.nearby
        assertTrue(loaded.loaded)
        assertEquals(listOf("s2", "s1"), loaded.rows.map { it.storeId })
        assertEquals(listOf("1", "2"), loaded.floors)

        // 真正换层：再次提交真实读取，回包更新可见行。
        assertTrue(s.machine.selectFloor("2").accepted)
        assertEquals(1, manual.tasks.size)
        s.reader.building = { _, _ ->
            okStores(
                storeRow("s2", "东区-8号楼1楼1号机", 3, 5),
                storeRow("s3", "东区-8号楼2楼2号机", 0, 1),
                storeRow("s4", "东区-8号楼1楼2号机", 1, 4),
            )
        }
        manual.run()
        assertEquals(2, s.reader.calls.size)
        assertEquals(listOf("s3"), s.machine.state.nearby.visibleRows.map { it.storeId })
        assertEquals("占用", s.machine.state.nearby.visibleRows.single().status)

        // 并发切换：先选 1 楼再选 2 楼；后提交的 2 楼任务先执行并被接受，先提交的 1 楼回包迟到被丢弃。
        assertTrue(s.machine.selectFloor("1").accepted)
        assertTrue(s.machine.selectFloor("2").accepted)
        assertEquals(2, manual.tasks.size)
        val replies = ArrayDeque(
            listOf(
                okStores(storeRow("latest-two", "东区-8号楼2楼3号机", 1, 1), storeRow("latest-one", "东区-8号楼1楼3号机", 1, 1)),
                okStores(storeRow("stale-one", "东区-8号楼1楼4号机", 0, 1)),
            ),
        )
        s.reader.building = { _, _ -> replies.removeFirst() }
        manual.run(index = 1) // 最新选择（2 楼）先回
        assertEquals("2", s.machine.state.nearby.floor)
        assertEquals(listOf("latest-two"), s.machine.state.nearby.visibleRows.map { it.storeId })
        assertFalse(s.machine.state.nearby.loading)
        val callsAfterLatest = s.reader.calls.size
        manual.run(index = 0) // 较早的 1 楼回包迟到
        assertEquals(callsAfterLatest + 1, s.reader.calls.size)
        assertEquals("2", s.machine.state.nearby.floor)
        assertEquals(listOf("latest-two"), s.machine.state.nearby.visibleRows.map { it.storeId })
        assertFalse(s.machine.state.nearby.rows.any { it.storeId == "stale-one" })
        assertFalse(s.machine.state.nearby.loading)

        // 取消：返回时在途查询作废；任务仍执行但回包被丢弃，重进后重新真实查询。
        assertTrue(s.machine.selectFloor("1").accepted)
        assertEquals(1, manual.tasks.size)
        assertTrue(s.machine.back())
        assertEquals(LaundryScreen.HOME, s.machine.state.screen)
        assertFalse(s.machine.state.nearby.loading)
        s.reader.building = { _, _ -> okStores(storeRow("late", "东区-8号楼1楼5号机", 1, 1)) }
        manual.runAll()
        assertEquals(LaundryScreen.HOME, s.machine.state.screen)
        assertTrue(s.machine.state.nearby.rows.isEmpty())
        assertFalse(s.machine.state.nearby.loaded)

        assertTrue(s.machine.openNearby().accepted)
        assertEquals(1, manual.tasks.size)
        s.reader.building = { _, _ -> okStores(storeRow("fresh", "东区-8号楼2楼1号机", 2, 4)) }
        manual.runAll()
        assertTrue(s.machine.state.nearby.loaded)
        assertEquals(listOf("fresh"), s.machine.state.nearby.rows.map { it.storeId })
    }

    @Test fun stackRefreshFailureKeepsLastRowsAnd401ExpiresSession() {
        val manual = ManualExecutor()
        val s = Stack(executor = manual).ready(token = "tok")
        s.machine.openNearby()
        s.machine.selectArea(LaundryArea.EAST)
        s.machine.selectBuilding("8号楼")
        s.reader.building = { _, _ -> okStores(storeRow("s1", "东区-8号楼2楼1号机", 1, 2)) }
        manual.runAll()
        assertTrue(s.machine.state.nearby.loaded)

        // 刷新失败（429）：保留上次真实结果并注明；不当作新数据。
        assertTrue(s.machine.refreshNearby().accepted)
        s.reader.building = { _, _ -> JSONObject().put("code", 429).put("msg", "fixture") }
        manual.runAll()
        val failed = s.machine.state.nearby
        assertEquals("请求太频繁，请稍后重试（显示上次结果）", failed.issue)
        assertEquals(listOf("s1"), failed.rows.map { it.storeId })
        assertTrue(failed.loaded)
        assertFalse(failed.loading)
        assertTrue(s.backend.session.signedIn)

        // 重试成功：真实读取替换结果并清错误。
        assertTrue(s.machine.refreshNearby().accepted)
        s.reader.building = { _, _ -> okStores(storeRow("s1", "东区-8号楼2楼1号机", 3, 4)) }
        manual.runAll()
        assertNull(s.machine.state.nearby.issue)
        assertEquals("空闲 3 占用 1", s.machine.state.nearby.rows.single().status)

        // 401：先按现有语义清理匹配 token 的会话，再回填 Unauthorized → 未登录。
        assertTrue(s.machine.refreshNearby().accepted)
        s.reader.building = { _, _ -> JSONObject().put("code", 401) }
        manual.runAll()
        assertEquals(listOf("tok"), s.backend.expireCalls)
        assertEquals("", s.backend.token)
        assertFalse(s.backend.session.signedIn)
        assertTrue(s.machine.state.gate is LaundryGate.SignedOut)
        assertEquals("登录已过期，请重新登录。", s.machine.state.notice)
        assertEquals(LaundryScreen.HOME, s.machine.state.screen)
        // 之后重读真实会话仍是未登录，不复活旧页面。
        assertTrue(s.machine.refreshSession().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.SignedOut)
        assertTrue(s.machine.state.nearby.rows.isEmpty())
    }

    @Test fun stackFavoritesReadsLegacyRawThenRealStoreAvailability() {
        val s = Stack(executor = direct).ready(token = "tok")
        s.channel.washersRaw = """[
            {"id":"w1","name":"滚筒 1号","store":"东区-8号楼2楼1号机","storeId":"s1","qrCode":"SECRET-QR"},
            {"id":"w2","name":"波轮 2号","store":"","storeId":""}
        ]"""
        s.channel.storesRaw = """[
            {"id":"s1","name":"东区-8号楼2楼1号机","total":1,"deviceTypeId":3},
            {"id":"s2","name":"西区-7B5楼1","deviceTypeId":0}
        ]"""
        s.reader.store = { _, storeId, _, _ ->
            when (storeId) {
                "s1" -> okDevices(deviceRow("滚筒", 2, 5))
                else -> okDevices()
            }
        }
        assertTrue(s.machine.openFavorites().accepted)
        val favorites = s.machine.state.favorites
        assertFalse(favorites.loading)
        assertTrue(favorites.loaded)
        // 既有 laundrySaved 口径：店铺收藏 s1 被洗衣机收藏 w1 覆盖，不重复列出；保留 s2。
        assertEquals(listOf("washer:w1", "washer:w2", "store:s2"), favorites.items.map { it.key })
        assertEquals("空闲 2 占用 3", favorites.statuses["washer:w1"])
        assertEquals("请在原页面查看设备状态", favorites.statuses["washer:w2"])
        assertEquals("状态待确认", favorites.statuses["store:s2"])
        assertNull(favorites.issue)
        assertEquals(openTime, favorites.updatedAt)
        assertFalse(favorites.toString().contains("SECRET-QR"))
        // 真实读取参数：w1 先查所属店铺 s1（deviceTypeId 0），再查店铺收藏 s2（0），均带真实 token。
        assertEquals(
            listOf(
                "store:tok:s1:0:东区-8号楼2楼1号机",
                "store:tok:s2:0:西区-7B5楼1",
            ),
            s.reader.calls,
        )
        assertEquals(LaundryLegacyScripts.READ_FAVORITES, s.channel.scripts.single())

        // 洗衣机收藏：原生打开所属洗衣房（真实 storeAvailability）；缺少 storeId 时明确拒绝，不再走旧页。
        assertTrue(s.machine.openFavorite("washer:w1").accepted)
        assertEquals(LaundryScreen.STORE, s.machine.state.screen)
        assertEquals("store:tok:s1:0:东区-8号楼2楼1号机", s.reader.calls.last())
        assertTrue(s.machine.back())
        assertEquals(LaundryScreen.FAVORITES, s.machine.state.screen)
        val refused = s.machine.openFavorite("washer:w2")
        assertFalse(refused.accepted)
        assertTrue(s.machine.state.favorites.issue!!.contains("缺少洗衣房信息"))
        assertEquals(emptyList<Boolean>(), s.channel.visibility)

        // 店铺收藏：原生只读页走真实 storeAvailability；回包回填该收藏状态；返回恢复收藏页。
        s.channel.showLegacy(false)
        s.reader.store = { _, storeId, _, _ -> okDevices(deviceRow("滚筒", 0, 1), deviceRow("波轮", 1, 3)) }
        assertTrue(s.machine.openFavorite("store:s2").accepted)
        assertEquals(LaundryScreen.STORE, s.machine.state.screen)
        assertEquals("store:tok:s2:0:西区-7B5楼1", s.reader.calls.last())
        assertEquals("洗衣房", s.machine.state.store!!.display!!.status)
        assertTrue(s.machine.back())
        assertEquals(LaundryScreen.FAVORITES, s.machine.state.screen)
        assertEquals("空闲 1 占用 3", s.machine.state.favorites.statuses["store:s2"])
        assertTrue(s.machine.back())
        assertEquals(LaundryScreen.HOME, s.machine.state.screen)
    }

    @Test fun stackFavoritesFailureModesAndRetryAfterLegacyReady() {
        val s = Stack(executor = direct).ready(token = "tok")
        s.channel.favoritesBroken = true
        assertTrue(s.machine.openFavorites().accepted)
        assertEquals("收藏暂时无法读取，请稍后重试。", s.machine.state.favorites.issue)
        assertFalse(s.machine.state.favorites.loading)
        assertTrue(s.machine.state.favorites.items.isEmpty())

        // 重试（旧页恢复后）：重读列表；单个店铺读取失败 → 查询失败 + 明确问题，不猜测。
        s.channel.favoritesBroken = false
        s.channel.washersRaw = "[]"
        s.channel.storesRaw = """[{"id":"s1","name":"东区-8号楼2楼1号机","deviceTypeId":3}]"""
        s.reader.store = { _, _, _, _ -> JSONObject().put("code", 429).put("msg", "fixture") }
        assertTrue(s.machine.refreshFavorites().accepted)
        val failed = s.machine.state.favorites
        assertEquals("查询失败", failed.statuses["store:s1"])
        assertEquals("请求太频繁，请稍后重试", failed.issue)
        assertFalse(failed.loading)

        s.reader.store = { _, _, _, _ -> okDevices(deviceRow("滚筒", 2, 4)) }
        assertTrue(s.machine.refreshFavorites().accepted)
        assertEquals("空闲 2 占用 2", s.machine.state.favorites.statuses["store:s1"])
        assertNull(s.machine.state.favorites.issue)

        // 旧页不可读（evaluate 拒绝）：openFavorites 返回拒绝并提示，不显示假数据；旧页就绪后刷新可恢复。
        val u = Stack(executor = direct).ready(token = "tok")
        u.channel.evaluateAvailable = false
        val refused = rejected(u.machine.openFavorites())
        assertEquals(LaundryRejection.HostFailed, refused.reason)
        assertEquals("收藏暂时无法读取，请稍后重试。", u.machine.state.favorites.issue)
        assertFalse(u.machine.state.favorites.loading)
        u.channel.evaluateAvailable = true
        u.channel.washersRaw = """[{"id":"w2","name":"波轮 2号","store":"","storeId":""}]"""
        u.channel.storesRaw = "[]"
        assertTrue(u.machine.refreshFavorites().accepted)
        assertEquals(listOf("washer:w2"), u.machine.state.favorites.items.map { it.key })
        assertEquals("请在原页面查看设备状态", u.machine.state.favorites.statuses["washer:w2"])
        assertTrue(u.reader.calls.isEmpty())
    }

    @Test fun stackClosedWindowScanAndBackToNativeSemantics() {
        var now = at(hour = 22, minute = 30)
        val s = Stack(executor = direct, now = { now })
        s.backend.token = "tok"
        s.backend.session = LaundryHostSession(signedIn = true, phone = phone, checkoutEnabled = true)
        assertTrue(s.machine.start().accepted)
        val closed = s.machine.state.gate as LaundryGate.Unavailable
        assertEquals(LaundryServiceWindow.CLOSED_REASON, closed.reason)
        assertTrue(s.channel.scripts.isEmpty())
        assertEquals(LaundryRejection.NotReady, rejected(s.machine.openNearby()).reason)

        // 06:00 后重新检查恢复；扫码委托旧页扫码入口（真实旧路径），不生成设备状态。
        now = at(day = 17, hour = 6, minute = 0)
        assertTrue(s.machine.refreshSession().accepted)
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertTrue(s.machine.scan().accepted)
        assertEquals(listOf(true), s.channel.visibility)
        assertEquals(listOf(LaundryLegacyScripts.OPEN_SCAN), s.channel.scripts)
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertNull(s.machine.state.store)
        assertTrue(s.reader.calls.isEmpty())

        // 扫码入口不可用：提示且不伪造进入设备页。
        s.channel.showAvailable = false
        val refused = rejected(s.machine.scan())
        assertEquals(LaundryRejection.HostRefused, refused.reason)
        assertTrue(s.machine.state.notice!!.contains("无法打开扫码入口"))
        assertTrue(s.machine.state.gate is LaundryGate.Ready)
        assertNull(s.machine.state.store)
    }
}
