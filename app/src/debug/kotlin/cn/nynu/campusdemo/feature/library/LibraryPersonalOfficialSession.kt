package cn.nynu.campusdemo.feature.library

import cn.nynu.campusdemo.LibraryRenewAttempt
import cn.nynu.campusdemo.LibrarySync
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 官方馆方会话的薄端口：Android 宿主用既有 `LibrarySync`（官方 WebView + CAS/SSO + 既有读取器 + 既有回跳边界）
 * 实现；JVM 测试用假会话回填合成官方数据。本模块不直接联网。
 *
 * [data]/[issue] 与既有 `MainActivity.librarySilentResult(id, renew, data, issue)` 的语义一致：
 *  - 读取：`data` 是 `LibraryLoanReadLoop`/`LibraryLoanContract` 校验后的借阅快照，失败时 `data=null` + `issue`；
 *  - 续借：`data` 是 [LibraryPersonalRenewScript] 的官方观察（`accepted`/`message`/`before`/`after`/`afterIssue`），
 *    或 `issue` 表示未观察到结果（登录/验证/超时/网络/拦截/响应异常等）。
 */
internal data class LibraryOfficialResult(
    val data: JSONObject?,
    val issue: String?,
)

internal interface LibraryPersonalOfficialSession {
    /** 执行一次官方读取；返回 true 后至多回调一次；false 表示未启动。 */
    fun read(requestId: String, callback: (LibraryOfficialResult) -> Unit): Boolean

    /**
     * 在同一官方会话内执行“前读 → 现有 `reNew` → 后读”，回填官方观察。
     * [attempt] 是既有一次性续借守卫：脚本交接后页面重载/复查异常都不得再次注入或重放续借。
     */
    fun renew(
        requestId: String,
        ids: List<String>,
        attempt: LibraryRenewAttempt,
        callback: (LibraryOfficialResult) -> Unit,
    ): Boolean

    /** 尽力关闭/停止对应官方会话；之后仍可能迟到回调，由 [LibraryPersonalAdapter] 丢弃。 */
    fun cancel(requestId: String)
}

/**
 * 官方页内续借观察脚本（薄 JS 桥，仅做官方请求与原始数据回传；不判定逐本结果、不做本机状态机）。
 *
 * 复用的现有请求与旧 `library-renew-reader.js` 完全一致，不新增端点/权限：
 *   1. `POST /find/homePage/getGroupCode` 取 `groupCode`（同旧读取器）；
 *   2. `POST /find/loanInfo/loanList` 读提交前官方到期日；
 *   3. `POST /find/lendbook/reNew` 提交续借（现有写请求，一次）；
 *   4. `POST /find/loanInfo/loanList` 读提交后官方到期日。
 * 只回传 `{accepted, message, before, after?, afterIssue?}` 或 `{stage, error}`；逐本
 * `confirmed/failed/unknown` 仍由 Kotlin [LibraryPersonalContract.judgeRenew] 按前后到期日判定。
 */
internal object LibraryPersonalRenewScript {
    const val GLOBAL = "__nynuLibRenewObs"

    val BODY: String = """
(async (ids) => {
  const origin = "https://mfindnynu.libsp.cn";
  if (location.origin !== origin) return {stage:"before", error:"origin"};
  const list = Array.isArray(ids) ? ids.filter(x => typeof x === "string" && x && x.length <= 128).slice(0, 20) : [];
  if (!list.length) return {stage:"before", error:"input"};
  const send = (path, body, headers) => new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", path, true);
    xhr.timeout = 20000;
    for (const [key, value] of Object.entries(headers)) xhr.setRequestHeader(key, value);
    xhr.onload = () => resolve(xhr);
    xhr.onerror = xhr.ontimeout = () => reject(Error("response"));
    xhr.send(JSON.stringify(body));
  });
  const call = async (path, body, group) => {
    const headers = {Accept:"application/json", "Content-Type":"application/json"};
    if (group) headers.groupcode = group;
    const xhr = await send(path, body, headers);
    if (xhr.status === 401 || xhr.status === 403) throw Error("login");
    if (xhr.status < 200 || xhr.status >= 300) throw Error("response");
    try { return JSON.parse(xhr.responseText); } catch { throw Error("response"); }
  };
  const dues = reply => {
    const rows = Array.isArray(reply?.data?.searchResult) ? reply.data.searchResult : [];
    const map = {};
    for (const row of rows) {
      if (row && typeof row.loanId === "string" && row.loanId) {
        map[row.loanId] = typeof row.normReturnDate === "string" ? row.normReturnDate : "";
      }
    }
    return map;
  };
  let stage = "before", before = {}, accepted = null, message = "";
  try {
    const config = await call("/find/homePage/getGroupCode", {mappingPath:""}, "");
    const group = String(config?.data?.groupCode || "");
    if (!/^[0-9]{1,12}$/.test(group)) throw Error("response");
    const params = {page:1, rows:50, searchType:1, searchContent:"", sortType:0, startDate:null, endDate:null};
    const beforeReply = await call("/find/loanInfo/loanList", params, group);
    if (beforeReply?.success !== true) return {stage:"before", error:"login"};
    before = dues(beforeReply);
    stage = "submit";
    const reply = await call("/find/lendbook/reNew", list, group);
    accepted = reply?.success !== false;
    message = accepted ? "" : String(reply?.message || "");
    if (!accepted) return {stage:"submit", accepted:false, message, before, after:null};
    stage = "after";
    try {
      const afterReply = await call("/find/loanInfo/loanList", params, group);
      if (afterReply?.success !== true) return {stage:"after", accepted:true, message:"", before, after:null, afterIssue:"login"};
      return {stage:"after", accepted:true, message:"", before, after: dues(afterReply)};
    } catch (e) {
      return {stage:"after", accepted:true, message:"", before, after:null, afterIssue: e?.message === "login" ? "login" : "response"};
    }
  } catch (e) {
    const code = e?.message === "login" ? "login" : "response";
    if (accepted === true && stage === "after") return {stage:"after", accepted:true, message:"", before, after:null, afterIssue:code};
    return {stage, error: code};
  }
})
""".trim()

