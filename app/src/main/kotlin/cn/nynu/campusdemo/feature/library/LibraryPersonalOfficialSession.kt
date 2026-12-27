package cn.nynu.campusdemo.feature.library

import cn.nynu.campusdemo.LibraryRenewAttempt
import cn.nynu.campusdemo.LibrarySync
import cn.nynu.campusdemo.LibrarySyncBoundary
import org.json.JSONArray
import org.json.JSONObject

/**
 * 官方馆方会话的薄端口：Android 宿主用既有 `LibrarySync`（官方 WebView + CAS/SSO + 既有读取器 + 既有回跳边界）
 * 实现；JVM 测试用假会话回填合成官方数据。本模块不直接联网。
 *
 * 官方会话结果：
 *  - 读取：`data` 是 `LibraryLoanReadLoop`/`LibraryLoanContract` 校验后的借阅快照，失败时 `data=null` + `issue`；
 *  - 续借：`data` 是 [LibraryPersonalRenewScript] 的官方观察（`accepted`/`message`/`before`/`after`/`afterIssue`），
 *    提交前阻止时为 `{stage:"before", blocked:"..."}`，或 `issue` 表示未观察到结果（登录/验证/超时/网络/拦截/响应异常等）。
 */
internal data class LibraryOfficialResult(
    val data: JSONObject?,
    val issue: String?,
)

internal interface LibraryPersonalOfficialSession {
    /** 执行一次官方读取；返回 true 后至多回调一次；false 表示未启动。 */
    fun read(requestId: String, callback: (LibraryOfficialResult) -> Unit): Boolean

    /**
     * 在同一官方会话内执行“前读 → 复核确认时 ID 与到期日 → 现有 `reNew` → 后读”，回填官方观察。
     * [attempt] 是既有一次性续借守卫：脚本交接后页面重载/复查异常都不得再次注入或重放续借。
     */
    fun renew(
        requestId: String,
        ids: List<String>,
        dueDates: Map<String, String>,
        attempt: LibraryRenewAttempt,
        callback: (LibraryOfficialResult) -> Unit,
    ): Boolean

    /** 尽力关闭/停止对应官方会话；之后仍可能迟到回调，由 [LibraryPersonalAdapter] 丢弃。 */
    fun cancel(requestId: String)
}

/**
 * 官方页内续借观察脚本（薄 JS 桥，仅做官方请求与原始数据回传；逐本结果由本机状态机判定）。
 *
 * 官方请求顺序（不新增端点、参数或重试）：
 *   1. `POST /find/homePage/getGroupCode` 取 `groupCode`（同旧读取器）；
 *   2. `POST /find/loanInfo/loanList` 读提交前官方列表，并按用户确认时的稳定借阅 ID 与到期日逐项复核；
 *   3. 仅在复核全部通过后 `POST /find/lendbook/reNew` 提交续借（现有写请求，一次）；
 *   4. `POST /find/loanInfo/loanList` 读提交后官方到期日。
 * 复核失败、列表不完整、分页不全、重复/缺失 ID、到期日变化或缺失、登录失效时返回 `{stage:"before", blocked:...}`，
 * 绝不发出 `reNew`。逐本 `confirmed/failed/unknown` 仍由 Kotlin [LibraryPersonalContract.judgeRenew] 判定。
 */
internal object LibraryPersonalRenewScript {
    const val GLOBAL = "__nynuLibRenewObs"

