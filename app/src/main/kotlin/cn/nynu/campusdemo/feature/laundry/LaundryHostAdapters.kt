package cn.nynu.campusdemo.feature.laundry

import android.content.Context
import cn.nynu.campusdemo.UjingApi
import cn.nynu.campusdemo.HostLaundryReadUi
import java.net.SocketTimeoutException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * U净第一片的真实宿主适配器（纯 Kotlin；不直接读 Vault、不直接操作 WebView，均可注入假实现做 JVM 测试）。
 *
 * 组成：
 *  - [LaundrySessionBackend]：宿主会话事实（真实实现见 `UjingVaultSessionBackend`：`LearningVault("ujing")` + `ujing`
 *    prefs，语义对照 `MainActivity.java:525-538,569-573,743-750`；测试用假实现）；
 *  - [LaundryUjingReader]：真实上游读取（真实实现见 `UjingApiReader`：只调用现有
 *    `UjingApi.buildingStores/eastNearbyStores/storeAvailability`，端点/参数/回包校验不变）；
 *  - [LaundryLegacyControl]：旧页逃生口与只读收藏（真实实现见 `WebViewLaundryLegacyControl`，经
 *    [LaundryLegacyChannel] 的 `evaluateJavascript`/旧页显隐与宿主对接；测试用假 channel）；
 *  - [UjingHostPort] / [UjingReadGateway]：把上述能力实现为状态机的 `LaundryHostPort` / `LaundryReadGateway`。
 *
 * 关键语义：
 *  - **401 清理**：读取回包为 401（`LaundryReadReplies.from` → Unauthorized）时，先按现有 401 语义调用
 *    `session.expire(token)`（token 仍匹配才 forget vault + 清订单 prefs），再向状态机回填 `Unauthorized`；
 *    清理失败也不伪造登录态，状态机照常转未登录，`refreshSession()` 仍以真实会话为准。
 *  - **不推断**：回包经由 `LaundryReadReplies.from`（`UjingApi.succeeded` + `CampusServiceMessages.laundry`）；
 *    网络异常/超时只给失败文案；订单/支付/设备在旧页，不在本适配器内推断。
 *  - **回调**：`read*` 返回 true 后至多回调一次 `sink.complete`；允许同步回调；返回 false 表示未发起且不会回调
 *    （executor 拒绝或旧页不可读）；读取在注入的 [Executor] 上执行，不占用主线程。
 *  - **收藏只读**：`readFavorites` 只经旧页 `localStorage.getItem` 读两个 `nynu-ujing-*` 原始字符串；不写、不删、
 *    不读取二维码字段（二维码即使存在于原始字符串里也不会进入状态——解析在 [LaundrySliceData] 中丢弃）。
 */

/** 宿主会话/凭据后端。真实实现：`UjingVaultSessionBackend`；测试用假实现。 */
internal interface LaundrySessionBackend {
    /** 只读会话事实（Vault + prefs）；失败抛异常。 */
    fun session(): LaundryHostSession

    /** 当前 bearer token（只读，永不进入状态）；无会话时返回空串。 */
    fun token(): String

    /** 现有退出语义：`vault.forget()` + 清订单 prefs + 移除 `serviceSubjectId`；vault 失败返回 false。 */
    fun signOut(): Boolean

    /**
     * 现有 401 清理语义：仅当 vault 中保存的 token 仍等于请求所用 [token] 时执行 forget + 清订单 prefs
     * （对照 `MainActivity.java:743-750`）；返回是否执行了清理。幂等。
     */
    fun expire(token: String): Boolean
}

/** 真实上游读取边界；实现只调用现有 `UjingApi` 方法，不新增端点/请求/重试。 */
internal interface LaundryUjingReader {
    @Throws(Exception::class)
    fun buildingStores(token: String, keyword: String): JSONObject

    @Throws(Exception::class)
    fun eastNearbyStores(token: String): JSONObject

    @Throws(Exception::class)
    fun storeAvailability(token: String, storeId: String, deviceTypeId: Int, name: String): JSONObject
}

