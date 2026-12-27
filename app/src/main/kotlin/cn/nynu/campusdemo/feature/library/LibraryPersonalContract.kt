package cn.nynu.campusdemo.feature.library

/**
 * 原生页面使用的文案与纯判定逻辑（不转写旧图书馆页面的
 * 状态机与提示）。
 *
 * 判定原则（不伪造官方结果）：
 *  - 读取：官方返回的结构必须完整可核对；缺借阅列表/行损坏/续借资格缺失/重复借阅编号/总数小于实际条数
 *    一律判为数据异常，不变成“空成功”；明确空列表是合法空态。
 *  - 续借：只有官方 `reNew` 明确接受且续借后官方到期日与提交前不同（两者都非空）才记 `confirmed`；
 *    官方明确拒绝或到期日未变化记 `failed`；后读失败、缺少日期、无法核对记 `unknown`。
 *    `unknown` 不冒充成功或失败，刷新成功前该图书不可再次选择。
 */

internal object LibraryPersonalText {
    const val SERVICE_UNAVAILABLE = "图书服务暂不可用，请稍后重试。"
    const val HOST_REFUSED = "续借请求未能发出，未提交给图书馆；请稍后重试。"
    const val NOTHING_SELECTED = "请先选择要续借的图书。"
    const val TOO_MANY_SELECTED = "一次最多续借 20 本，请减少选择。"
    const val CONFIRMATION_OPEN = "请先确认或取消当前续借。"
    const val LIST_CHANGED = "借阅列表已更新，请重新选择。"
    const val BUSY = "正在处理，请稍候。"

    fun preSubmitBlocked(issue: LibraryIssue?): String = if (issue == LibraryIssue.LoginRequired) {
        "图书馆登录状态已失效，本次续借未提交。请重新登录并刷新后重新选择并确认。"
    } else if (issue == LibraryIssue.VerificationRequired) {
        "需要完成学校验证，本次续借未提交。请完成验证并刷新后重新选择并确认。"
    } else {
        "借阅列表已变化或数据不完整，本次续借未提交。请刷新后重新选择并确认。"
    }

    fun readFailure(issue: LibraryIssue): String = when (issue) {
        LibraryIssue.LoginRequired -> "图书馆登录已失效或未登录，请完成学校统一认证后刷新。"
        LibraryIssue.VerificationRequired -> "学校登录需要验证码或安全验证，请在官方页面手动完成后刷新。"
        LibraryIssue.Timeout -> "图书馆响应超时，请稍后重试。"
        LibraryIssue.Network -> "无法连接图书馆，请检查网络后重试。"
        LibraryIssue.Blocked -> "登录跳转被安全策略拦截，请稍后重试。"
        LibraryIssue.Rejected -> "图书馆未接受本次操作，请稍后重试。"
        LibraryIssue.Response -> "未能读取借阅数据，请稍后重试。"
    }

    fun renewUnknown(issue: LibraryIssue): String = when (issue) {
        LibraryIssue.LoginRequired ->
            "续借结果尚未确认：图书馆登录状态已失效。请重新登录并刷新后查看，不要重复提交。"
        LibraryIssue.VerificationRequired ->
            "续借结果尚未确认：需要完成学校验证。请完成验证并刷新后查看，不要重复提交。"
        LibraryIssue.Timeout -> "续借结果尚未确认：图书馆响应超时。请刷新后查看，不要重复提交。"
        LibraryIssue.Network -> "续借结果尚未确认：网络异常。请刷新后查看，不要重复提交。"
        LibraryIssue.Blocked -> "续借结果尚未确认：登录跳转被安全策略拦截。请刷新后查看，不要重复提交。"
        LibraryIssue.Rejected -> "续借结果尚未确认：图书馆未给出可核对的结果。请刷新后查看，不要重复提交。"
        LibraryIssue.Response -> "续借结果尚未确认：图书馆返回异常。请刷新后查看，不要重复提交。"
    }