    val BODY: String = """
(async (ids, confirmedDues) => {
  const origin = "https://mfindnynu.libsp.cn";
  if (location.origin !== origin) return {stage:"before", blocked:"origin"};
  const jsTrim = value => {
    if (typeof value !== "string") return null;
    const isSpace = ch => {
      const c = ch.charCodeAt(0);
      return (c >= 9 && c <= 13) || (c >= 0x2000 && c <= 0x200a) ||
        c === 0x20 || c === 0xa0 || c === 0x1680 || c === 0x2028 || c === 0x2029 ||
        c === 0x202f || c === 0x205f || c === 0x3000 || c === 0xfeff;
    };
    let start = 0, end = value.length;
    while (start < end && isSpace(value[start])) start++;
    while (end > start && isSpace(value[end - 1])) end--;
    return value.slice(start, end);
  };
  const normalizeDate = value => {
    const trimmed = jsTrim(value);
    return trimmed && trimmed.length <= 240 ? trimmed : "";
  };
  if (!Array.isArray(ids) || !ids.length || ids.length > 20) return {stage:"before", blocked:"input"};
  const seen = new Set();
  for (const id of ids) {
    if (typeof id !== "string" || !id || id.length > 128 || seen.has(id)) {
      return {stage:"before", blocked:"input"};
    }
    seen.add(id);
  }
  const expected = new Map();
  if (Array.isArray(confirmedDues)) {
    for (const entry of confirmedDues) {
      let key, value;
      if (Array.isArray(entry) && entry.length === 2) { key = entry[0]; value = entry[1]; }
      else if (entry && typeof entry === "object" && typeof entry.id === "string") { key = entry.id; value = entry.dueDate; }
      else return {stage:"before", blocked:"input"};
      if (typeof key !== "string" || !key || key.length > 128 || expected.has(key) || !seen.has(key)) {
        return {stage:"before", blocked:"input"};
      }
      const date = normalizeDate(value);
      if (!date) return {stage:"before", blocked:"input"};
      expected.set(key, date);
    }
    if (expected.size !== ids.length) return {stage:"before", blocked:"input"};
  } else if (confirmedDues && typeof confirmedDues === "object") {
    const keys = Object.keys(confirmedDues);
    if (keys.length !== ids.length) return {stage:"before", blocked:"input"};
    for (const key of keys) {
      if (!seen.has(key)) return {stage:"before", blocked:"input"};
      const date = normalizeDate(confirmedDues[key]);
      if (!date) return {stage:"before", blocked:"input"};
      expected.set(key, date);
    }
  } else {
    return {stage:"before", blocked:"input"};
  }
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
  const countOk = (value, length) => {
    if (value === undefined || value === null || value === "") return true;
    let n = null;
    if (typeof value === "number" && Number.isInteger(value) && value >= 0) n = value;
    else if (typeof value === "string" && value.length <= 9) {
      let digits = true;
      for (const ch of value) if (ch < "0" || ch > "9") digits = false;
      if (digits) n = Number(value);
    }
    return n !== null && n <= length;
  };
  const readList = reply => {
    if (reply?.success !== true) return null;
    const data = reply.data;
    if (!data || typeof data !== "object") return null;
    const rows = data.searchResult;
    if (!Array.isArray(rows) || rows.length > 50) return null;
    if (!countOk(data.numFound, rows.length) || !countOk(data.total, rows.length)) return null;
    const map = new Map();
    for (const row of rows) {
      if (!row || typeof row !== "object") return null;
      const rawId = jsTrim(row.loanId);
      if (rawId == null || rawId.length > 128) return null;
      if (!rawId) continue;
      if (map.has(rawId)) return null;
      const rawDate = jsTrim(row.normReturnDate);
      if (rawDate != null && rawDate.length > 240) return null;
      map.set(rawId, normalizeDate(row.normReturnDate));
    }
    return map;
  };
  const toObject = map => {
    const out = {};
    for (const [key, value] of map) out[key] = value;
    return out;
  };
  const list = ids.slice();
  let stage = "before", before = {}, accepted = null, message = "";
  try {
    const config = await call("/find/homePage/getGroupCode", {mappingPath:""}, "");
    const group = String(config?.data?.groupCode || "");
    if (!/^[0-9]{1,12}$/.test(group)) throw Error("response");
    const params = {page:1, rows:50, searchType:1, searchContent:"", sortType:0, startDate:null, endDate:null};
    const beforeReply = await call("/find/loanInfo/loanList", params, group);
    if (beforeReply?.success !== true) return {stage:"before", blocked:"login"};
    const beforeMap = readList(beforeReply);
    if (!beforeMap) return {stage:"before", blocked:"list"};
    for (const id of list) {
      if (!beforeMap.has(id)) return {stage:"before", blocked:"list"};
      const actual = beforeMap.get(id);
      if (!actual || actual !== expected.get(id)) return {stage:"before", blocked:"list"};
    }
    before = toObject(beforeMap);
    stage = "submit";
    const reply = await call("/find/lendbook/reNew", list, group);
    accepted = reply?.success !== false;
    message = accepted ? "" : String(reply?.message || "");
    if (!accepted) return {stage:"submit", accepted:false, message, before, after:null};
    stage = "after";
    try {
      const afterReply = await call("/find/loanInfo/loanList", params, group);
      if (afterReply?.success !== true) return {stage:"after", accepted:true, message:"", before, after:null, afterIssue:"login"};
      const afterMap = readList(afterReply);
      if (!afterMap) return {stage:"after", accepted:true, message:"", before, after:null, afterIssue:"response"};
      return {stage:"after", accepted:true, message:"", before, after: toObject(afterMap)};
    } catch (e) {
      return {stage:"after", accepted:true, message:"", before, after:null, afterIssue: e?.message === "login" ? "login" : "response"};
    }
  } catch (e) {
    const code = e?.message === "login" ? "login" : "response";
    if (accepted === true && stage === "after") return {stage:"after", accepted:true, message:"", before, after:null, afterIssue:code};
    if (stage === "before") return {stage:"before", blocked:code};
    return {stage, error: code};
  }
})
""".trim()

