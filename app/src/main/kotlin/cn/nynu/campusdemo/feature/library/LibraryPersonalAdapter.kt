package cn.nynu.campusdemo.feature.library

import cn.nynu.campusdemo.LibraryRenewAttempt
import org.json.JSONObject

/**
 * 官方会话原始回包 → [LibraryPersonalGateway] 回填的映射层（纯 Kotlin + org.json，JVM 可测）。
 *
 * 映射原则（不伪造官方结果）：
 *  - 读取：严格读取既有 `LibraryLoanReadLoop`/`LibraryLoanContract` 归一化后的字段；缺少标题/续借资格、
 *    行结构不符、总数非法都转成 `Failed(Response)`，不补默认值；`renewCount`/`renewLimit`/`blockedReason`
 *    仅在官方数据显式提供时映射，否则保持 `null`（不本地推算）；旧读取器不提供时不要臆造。
 *  - 续借：`accepted` 必须显式为 Boolean；`message` 原样传出（由 `LibraryPersonalContract` 清理/截断）；
 *    `before`/`after` 只接受 `loanId → 到期日字符串` 的映射；业务错误（`error`/`accepted` 缺失）转成
 *    `Failed(login|response)`，由状态机判 `unknown` 并引导官方登录/验证。逐本结果不在本层判定。
 */
internal object LibraryPersonalReplyMapper {
    fun read(raw: LibraryOfficialResult): LibraryReadReply {
        val issue = raw.issue?.takeIf { it.isNotBlank() }
        val data = raw.data
        if (issue != null || data == null) {
            return LibraryReadReply.Failed(LibraryIssue.fromHostCode(issue ?: "response"))
        }
        return try {
            mapReadData(data)
        } catch (_: Exception) {
            LibraryReadReply.Failed(LibraryIssue.Response)
        }
    }

    fun renew(raw: LibraryOfficialResult): LibraryRenewReply {
        val issue = raw.issue?.takeIf { it.isNotBlank() }
        val data = raw.data
        if (issue != null || data == null) {
            return LibraryRenewReply.Failed(LibraryIssue.fromHostCode(issue ?: "response"))
        }
        return try {
            mapRenewData(data)
        } catch (_: Exception) {
            LibraryRenewReply.Failed(LibraryIssue.Response)
        }
    }

    private fun mapReadData(data: JSONObject): LibraryReadReply {
        if (data.has("error")) {
            val code = data.optString("error")
            return LibraryReadReply.Failed(LibraryIssue.fromHostCode(if (code == "login") "login" else "response"))
        }
        val currentArray = data.opt("current") as? org.json.JSONArray ?: throw IllegalArgumentException("current")
        val historyArray = data.opt("history") as? org.json.JSONArray ?: throw IllegalArgumentException("history")
        val current = ArrayList<OfficialLoanRow>(currentArray.length())
        for (index in 0 until currentArray.length()) {
            val row = currentArray.opt(index) as? JSONObject ?: throw IllegalArgumentException("current row")
            val title = row.opt("title") as? String ?: throw IllegalArgumentException("title")
            val renewable = row.opt("renewable") as? Boolean ?: throw IllegalArgumentException("renewable")
            val id = row.opt("id") as? String ?: ""
            val dueDate = row.opt("dueDate") as? String ?: ""
            current += OfficialLoanRow(
                id = id,
                title = title,
                dueDate = dueDate,
                renewable = renewable,
                renewCount = optionalCount(row, "renewCount"),
                renewLimit = optionalCount(row, "renewLimit"),
                blockedReason = optionalText(row, "blockedReason"),
            )
        }
        val history = ArrayList<OfficialHistoryRow>(historyArray.length())
        for (index in 0 until historyArray.length()) {
            val row = historyArray.opt(index) as? JSONObject ?: throw IllegalArgumentException("history row")
            val title = row.opt("title") as? String ?: throw IllegalArgumentException("history title")
            val returnedDate = row.opt("returnedDate") as? String ?: ""
            history += OfficialHistoryRow(title = title, returnedDate = returnedDate)
        }
        return LibraryReadReply.Observed(
            current = current,
            history = history,
            currentTotal = optionalCount(data, "currentTotal"),
            historyTotal = optionalCount(data, "historyTotal"),
        )
    }