/** 真实读取：直接复用现有 `UjingApi`（与 `MainActivity.ujingCall` 的只读分支同一边界）。 */
internal object UjingApiReader : LaundryUjingReader {
    override fun buildingStores(token: String, keyword: String): JSONObject =
        UjingApi.buildingStores(token, keyword)

    override fun eastNearbyStores(token: String): JSONObject =
        UjingApi.eastNearbyStores(token)

    override fun storeAvailability(token: String, storeId: String, deviceTypeId: Int, name: String): JSONObject =
        UjingApi.storeAvailability(token, storeId, deviceTypeId, name)
}

/** 旧页 localStorage 只读原始值；null 表示该键不存在（空收藏），不是读取失败。 */
internal data class LaundryFavoritesRaw(val washers: String?, val stores: String?)

/** Native favourites storage; falls back to the old page until the first migration succeeds. */
internal interface LaundryFavoritesBackend {
    fun read(): LaundryFavoritesRaw?
    fun migrate(raw: LaundryFavoritesRaw)
}

internal class PrefsLaundryFavoritesBackend(context: Context) : LaundryFavoritesBackend {
    private val app = context.applicationContext
    override fun read(): LaundryFavoritesRaw? = UjingFavoritesStore.read(app)
    override fun migrate(raw: LaundryFavoritesRaw) = UjingFavoritesStore.migrate(app, raw)
}

/** 旧页逃生口与只读收藏端口；真实实现 [WebViewLaundryLegacyControl]，测试用假实现。 */
internal interface LaundryLegacyControl {
    /**
     * 只读旧页两个 `nynu-ujing-*` 原始字符串；回调一次（null 表示读取失败，可重试）。
     * 返回 false 表示未发起且不会回调。
     */
    fun readFavorites(callback: (LaundryFavoritesRaw?) -> Unit): Boolean

    /** 显示旧页并进入官方登录入口（条款/短信）；返回 false 表示旧页不可用。 */
    fun openOfficialSignIn(): Boolean

    /** 关闭旧页登录流程（回到原生）；返回 false 表示无法关闭。 */
    fun cancelOfficialSignIn(): Boolean

    /** 显示旧页并尽量直达 [target]；返回 false 表示旧页不可用。 */
    fun openLegacy(target: LaundryLegacyTarget): Boolean
}

/**
 * 旧页 WebView 的最小宿主通道（由 `ServiceActivity` 用现有 WebView 几行实现，见 `LAUNDRY-SLICE-WIRING.md`）。
 * `evaluate` 的 `callback` 接收 `evaluateJavascript` 的原始 JSON 结果文本；旧页未就绪（url 不是本地入口）时返回 false。
 */
internal interface LaundryLegacyChannel {
    fun evaluate(script: String, callback: (String?) -> Unit): Boolean

    /** 显示/隐藏旧页（宿主翻转 `web` 并调用既有 `presentNativeServiceLayers`）；不可用时返回 false。 */
    fun showLegacy(visible: Boolean): Boolean
}

/**
 * 旧页逃生口脚本。只调用旧页既有全局能力：`ujing.init()`（旧控制器初始化/重读会话）、
 * `window.nynuAction(...)`（旧原生桥已有动作分发，等价于点击旧页既有按钮），不改旧 JS、不新增动作。
 * 选择器找不到目标时回退调用 `ujing.init()` 让旧页回到与当前会话一致的官方入口；仍失败就只显示旧页由用户操作。
 */
internal object LaundryLegacyScripts {
    const val READ_FAVORITES: String =
        "(function(){try{return JSON.stringify({washers:localStorage.getItem('nynu-ujing-washers-v1'),stores:localStorage.getItem('nynu-ujing-stores-v1')})}catch(e){return ''}})()"

    const val OPEN_SIGN_IN: String =
        "(function(){try{if(document.querySelector('#ujing-phone'))return 'login';if(typeof ujing!=='undefined'&&typeof ujing.init==='function'){ujing.init();return 'init'}return 'none'}catch(e){return 'error'}})()"

    private fun oldAction(action: String, selector: String): String =
        """(function(){try{var b=document.querySelector('$selector');if(b){if(typeof window.nynuAction==='function'){window.nynuAction('$action')}else{b.click()}return 'open'}if(typeof ujing!=='undefined'&&typeof ujing.init==='function'){ujing.init();return 'init'}return 'none'}catch(e){return 'error'}})()"""