    fun renewAfterUnavailable(issue: LibraryIssue?): String = when (issue) {
        LibraryIssue.LoginRequired ->
            "续借已提交，但后续读取需要重新登录，结果尚未确认。请重新登录并刷新后查看，不要重复提交。"
        LibraryIssue.VerificationRequired ->
            "续借已提交，但后续读取需要完成学校验证，结果尚未确认。请完成验证并刷新后查看，不要重复提交。"
        LibraryIssue.Timeout ->
            "续借已提交，但重新读取到期日超时，结果尚未确认。请刷新后查看，不要重复提交。"
        LibraryIssue.Network ->
            "续借已提交，但重新读取到期日时网络异常，结果尚未确认。请刷新后查看，不要重复提交。"
        LibraryIssue.Blocked ->
            "续借已提交，但后续读取被安全策略拦截，结果尚未确认。请刷新后查看，不要重复提交。"
        else -> "续借已提交，但未能重新读取到期日，结果尚未确认。请刷新后查看，不要重复提交。"
    }
}

internal sealed interface LibraryReadParse {
    /** 结构完整，得到新的快照（代次由状态机分配）。 */
    data class Valid(val snapshot: LibrarySnapshot) : LibraryReadParse

    /** 官方数据结构异常；不得变成空成功或部分成功。 */
    data object Malformed : LibraryReadParse
}

/** 一次续借回包的纯判定结果：逐本结果、提示与需要宿主引导的认证状态。 */
internal data class LibraryRenewJudgement(
    val outcomes: Map<String, LibraryRenewOutcome>,
    val notice: LibraryNotice,
    val access: LibraryAccess = LibraryAccess.Ok,
)

internal object LibraryPersonalContract {
    /**
     * 校验官方读取结果并生成快照。总数缺省按实际条数；总数小于实际条数、行数超限、字段缺失/超长、
     * 官方未提供续借资格、可续借却缺借阅编号或借阅编号重复都判为 [LibraryReadParse.Malformed]。
     */
    fun parseRead(reply: LibraryReadReply.Observed, generation: Long, readAt: Long): LibraryReadParse {
        if (reply.current.size > LIBRARY_MAX_LOANS || reply.history.size > LIBRARY_MAX_HISTORY) {
            return LibraryReadParse.Malformed
        }
        val loans = ArrayList<LibraryLoan>(reply.current.size)
        val ids = HashSet<String>(reply.current.size)
        for (row in reply.current) {
            val title = row.title.trim()
            if (title.isEmpty() || title.length > LIBRARY_TITLE_MAX) return LibraryReadParse.Malformed
            val id = row.id.trim()
            if (id.length > LIBRARY_LOAN_ID_MAX) return LibraryReadParse.Malformed
            val renewable = row.renewable ?: return LibraryReadParse.Malformed
            if (renewable && id.isEmpty()) return LibraryReadParse.Malformed
            if (id.isNotEmpty() && !ids.add(id)) return LibraryReadParse.Malformed
            val dueDate = row.dueDate.trim()
            if (dueDate.length > LIBRARY_DATE_MAX) return LibraryReadParse.Malformed
            val renewCount = row.renewCount
            if (renewCount != null && renewCount < 0) return LibraryReadParse.Malformed
            val renewLimit = row.renewLimit
            if (renewLimit != null && renewLimit < 0) return LibraryReadParse.Malformed
            val blockedReason = row.blockedReason?.trim()?.takeIf { it.isNotEmpty() }
            if (blockedReason != null && blockedReason.length > LIBRARY_TITLE_MAX) {
                return LibraryReadParse.Malformed
            }
            loans += LibraryLoan(
                id = id,
                title = title,
                dueDate = dueDate,
                renewable = renewable,
                renewCount = renewCount,
                renewLimit = renewLimit,
                blockedReason = blockedReason,
            )
        }
        val history = ArrayList<LibraryHistoryEntry>(reply.history.size)
        for (row in reply.history) {
            val title = row.title.trim()
            if (title.isEmpty() || title.length > LIBRARY_TITLE_MAX) return LibraryReadParse.Malformed
            val returnedDate = row.returnedDate.trim()
            if (returnedDate.length > LIBRARY_DATE_MAX) return LibraryReadParse.Malformed
            history += LibraryHistoryEntry(title = title, returnedDate = returnedDate)
        }
        val currentTotal = reply.currentTotal ?: loans.size
        if (currentTotal < 0 || currentTotal < loans.size) return LibraryReadParse.Malformed
        val historyTotal = reply.historyTotal ?: history.size
        if (historyTotal < 0 || historyTotal < history.size) return LibraryReadParse.Malformed
        return LibraryReadParse.Valid(
            LibrarySnapshot(
                generation = generation,
                current = loans,
                history = history,
                currentTotal = currentTotal,
                historyTotal = historyTotal,
                readAt = readAt,
            )
        )
    }