    /** 注入脚本并用续借专属的页内变量暂存结果。 */
    fun inject(ids: List<String>, dueDates: Map<String, String> = emptyMap()): String {
        val list = JSONArray(ids).toString()
        val dues = JSONObject(dueDates).toString()
        return "window.$GLOBAL=null;($BODY)($list,$dues).then(v=>{window.$GLOBAL=v})" +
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
 *  - 脚本返回 `blocked`（提交前阻止）原样交给适配器；返回 `error`（登录/响应）时分别映射 `login`/`response`；
 *    `accepted` 观察原样交给宿主适配器，逐本结果不在 JS/本类中判定。
 */
internal class LibraryPersonalRenewReadLoop(
    private val ids: List<String>,
    private val attempt: LibraryRenewAttempt,
    private val dueDates: Map<String, String> = emptyMap(),
    private val script: String = LibraryPersonalRenewScript.inject(ids, dueDates),
) : LibrarySync.LoanReadLoop {
    private enum class Phase { Opening, Ready, Injecting, Waiting, Polling, Finished }

    private var generation = 0L
    private var phase = Phase.Opening
    private var url: String? = null
    override var writeHandedOff = false
        private set
    private var finished = false
    private var navigatedAfterInject = false
    private var pollsAfterNavigation = 0

    override fun navigating() {
        generation++
        url = null
        phase = Phase.Opening
        if (writeHandedOff && !finished) navigatedAfterInject = true
    }

    override fun ready(address: String) {
        if (url == address) return
        generation++
        url = address
        phase = Phase.Ready
        if (writeHandedOff) pollsAfterNavigation = 0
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
                if (writeHandedOff) {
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
                writeHandedOff = true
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

    private fun deliver(port: LibrarySync.LoanReadPort, raw: String) {
        if (finished) return
        finished = true
        phase = Phase.Finished
        val obj = if (raw.length <= MAX_RESULT) LibrarySyncBoundary.parseObject(raw) else null
        if (obj == null) {
            port.error("response")
            return
        }
        if (obj.opt("blocked") is String) {
            port.done(obj)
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

    private companion object {
        const val MAX_RESULT = 40_000
        const val POLL_MS = 300L
        const val NAVIGATION_POLLS = 2
    }
}
