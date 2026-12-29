package cn.nynu.campusdemo.feature.power

import android.app.Activity
import android.os.SystemClock
import android.widget.FrameLayout
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.CampusNetwork
import cn.nynu.campusdemo.feature.learning.LearningVault
import org.json.JSONObject

/**
 * [PowerAuthorizedGateway] ← 现有官方 `AccountSync("power")` + 隐藏官方 WebView。
 *
 * 复用边界（不新增请求/接口/权限）：
 *  - 官方工作区 `https://dk.nynu.edu.cn/outIndex/power`、学校统一认证/续登（`school` vault）、
 *    `power-reader.js` 的 `areas`/`rooms`/`read` 读与错误映射仍由既有 `AccountSync`/`power-reader.js` 完成；
 *  - 参数/回包仍由 `PowerReadContract` 归一化/校验；本类只把 [PowerReadRequest] 映射为既有
 *    `mode`/`params`/`requestId`，并把官方结果回填给控制器；不读本地余额/缓存来伪造成功；
 *  - 同一时刻只有一个 `AccountSync`（与旧 `dormReadBusy` 单通道一致）；控制器已保证单票据，重复调用返回 false；
 *  - `login_required` 或自动续登失败的回包由控制器判为 `LoginRequired`；本类只把官方 `AccountSync`
 *    的 `code=login_required` 或“登录/认证/校园账号/会话”失败提示标为 `authRequired=true`，从不置 `Authorized`；
 *  - 宿主仍需保留账号/退出代次与页面存活门禁：`current()` 必须反映当前页面/账号代次是否仍有效；页面销毁时
 *    调用 [close] 释放隐藏 WebView，并调用 `flow.reset()` 丢弃在途结果。
 *
 * 宿主接线示例（由 lead 接入 `ServiceActivity` 或独立 `PowerActivity`；本类不修改宿主）：
 * ```kotlin
 * val official = PowerOfficialReadHost(
 *     activity = this,
 *     root = requireNotNull(root),           // 现有 FrameLayout 容器，隐藏 WebView 挂载点
 *     schoolVault = LearningVault(this, "school"),
 *     current = { pageAlive && runtimeOwner == owner && runtimeEpoch == epoch },
 *     schoolAccount = { serviceOwner },
 * )
 * val flow = PowerNativeFlow(
 *     directory = BundledDormDirectory(requireNotNull(dir), levels),
 *     gateway = official,
 *     bindings = PowerNativeBindingStore(bindingPreference),
 *     readings = PowerNativeReadingStore(meterCache),
 * )
 * ```
 */