    val OPEN_SCAN: String = oldAction("ujing-scan", """[data-act="ujing-scan"]""")
    val OPEN_FAVORITES: String = oldAction("ujing-favorites", """[data-act="ujing-favorites"]""")
}

/**
 * 解析 `evaluateJavascript` 的原始 JSON 结果文本：JS 返回字符串时为 JSON 字符串字面量；`null`/`undefined`
 * 或非字符串结果返回 null（旧页脚本约定只返回字符串）。
 */
internal fun decodeLegacyJsValue(raw: String?): String? {
    if (raw == null) return null
    val trimmed = raw.trim()
    // evaluateJavascript 对字符串结果输出 JSON 字符串字面量；不接受未加引号的松散 token 或对象/数字。
    if (trimmed.isEmpty() || trimmed == "null" || !trimmed.startsWith("\"")) return null
    return try {
        JSONTokener(trimmed).nextValue() as? String
    } catch (_: Exception) {
        null
    }
}

/**
 * 解析 `READ_FAVORITES` 结果：JS 返回 `JSON.stringify({washers,stores})`，经 `evaluateJavascript` 再编码一次。
 * 任何解析失败/类型异常返回 null（按读取失败提示重试），不猜测收藏内容。
 */
internal fun parseLegacyFavoritesReply(raw: String?): LaundryFavoritesRaw? {
    val payload = decodeLegacyJsValue(raw) ?: return null
    if (payload.isBlank()) return null
    val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return null
    fun read(key: String): Pair<Boolean, String?> {
        if (!obj.has(key)) return false to null
        return when (val value = obj.opt(key)) {
            null, JSONObject.NULL -> true to null
            is String -> true to value
            else -> false to null
        }
    }
    val (washersOk, washers) = read("washers")
    val (storesOk, stores) = read("stores")
    if (!washersOk || !storesOk) return null
    return LaundryFavoritesRaw(washers, stores)
}

/** 旧页逃生口/只读收藏的实际实现：所有 JS 交互经 [LaundryLegacyChannel]。 */
internal class WebViewLaundryLegacyControl(
    private val channel: LaundryLegacyChannel,
) : LaundryLegacyControl {
    override fun readFavorites(callback: (LaundryFavoritesRaw?) -> Unit): Boolean =
        try {
            channel.evaluate(LaundryLegacyScripts.READ_FAVORITES) { raw ->
                val parsed = runCatching { parseLegacyFavoritesReply(raw) }.getOrNull()
                runCatching { callback(parsed) }
            }
        } catch (_: Exception) {
            false
        }

    override fun openOfficialSignIn(): Boolean {
        if (!showLegacy(true)) return false
        runCatching { channel.evaluate(LaundryLegacyScripts.OPEN_SIGN_IN) { } }
        return true
    }

    override fun cancelOfficialSignIn(): Boolean = showLegacy(false)

    override fun openLegacy(target: LaundryLegacyTarget): Boolean {
        if (!showLegacy(true)) return false
        // 待确认/进行中订单：让旧页重新读取会话并按其既有 restoreAccount 进入订单页；其余目标直达既有入口。
        val script = when (target) {
            LaundryLegacyTarget.Scan -> LaundryLegacyScripts.OPEN_SCAN
            is LaundryLegacyTarget.FavoriteWasher -> LaundryLegacyScripts.OPEN_FAVORITES
            LaundryLegacyTarget.PendingOrder -> LaundryLegacyScripts.OPEN_SIGN_IN
        }
        runCatching { channel.evaluate(script) { } }
        return true
    }

    private fun showLegacy(visible: Boolean): Boolean = try {
        channel.showLegacy(visible)
    } catch (_: Exception) {
        false
    }
}