    private fun mapRenewData(data: JSONObject): LibraryRenewReply {
        data.opt("blocked")?.let { blocked ->
            if (blocked !is String || blocked.isEmpty()) return LibraryRenewReply.Failed(LibraryIssue.Response)
            val issue = when (blocked) {
                "login" -> LibraryIssue.LoginRequired
                "captcha", "verify", "verification" -> LibraryIssue.VerificationRequired
                else -> null
            }
            return LibraryRenewReply.PreSubmitBlocked(blocked, issue)
        }
        if (data.has("error")) {
            val code = data.optString("error")
            return LibraryRenewReply.Failed(LibraryIssue.fromHostCode(if (code == "login") "login" else "response"))
        }
        val accepted = data.opt("accepted") as? Boolean ?: throw IllegalArgumentException("accepted")
        val message = when (val value = data.opt("message")) {
            null, JSONObject.NULL -> ""
            is String -> value
            else -> throw IllegalArgumentException("message")
        }
        val before = dueDates(data.opt("before")) ?: emptyMap()
        val after = dueDates(data.opt("after"))
        val afterIssue = if (after == null) {
            optionalText(data, "afterIssue")?.let { LibraryIssue.fromHostCode(it) }
        } else null
        return LibraryRenewReply.Observed(
            accepted = accepted,
            message = message,
            before = before,
            after = after,
            afterIssue = afterIssue,
        )
    }

    private fun optionalText(data: JSONObject, key: String): String? {
        if (!data.has(key) || data.isNull(key)) return null
        val value = data.opt(key) as? String ?: throw IllegalArgumentException(key)
        return value.takeIf { it.isNotBlank() }
    }

    private fun optionalCount(data: JSONObject, key: String): Int? {
        if (!data.has(key) || data.isNull(key)) return null
        val value = data.opt(key) as? Number ?: throw IllegalArgumentException(key)
        val number = value.toDouble()
        if (number.isNaN() || number.isInfinite() || number != Math.floor(number) ||
            number < 0 || number > Int.MAX_VALUE
        ) throw IllegalArgumentException(key)
        return number.toInt()
    }

    /** `loanId → 到期日`；缺失/null 返回 null；其他类型视为结构异常。 */
    private fun dueDates(value: Any?): Map<String, String>? {
        if (value == null || value === JSONObject.NULL) return null
        val objectValue = value as? JSONObject ?: throw IllegalArgumentException("due dates")
        val out = LinkedHashMap<String, String>()
        val keys = objectValue.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val date = objectValue.opt(key) as? String ?: throw IllegalArgumentException("due date")
            out[key] = date
        }
        return out
    }
}

/**
 * 真实 Gateway 适配器：把 [LibraryPersonalMachine] 的读取/续借动作映射到 [LibraryPersonalOfficialSession]，
 * 再把官方原始回包映射为 [LibraryReadReply]/[LibraryRenewReply]。
 *
 *  - 同一时刻只允许一个官方请求（重复 `read`/`renew` 返回 false）；每次续借使用新的
 *    [LibraryRenewAttempt] 一次性守卫并交给官方会话；
 *  - 请求 id 带 `lp-` 前缀并与机器票据对应，取消/重置时映射回会话 id；迟到/重复/未知 id 的回包直接丢弃；
 *  - 回调在适配器锁外执行，避免与状态机/宿主锁形成环；JVM 测试用假会话即可覆盖完整回填链路。
 */