    /**
     * 按官方观察逐本判定续借结果。`requested` 顺序即选择顺序（已去重）。
     *
     * 输入约定：
     *  - [LibraryRenewReply.Observed.accepted] 来自官方 `reNew` 回复；为 false 时全部 `failed`（官方明确拒绝）；
     *  - `accepted == true` 且 `after == null`：全部 `unknown`，按 `afterIssue` 提示（认证类失败同时要求重新认证）；
     *  - `accepted == true` 且 `after != null`：仅当提交前、提交后到期日都非空且不相等时 `confirmed`；相等为
     *    `failed`；任一侧缺失/空/超长为 `unknown`；
     *  - [LibraryRenewReply.Failed]：全部 `unknown`（不声称成功或失败），认证类失败同时要求重新认证。
     */
    fun judgeRenew(ids: List<String>, reply: LibraryRenewReply): LibraryRenewJudgement {
        val requested = ids.distinct()
        if (requested.isEmpty()) {
            return LibraryRenewJudgement(
                outcomes = emptyMap(),
                notice = LibraryNotice("未选择要续借的图书。", LibraryNoticeTone.Info),
            )
        }
        return when (reply) {
            is LibraryRenewReply.Failed -> {
                val outcomes = requested.associateWith {
                    LibraryRenewOutcome(LibraryRenewStatus.Unknown, message = "未能核对官方续借结果")
                }
                LibraryRenewJudgement(
                    outcomes = outcomes,
                    notice = LibraryNotice(LibraryPersonalText.renewUnknown(reply.issue), LibraryNoticeTone.Warning),
                    access = accessFor(reply.issue),
                )
            }
            is LibraryRenewReply.Observed -> judgeObserved(requested, reply)
            is LibraryRenewReply.PreSubmitBlocked -> LibraryRenewJudgement(
                outcomes = emptyMap(),
                notice = LibraryNotice(LibraryPersonalText.preSubmitBlocked(reply.issue), LibraryNoticeTone.Warning),
                access = accessFor(reply.issue),
            )
        }
    }