internal class PowerOfficialReadHost(
    private val activity: Activity,
    private val root: FrameLayout,
    private val schoolVault: LearningVault,
    private val current: () -> Boolean,
    private val schoolAccount: () -> String,
    checkFallbackVersion: Boolean = false,
) : PowerAuthorizedGateway {
    private val versionNetwork = if (checkFallbackVersion) CampusNetwork(activity) { _, _, _ -> } else null
    private val versionGate = PowerFallbackVersionGate(::active) { activity.runOnUiThread(it) }
    private var reader: AccountSync? = null
    private var readerTicket: PowerTicket? = null
    @Volatile private var closed = false

    override fun read(ticket: PowerTicket, request: PowerReadRequest, complete: (PowerReadReply) -> Unit): Boolean {
        if (!active() || reader != null) return false
        val network = versionNetwork
        if (network?.configured() != true) return readOfficial(ticket, request, complete)
        return versionGate.read(ticket, request, network::powerFallbackVersion, ::readOfficial, complete)
    }

    private fun active(): Boolean = !closed && current()

    private fun readOfficial(ticket: PowerTicket, request: PowerReadRequest, complete: (PowerReadReply) -> Unit): Boolean {
        if (!active() || reader != null) return false
        val params = runCatching { request.params() }.getOrNull() ?: return false
        val account = schoolAccount().trim().takeIf { ACCOUNT.matches(it) }.orEmpty()
        var finished = false
        val host = object : AccountSync.Host {
            override fun schoolVault(): LearningVault = schoolVault

            override fun clearSchoolPassword(): Boolean = false

            override fun syncStage(stage: String) = Unit

            override fun syncAuthenticated(identity: JSONObject?) = Unit

            override fun syncStep(detail: String) = Unit

            override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) = Unit

            override fun showLearningVerification(visible: Boolean) = Unit

            override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                if (finished || sender !== reader || readerTicket != ticket) return
                finished = true
                reader = null
                readerTicket = null
                if (active()) complete(PowerReadReply(issue = message.ifBlank { "电费页面已中断，请重试" }))
            }

            override fun powerComplete(id: String, data: JSONObject?, issue: String?) {
                if (finished || id != ticket.id || readerTicket != ticket) return
                finished = true
                reader = null
                readerTicket = null
                if (active()) complete(
                    PowerReadReply(
                        data = data,
                        issue = issue,
                        authRequired = authRequiredFor(data, issue),
                    ),
                )
            }
        }
        var sync: AccountSync? = null
        return try {
            val created = AccountSync(
                activity, root, host, "power", account, "", SystemClock.elapsedRealtime(),
                "", false, false, request.kind.wire, params, ticket.id,
            )
            sync = created
            reader = created
            readerTicket = ticket
            created.start()
            true
        } catch (_: Exception) {
            finished = true
            if (readerTicket == ticket) {
                readerTicket = null
                reader = null
            }
            runCatching { sync?.close() }
            false
        }
    }

    override fun cancel(ticket: PowerTicket) {
        versionGate.cancel(ticket)
        if (readerTicket == ticket) closeReader()
    }

    /** 页面/宿主销毁时释放隐藏官方 WebView；未完成的读取不再回调成功。 */
    fun close() {
        if (closed) return
        closed = true
        versionGate.cancelPending()
        versionNetwork?.close()
        closeReader()
    }

    private fun closeReader() {
        val sync = reader
        reader = null
        readerTicket = null
        runCatching { sync?.close() }
    }

    /**
     * 仅用于把官方失败归类为「需要重新登录」：`code=login_required`，或官方没有任何数据且失败提示
     * 明确指向登录/认证/校园账号/会话（如自动续登失败）。不会用于置授权成功。
     */
    private fun authRequiredFor(data: JSONObject?, issue: String?): Boolean {
        if (data != null) return data.optString("code") == "login_required"
        val text = issue.orEmpty()
        return "登录" in text || "认证" in text || "校园账号" in text || "会话" in text
    }

    private companion object {
        val ACCOUNT = Regex("[A-Za-z0-9-]{4,40}")
    }
}

/** Runs on the host thread, with ownership also checked before dispatch on the transport thread. */
internal class PowerFallbackVersionGate(
    private val active: () -> Boolean,
    private val post: (() -> Unit) -> Unit,
) {
    private class Check(val ticket: PowerTicket)

    @Volatile private var pending: Check? = null
    private var networkSerial = 0L
    private var blocked = false
    private var allowed = false

    fun read(
        ticket: PowerTicket,
        request: PowerReadRequest,
        send: (String, () -> Boolean, (JSONObject?, String) -> Unit) -> Boolean,
        readOfficial: (PowerTicket, PowerReadRequest, (PowerReadReply) -> Unit) -> Boolean,
        complete: (PowerReadReply) -> Unit,
    ): Boolean {
        if (!active() || pending != null) return false
        if (allowed) return readOfficial(ticket, request, complete)
        val check = Check(ticket)
        pending = check
        // CampusNetwork accepts 1–12 digits. The reader still owns the original PowerTicket.
        networkSerial = networkSerial % 999_999_999_999L + 1
        fun current() = pending === check && active()
        val started = send(networkSerial.toString(), ::current) { data, issue ->
            post {
                if (current()) {
                    pending = null
                    val block = powerFallbackVersionIssue(data, issue, blocked)
                    blocked = block != null
                    allowed = !blocked
                    if (block != null) {
                        complete(PowerReadReply(issue = block))
                    } else if (!readOfficial(check.ticket, request, complete)) {
                        complete(PowerReadReply(issue = PowerNativeCopy.GATEWAY_FAILED))
                    }
                }
            }
        }
        if (!started && pending === check) pending = null
        return started
    }

    fun cancel(ticket: PowerTicket) {
        if (pending?.ticket == ticket) cancelPending()
    }

    fun cancelPending() {
        pending = null
    }
}