internal class LibraryPersonalAdapter(
    private val session: LibraryPersonalOfficialSession,
) : LibraryPersonalGateway {
    private sealed interface Pending {
        val id: String

        data class Read(override val id: String, val callback: (LibraryReadReply) -> Unit) : Pending
        data class Renew(override val id: String, val callback: (LibraryRenewReply) -> Unit) : Pending
    }

    private var pending: Pending? = null

    @Synchronized
    override fun read(request: LibraryReadRequest, callback: (LibraryReadReply) -> Unit): Boolean {
        if (pending != null) return false
        val id = sessionId(request.requestId) ?: return false
        val item = Pending.Read(id, callback)
        pending = item
        val started = try {
            session.read(id) { raw -> complete(id, raw) }
        } catch (_: Exception) {
            false
        }
        // 同步回调已经结算：视为已接受（机器会以票据/状态为准）。
        if (pending !== item) return true
        if (started) return true
        pending = null
        return false
    }

    @Synchronized
    override fun renew(request: LibraryRenewRequest, callback: (LibraryRenewReply) -> Unit): Boolean {
        if (pending != null) return false
        val ids = request.ids
        if (ids.isEmpty() || ids.size > LIBRARY_MAX_RENEW_BATCH) return false
        if (ids.any { it.isBlank() || it.length > LIBRARY_LOAN_ID_MAX } || ids.distinct().size != ids.size) return false
        val dueDates = request.dueDates
        if (dueDates.size != ids.size || dueDates.keys != ids.toSet()) return false
        val normalized = LinkedHashMap<String, String>(ids.size)
        for (id in ids) {
            val date = dueDates[id]?.trim().orEmpty()
            if (date.isEmpty() || date.length > LIBRARY_DATE_MAX) return false
            normalized[id] = date
        }
        val id = sessionId(request.requestId) ?: return false
        val item = Pending.Renew(id, callback)
        pending = item
        val attempt = LibraryRenewAttempt()
        val started = try {
            session.renew(id, ids, normalized, attempt) { raw -> complete(id, raw) }
        } catch (_: Exception) {
            false
        }
        if (pending !== item) return true
        if (started) return true
        pending = null
        return false
    }

    @Synchronized
    override fun cancel(requestId: String) {
        val id = sessionId(requestId) ?: return
        val current = pending ?: return
        if (current.id != id) return
        pending = null
        try {
            session.cancel(id)
        } catch (_: Exception) {
            // 取消失败不改变“旧回调丢弃”的结论。
        }
    }

    /** 宿主销毁/退出时尽力取消在途官方请求并丢弃其回包。 */
    fun close() {
        val current = synchronized(this) {
            val active = pending
            pending = null
            active
        } ?: return
        try {
            session.cancel(current.id)
        } catch (_: Exception) {
            // ignore
        }
    }

    /** 官方会话回调入口；只接受当前在途请求的第一次回包，回调在锁外执行。 */
    private fun complete(id: String, raw: LibraryOfficialResult) {
        val item = synchronized(this) {
            val current = pending ?: return
            if (current.id != id) return
            pending = null
            current
        }
        when (item) {
            is Pending.Read -> {
                val reply = try {
                    LibraryPersonalReplyMapper.read(raw)
                } catch (_: Exception) {
                    LibraryReadReply.Failed(LibraryIssue.Response)
                }
                try {
                    item.callback(reply)
                } catch (_: Exception) {
                    // 状态机/UI 回调异常不能反向打断官方会话清理。
                }
            }
            is Pending.Renew -> {
                val reply = try {
                    LibraryPersonalReplyMapper.renew(raw)
                } catch (_: Exception) {
                    LibraryRenewReply.Failed(LibraryIssue.Response)
                }
                try {
                    item.callback(reply)
                } catch (_: Exception) {
                    // ignore
                }
            }
        }
    }

    private fun sessionId(requestId: String): String? {
        if (requestId.isBlank() || requestId.length > 48) return null
        if (!requestId.all { it.isLetterOrDigit() || it == '_' || it == '-' }) return null
        return "lp-$requestId"
    }
}