    private fun judgeObserved(requested: List<String>, reply: LibraryRenewReply.Observed): LibraryRenewJudgement {
        if (!reply.accepted) {
            val official = cleanOfficialMessage(reply.message)
            val notice = if (official.isEmpty()) {
                "图书馆未接受本次续借，请刷新后查看最新到期日。"
            } else {
                "图书馆未接受本次续借：$official"
            }
            val outcomes = requested.associateWith {
                LibraryRenewOutcome(
                    status = LibraryRenewStatus.Failed,
                    message = official.ifEmpty { "官方未接受本次续借" },
                )
            }
            return LibraryRenewJudgement(
                outcomes = outcomes,
                notice = LibraryNotice(notice, LibraryNoticeTone.Error),
                access = LibraryAccess.Ok,
            )
        }
        val after = reply.after
        if (after == null) {
            val outcomes = requested.associateWith {
                LibraryRenewOutcome(LibraryRenewStatus.Unknown, message = "提交后未能重新读取到期日")
            }
            return LibraryRenewJudgement(
                outcomes = outcomes,
                notice = LibraryNotice(
                    LibraryPersonalText.renewAfterUnavailable(reply.afterIssue),
                    LibraryNoticeTone.Warning,
                ),
                access = accessFor(reply.afterIssue),
            )
        }
        val outcomes = LinkedHashMap<String, LibraryRenewOutcome>(requested.size)
        var confirmed = 0
        var failed = 0
        var unknown = 0
        for (id in requested) {
            val beforeDate = dueDateOrNull(reply.before[id])
            val afterDate = dueDateOrNull(after[id])
            val outcome = when {
                beforeDate == null || afterDate == null ->
                    LibraryRenewOutcome(LibraryRenewStatus.Unknown, message = "到期日未能核对")
                afterDate != beforeDate ->
                    LibraryRenewOutcome(LibraryRenewStatus.Confirmed, dueDate = afterDate)
                else ->
                    LibraryRenewOutcome(LibraryRenewStatus.Failed, message = "到期日未变化")
            }
            when (outcome.status) {
                LibraryRenewStatus.Confirmed -> confirmed++
                LibraryRenewStatus.Failed -> failed++
                LibraryRenewStatus.Unknown -> unknown++
            }
            outcomes[id] = outcome
        }
        return LibraryRenewJudgement(
            outcomes = outcomes,
            notice = summarize(confirmed, failed, unknown),
            access = LibraryAccess.Ok,
        )
    }

    private fun summarize(confirmed: Int, failed: Int, unknown: Int): LibraryNotice = when {
        unknown == 0 && failed == 0 ->
            LibraryNotice("续借成功：共 $confirmed 本，已更新到期日。", LibraryNoticeTone.Success)
        unknown == 0 && confirmed > 0 ->
            LibraryNotice(
                "部分续借成功：成功 $confirmed 本，未成功 $failed 本。请刷新后查看最新到期日。",
                LibraryNoticeTone.Warning,
            )
        unknown == 0 ->
            LibraryNotice(
                "续借未成功：$failed 本到期日未变化。请刷新后查看最新到期日。",
                LibraryNoticeTone.Error,
            )
        confirmed == 0 && failed == 0 ->
            LibraryNotice(
                "续借结果尚未确认：$unknown 本需要刷新后查看，不要重复提交。",
                LibraryNoticeTone.Warning,
            )
        confirmed == 0 ->
            LibraryNotice(
                "续借未成功或尚未确认：未成功 $failed 本，未确认 $unknown 本。请刷新后查看最新到期日；未确认的图书不要重复提交。",
                LibraryNoticeTone.Warning,
            )
        else -> {
            val failedPart = if (failed > 0) "，未成功 $failed 本" else ""
            LibraryNotice(
                "部分续借成功：成功 $confirmed 本$failedPart，未确认 $unknown 本。请刷新后查看最新到期日；未确认的图书不要重复提交。",
                LibraryNoticeTone.Warning,
            )
        }
    }

    private fun accessFor(issue: LibraryIssue?): LibraryAccess = when (issue) {
        LibraryIssue.LoginRequired -> LibraryAccess.LoginRequired
        LibraryIssue.VerificationRequired -> LibraryAccess.VerificationRequired
        else -> LibraryAccess.Ok
    }

    /** 到期日必须是官方返回的非空短字符串；空白、缺失或超长都不能用于核对。 */
    private fun dueDateOrNull(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        return trimmed.takeIf { it.isNotEmpty() && it.length <= LIBRARY_DATE_MAX }
    }

    /** 官方拒绝文案只用于提示；压缩空白并截断，避免把异常长/多行文本直接灌进界面。 */
    private fun cleanOfficialMessage(value: String?): String =
        value.orEmpty().trim().replace(Regex("\\s+"), " ").take(LIBRARY_OFFICIAL_MESSAGE_MAX)
}