/** `LaundryHostPort` 真实组合：会话/退出走 [LaundrySessionBackend]，官方登录/旧页/旧路径走 [LaundryLegacyControl]。 */
internal class UjingHostPort(
    private val session: LaundrySessionBackend,
    private val legacy: LaundryLegacyControl,
) : LaundryHostPort {
    override fun session(): LaundryHostSession = session.session()

    override fun openOfficialSignIn(): Boolean = legacy.openOfficialSignIn()

    override fun cancelOfficialSignIn(): Boolean = legacy.cancelOfficialSignIn()

    override fun signOut(): Boolean = session.signOut()

    override fun openLegacy(target: LaundryLegacyTarget): Boolean = legacy.openLegacy(target)
}

/**
 * `LaundryReadGateway` 真实组合：真实 `UjingApi` 读取 + 旧页只读收藏。
 * 读取任务提交到注入的 [executor]（默认由 `LaundrySliceHost` 提供单线程守护线程执行器）；不新增请求/重试。
 * 读取前的参数校验与回包边界复用既有 [HostLaundryReadUi.query]（非法楼栋关键词/洗衣房编号不发请求，文案不变），
 * 上游调用仍经 [LaundryUjingReader] → 现有 `UjingApi`；成功/失败/401/2005 分类由 [LaundryReadReplies.from] 统一处理。
 */