    /** 注入脚本并把结果暂存到独立全局变量；与旧 `window.__nynuLib` 互不干扰。 */
    fun inject(ids: List<String>): String {
        val list = JSONArray(ids).toString()
        return "window.$GLOBAL=null;($BODY)($list).then(v=>{window.$GLOBAL=v})" +
            ".catch(()=>{window.$GLOBAL={stage:'after',error:'response'}});void 0"
    }
}

/**
 * 续借观察轮询器：实现既有 [LibrarySync.LoanReadLoop]，只负责在官方 WebView 页面就绪后注入
 * [LibraryPersonalRenewScript]、等待官方观察并把结果交给 [LibrarySync.LoanReadPort]。
 *
 * 与旧 `LibrarySync` 续借路径保持同一安全语义：
 *  - 续借**不自动重新登录**（旧 renew 路径在脚本交接后也不会再走 `startLogin`）；登录/验证/网络/超时失败
 *    一律回填失败/未确认，由 Kotlin 判 `unknown` 并引导用户走官方登录/验证后再刷新；
 *  - 注入脚本前先消费 [LibraryRenewAttempt]（一次性守卫），脚本注入后绝不再次注入；若页面在注入后导航/重载，
 *    只短暂轮询页内结果，拿不到就报响应异常（`unknown`），绝不重放 `reNew`；
 *  - 脚本返回 `error`（登录/响应）时分别映射 `login`/`response`；`accepted` 观察原样交给宿主适配器，
 *    逐本结果不在 JS/本类中判定。
 */
internal class LibraryPersonalRenewReadLoop(
    private val ids: List<String>,
    private val attempt: LibraryRenewAttempt,
    private val script: String = LibraryPersonalRenewScript.inject(ids),
) : LibrarySync.LoanReadLoop {
    private enum class Phase { Opening, Ready, Injecting, Waiting, Polling, Finished }

    private var generation = 0L
    private var phase = Phase.Opening
    private var url: String? = null
    private var injected = false
    private var finished = false
    private var navigatedAfterInject = false
    private var pollsAfterNavigation = 0

    override fun navigating() {
        generation++
        url = null
        phase = Phase.Opening
        if (injected && !finished) navigatedAfterInject = true
    }

    override fun ready(address: String) {
        if (url == address) return
        generation++
        url = address
        phase = Phase.Ready
        if (injected) pollsAfterNavigation = 0
    }

    override fun step(address: String, port: LibrarySync.LoanReadPort) {
        if (finished || url != address || !port.active()) return
        val ticket = generation
        fun accepts(expected: Phase) =
            generation == ticket && phase == expected && port.active() && !finished

        when (phase) {
            Phase.Ready -> {
                if (ids.isEmpty()) {
                    fail(port, "response")
                    return
                }
                if (injected) {
                    // 页面在注入后重新就绪：续借可能已经交给官方，绝不再次注入，只短暂等待页内结果。
                    navigatedAfterInject = true
                    pollsAfterNavigation = 0
                    phase = Phase.Waiting
                    port.wake(POLL_MS)
                    return
                }
                if (!attempt.asBoolean) {
                    fail(port, "response")
                    return
                }
                phase = Phase.Injecting
                injected = true
                port.evaluate(script) {
                    if (accepts(Phase.Injecting)) {
                        phase = Phase.Waiting
                        port.wake(POLL_MS)
                    }
                }
            }
            Phase.Waiting -> {
                phase = Phase.Polling
                port.evaluate("window.${LibraryPersonalRenewScript.GLOBAL} || null") { raw ->
                    if (!accepts(Phase.Polling)) return@evaluate
                    if (raw == null || raw == "null") {
                        if (navigatedAfterInject) {
                            pollsAfterNavigation++
                            if (pollsAfterNavigation >= NAVIGATION_POLLS) {
                                fail(port, "response")
                                return@evaluate
                            }
                        }
                        phase = Phase.Waiting
                        port.wake(POLL_MS)
                    } else {
                        deliver(port, raw)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun deliver(port: LibrarySync.LoanReadPort, raw: String?) {
        if (finished) return
        finished = true
        phase = Phase.Finished
        val obj = parseObject(raw)
        if (obj == null) {
            port.error("response")
            return
        }
        if (obj.has("error")) {
            port.error(if (obj.optString("error") == "login") "login" else "response")
            return
        }
        if (obj.opt("accepted") is Boolean) {
            port.done(obj)
            return
        }
        port.error("response")
    }

    private fun fail(port: LibrarySync.LoanReadPort, code: String) {
        if (finished) return
        finished = true
        phase = Phase.Finished
        port.error(code)
    }

    private fun parseObject(raw: String?): JSONObject? = try {
        when (val parsed = JSONTokener(raw ?: "{}").nextValue()) {
            is JSONObject -> parsed
            is String -> JSONObject(parsed)
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val POLL_MS = 300L
        const val NAVIGATION_POLLS = 2
    }
}