internal class UjingReadGateway(
    private val session: LaundrySessionBackend,
    private val reader: LaundryUjingReader,
    private val legacy: LaundryLegacyControl,
    private val executor: Executor,
    private val favorites: LaundryFavoritesBackend? = null,
    private val onAvailability: ((String, Int, JSONObject) -> Unit)? = null,
) : LaundryReadGateway {
    override fun readBuilding(keyword: String, sink: LaundryReadSink): Boolean =
        read(sink) { token -> reader.hostQuery("buildingStores", JSONObject().put("keyword", keyword), token) }

    override fun readEastNearby(sink: LaundryReadSink): Boolean =
        read(sink) { token -> reader.hostQuery("eastNearbyStores", JSONObject(), token) }

    override fun readStoreAvailability(storeId: String, deviceTypeId: Int, name: String, sink: LaundryReadSink): Boolean =
        read(sink) { token ->
            val args = JSONObject().put("storeId", storeId).put("name", name)
            if (deviceTypeId > 0) args.put("deviceTypeId", deviceTypeId)
            val reply = reader.hostQuery("storeAvailability", args, token)
            if (onAvailability != null && reply is LaundryReadReply.Ok) runCatching {
                if (session.token() == token) onAvailability?.invoke(storeId, deviceTypeId, reply.data)
            }
            // Some scanned washers are no longer in U净's room index: reserve returns 1614 and
            // store-info returns 500. Their saved QR still resolves single-machine status.
            if (reply is LaundryReadReply.Failed && deviceTypeId == 0) {
                val qr = favoriteWasherQrForStore(storeId)
                if (qr != null) {
                    val scan = UjingApi.scan(token, qr)
                    val payload = scan.optJSONObject("data")?.optJSONObject("result")
                    if (UjingApi.succeeded(scan) && payload != null) {
                        val found = payload.optString("orderId")
                        val hasOrder = found.matches(Regex("[0-9]{1,32}")) && !found.matches(Regex("0+"))
                        val data = JSONObject().put("deviceId", payload.optString("deviceId"))
                            .put("hasOrder", hasOrder)
                            .put("createOrderEnabled", payload.opt("createOrderEnabled"))
                            .put("reason", payload.optString("reason"))
                        return@read LaundryReadReply.Ok(data)
                    }
                }
            }
            reply
        }

    private fun favoriteWasherQrForStore(storeId: String): String? {
        val raw = try { favorites?.read()?.washers } catch (_: Exception) { null } ?: return null
        val rows = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        for (i in 0 until minOf(rows.length(), 500)) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("storeId") != storeId) continue
            val qr = row.optString("qrCode")
            if (qr.isNotBlank() && qr.length <= 2048 && qr.none(Char::isISOControl)) return qr
        }
        return null
    }

    private fun read(sink: LaundryReadSink, request: (String) -> LaundryReadReply): Boolean {
        val work = Runnable {
            val reply: LaundryReadReply = try {
                val token = session.token()
                if (token.isEmpty()) {
                    LaundryReadReply.Unauthorized
                } else {
                    val mapped = request(token)
                    if (mapped is LaundryReadReply.Unauthorized) {
                        // 现有 401 语义：token 仍匹配才清除 Vault/订单；失效旧 token 不清新会话。
                        runCatching { session.expire(token) }
                    }
                    mapped
                }
            } catch (_: SocketTimeoutException) {
                LaundryReadReply.Failed("U净请求超时，请稍后重试")
            } catch (_: Exception) {
                LaundryReadReply.Failed("网络异常，请稍后重试")
            }
            runCatching { sink.complete(reply) }
        }
        return try {
            executor.execute(work)
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    override fun readFavorites(sink: LaundryReadSink): Boolean = try {
        val local = favorites?.read()
        if (local != null) {
            runCatching { sink.complete(LaundryReadReply.Ok(favoritesData(local))) }
            true
        } else {
            legacy.readFavorites { raw ->
                if (raw != null) runCatching { favorites?.migrate(raw) }
                val reply: LaundryReadReply = if (raw == null) {
                    LaundryReadReply.Failed("收藏暂时无法读取，请稍后重试。")
                } else {
                    LaundryReadReply.Ok(favoritesData(raw))
                }
                runCatching { sink.complete(reply) }
            }
        }
    } catch (_: Exception) {
        false
    }

    private fun favoritesData(raw: LaundryFavoritesRaw): JSONObject = JSONObject()
        .put("washers", raw.washers ?: JSONObject.NULL)
        .put("stores", raw.stores ?: JSONObject.NULL)
}

/**
 * 会话映射规则（纯函数，供真实 `UjingVaultSessionBackend` 与测试共用；对照 `MainActivity.java:525-538`）：
 *  - `signedIn` = token 非空；`phone` 始终透传（未登录时用于登录页的“上次账号”掩码提示）；
 *  - `orderId`/`orderPending` 仅在已登录时有效（对照 `session` 回包：token 为空时返回 `""`/false）；
 *  - `tokenMatches` 对照 `MainActivity.java:745`：当前保存的 token 等于请求 token 才清理 401 会话。
 */
internal object UjingSessionRules {
    const val PREFS: String = "ujing"

    /** 与 `MainActivity.clearUjingOrder`（L806-812）完全一致的订单相关键；退出/401 时清除。 */
    val ORDER_KEYS: List<String> = listOf(
        "orderId", "orderDeviceId", "orderPending", "orderStoreId", "orderDeviceTypeId",
        "orderMacAddress", "orderModuleType", "orderServiceSubjectId", "orderAlipayUrl", "orderAlipayOrder",
        // 服务端确认付款标记绑定当前订单；退出/切号/终态清理必须一并清除。
        "orderPayConfirmed",
    )

    fun session(
        phone: String,
        token: String,
        checkoutEnabled: Boolean,
        orderId: String,
        orderPending: Boolean,
    ): LaundryHostSession {
        val signedIn = token.isNotEmpty()
        return LaundryHostSession(
            signedIn = signedIn,
            phone = phone,
            checkoutEnabled = checkoutEnabled,
            orderId = if (signedIn) orderId else "",
            orderPending = signedIn && orderPending,
        )
    }

    fun tokenMatches(stored: String?, request: String): Boolean =
        stored != null && stored.isNotEmpty() && stored == request
}

/**
 * 复用既有 `HostLaundryReadUi.query`：trim/校验楼栋关键词（≤ 空格）、校验洗衣房编号、按既有
 * `LaundryCatalogue.snapshot` 口径读取上游；`programs` 属第二片，这里不会被调用。
 */
internal fun LaundryUjingReader.hostQuery(operation: String, args: JSONObject, token: String): LaundryReadReply {
    val reply = HostLaundryReadUi.query(
        operation,
        args,
        { keyword -> buildingStores(token, keyword) },
        { eastNearbyStores(token) },
        { store, type, name -> storeAvailability(token, store, type, name) },
        { error("programs is not part of the U净 first slice") },
    )
    if (reply.issue.isNotEmpty()) return LaundryReadReply.Failed(reply.issue)
    return LaundryReadReplies.from(reply.response)
}
