package cn.nynu.campusdemo.feature.library

/**
 * 「我的图书馆」原生状态模型（纯 Kotlin，无 Android / Compose / org.json 依赖，不联网、不保存凭据）。
 *
 * 只表达自有页面的事实与状态：
 *  - 借阅快照：官方会话读回的当前在借、借阅历史、总数与同步时间；每本的 `renewable` / `renewCount` /
 *    `renewLimit` / 不可续借原因只来自官方返回，本模块不按到期日、历史结果或重试次数推断；
 *  - 逐本续借结果：`confirmed` 只在官方提交后重新读到的到期日发生变化时成立；`failed` 表示官方明确拒绝
 *    或到期日未变化；`unknown` 表示无法核对（后读失败、缺少日期等）。未知不自动重放，必须先成功刷新；
 *  - 选择、确认、提交中、提示与错误；未登录/需要验证通过 [LibraryAccess] 引导宿主走官方登录/验证。
 *
 * 官方 CAS/SSO、验证码/风控验证、馆方会话、Cookie、页面内请求与续借写请求的交付全部留在宿主
 * （现有 `LibrarySync` / `LibraryLoanReadLoop` / `LibraryLoginActivity`）；本模块不新增上游请求、接口或权限。
 */

internal const val LIBRARY_TITLE_MAX = 240
internal const val LIBRARY_LOAN_ID_MAX = 128
internal const val LIBRARY_DATE_MAX = 240
internal const val LIBRARY_OFFICIAL_MESSAGE_MAX = 200

/** 官方列表每次最多返回 20 条（沿用现有 `LibraryLoanContract` 与页面 `rows=20` 的边界）。 */
internal const val LIBRARY_MAX_LOANS = 20
internal const val LIBRARY_MAX_HISTORY = 20

/** 一次续借请求最多 20 本。 */
internal const val LIBRARY_MAX_RENEW_BATCH = 20

/** 官方借阅列表中的一条在借记录；字段只保留界面需要的部分。 */
internal data class LibraryLoan(
    val id: String,
    val title: String,
    val dueDate: String,
    /** 官方是否允许续借；缺失时整次读取按数据异常处理，绝不本地猜。 */
    val renewable: Boolean,
    /** 官方返回的已续借次数；未返回则为 null（界面不显示、不本地累计）。 */
    val renewCount: Int? = null,
    /** 官方返回的续借上限；未返回则为 null。 */
    val renewLimit: Int? = null,
    /** 官方返回的不可续借原因；未返回则为 null。 */
    val blockedReason: String? = null,
) {
    /** 只有官方标记可续借且有借阅编号的图书才进入续借选择。 */
    val renewEligible: Boolean get() = renewable && id.isNotEmpty()

    /** 逐本续借资格文案；只陈述官方返回的事实。 */
    val renewabilityLabel: String
        get() = when {
            renewEligible -> "可续借"
            blockedReason != null -> "不可续借：$blockedReason"
            else -> "不可续借"
        }

    /** 官方返回的续借次数/上限文案；两者都未返回时为 null（不显示、不推算）。 */
    val renewCountLabel: String?
        get() = when {
            renewCount != null && renewLimit != null -> "已续借 $renewCount 次 · 上限 $renewLimit 次"
            renewCount != null -> "已续借 $renewCount 次"
            renewLimit != null -> "续借上限 $renewLimit 次"
            else -> null
        }
}

/** 借阅历史中的一条记录；只保留题名与归还日期。 */
internal data class LibraryHistoryEntry(
    val title: String,
    val returnedDate: String,
)

/** 一次成功读取得到的不可变快照；[generation] 每次成功读取递增，用于拒绝过期的确认/回包。 */
internal data class LibrarySnapshot(
    val generation: Long,
    val current: List<LibraryLoan>,
    val history: List<LibraryHistoryEntry>,
    val currentTotal: Int,
    val historyTotal: Int,
    val readAt: Long,
) {
    val currentTruncated: Boolean get() = currentTotal > current.size
    val historyTruncated: Boolean get() = historyTotal > history.size
    val truncated: Boolean get() = currentTruncated || historyTruncated
}

/** 官方读取与续借失败的归类。 */
internal enum class LibraryIssue {
    /** 未登录或馆方会话已失效（官方自动登录失败也归入此类），应引导官方登录。 */
    LoginRequired,

    /** 官方登录要求验证码/人工验证，应引导宿主打开既有官方验证入口。 */
    VerificationRequired,

    Timeout,
    Network,
    Blocked,

    /** 官方明确拒绝本次续借（`reNew` 回复 success=false）。 */
    Rejected,

    /** 响应无法解析/数据异常；不得当成空成功。 */
    Response,
    ;

    companion object {
        /** 映射官方会话错误代码，未知代码按数据异常处理。 */
        fun fromHostCode(code: String?): LibraryIssue = when (code?.trim()?.lowercase()) {
            "login" -> LoginRequired
            "captcha", "verify", "verification" -> VerificationRequired
            "timeout" -> Timeout
            "network" -> Network
            "blocked" -> Blocked
            "renew", "rejected" -> Rejected
            else -> Response
        }
    }
}

/** 需要宿主引导的官方认证状态；[Ok] 表示当前无需重新认证。 */
internal enum class LibraryAccess { Ok, LoginRequired, VerificationRequired }

/** 续借结果；绝不把提交成功或 HTTP 成功当成续借成功。 */
internal enum class LibraryRenewStatus {
    /** 官方提交后重新读到的到期日与提交前不同，且新日期非空。 */
    Confirmed,

    /** 官方明确拒绝，或官方接受后到期日未变化。 */
    Failed,

    /** 无法核对（后读失败、缺少到期日等）；不得自动重放续借，刷新前不得再次提交。 */
    Unknown,
}

/** 逐本续借结果；[dueDate] 只在 [LibraryRenewStatus.Confirmed] 时给出官方新到期日。 */
internal data class LibraryRenewOutcome(
    val status: LibraryRenewStatus,
    val dueDate: String = "",
    /** 仅用于排查/提示的简短说明；不替代状态，也不作为成功依据。 */
    val message: String = "",
) {
    val confirmed: Boolean get() = status == LibraryRenewStatus.Confirmed
}

/** 确认框里的一本图书：展示官方题名与提交前到期日。 */
internal data class LibraryRenewItem(
    val id: String,
    val title: String,
    val dueDate: String,
)

/** 待用户确认的续借草稿；[generation] 必须与当前快照一致才允许提交。 */
internal data class LibraryConfirmation(
    val items: List<LibraryRenewItem>,
    val generation: Long,
)

/** 已交给宿主的续借请求（提交中）；同一时刻至多一个。 */
internal data class LibraryRenewJob(
    val ticket: Long,
    val ids: List<String>,
    val generation: Long,
)

internal enum class LibraryNoticeTone { Success, Warning, Error, Info }

/** 非阻塞提示（续借汇总、未知结果提醒、宿主拒绝等）。 */
internal data class LibraryNotice(
    val message: String,
    val tone: LibraryNoticeTone = LibraryNoticeTone.Info,
)

/** 最近一次读取失败的归类与原生文案；快照可能仍然保留（显示上次同步的记录）。 */
internal data class LibraryFailure(
    val issue: LibraryIssue,
    val message: String,
)

/** 页面主状态；由 [LibraryPersonalState] 的字段推导，避免非法组合。 */
internal enum class LibraryPersonalStatus {
    /** 尚未发起第一次读取。 */
    Initial,

    /** 首次读取中（无快照可显示）。 */
    Loading,

    /** 有可用快照（可能同时在刷新，或保留上次同步记录）。 */
    Ready,

    /** 需要官方登录：未登录或会话失效。 */
    NeedsLogin,

    /** 需要完成学校验证码/安全验证。 */
    NeedsVerification,

    /** 首次读取失败且无旧快照可显示。 */
    Error,
}

/**
 * 「我的图书馆」页面的完整不可变状态。
 *
 * 关键不变量：
 *  - `snapshot` 只被成功的官方读取替换；失败、取消、重置不会生成空成功；
 *  - `outcomes` 只在续借回包（或宿主拒绝）时写入，成功读取后才清空；
 *  - `selection` 只包含当前快照中官方允许续借且尚无续借结果的借阅编号；
 *  - `confirmation.generation` 必须等于 `snapshot.generation` 才能提交；
 *  - `renewing != null` 时禁止刷新、选择和再次提交；
 *  - `access != Ok` 或 `readError != null` 时禁止续借操作，直到刷新成功或宿主重新认证。
 */
internal data class LibraryPersonalState(
    val snapshot: LibrarySnapshot? = null,
    val loading: Boolean = false,
    val readError: LibraryFailure? = null,
    val access: LibraryAccess = LibraryAccess.Ok,
    val selection: Set<String> = emptySet(),
    val confirmation: LibraryConfirmation? = null,
    val renewing: LibraryRenewJob? = null,
    val outcomes: Map<String, LibraryRenewOutcome> = emptyMap(),
    val renewNotice: LibraryNotice? = null,
    /** 最近一次续借在提交前被阻止（未发出写请求）；刷新成功前不开放新的续借。 */
    val renewBlocked: Boolean = false,
) {
    val status: LibraryPersonalStatus
        get() = when {
            access == LibraryAccess.LoginRequired -> LibraryPersonalStatus.NeedsLogin
            access == LibraryAccess.VerificationRequired -> LibraryPersonalStatus.NeedsVerification
            snapshot == null && loading -> LibraryPersonalStatus.Loading
            snapshot == null && readError != null -> LibraryPersonalStatus.Error
            snapshot == null -> LibraryPersonalStatus.Initial
            else -> LibraryPersonalStatus.Ready
        }

    val busy: Boolean get() = loading || renewing != null

    /** 当前是否可发起刷新（提交中或刷新中拒绝）。 */
    val canRefresh: Boolean get() = !loading && renewing == null

    /**
     * 是否允许任何续借操作：最近一次读取成功、无须重新认证、没有请求在进行，且上一批续借回包已有结果。
     *
     * 任一续借回包（成功、失败或未确认）都会写入 `outcomes`，刷新成功前不再开放新的续借选择，
     * 避免基于续借前的旧列表再次提交；未知结果必须先刷新核对，不自动重放。
     */
    val canRenewControls: Boolean
        get() = !loading && renewing == null && access == LibraryAccess.Ok &&
            readError == null && snapshot != null && outcomes.isEmpty() && !renewBlocked

    /** 是否允许勾选/取消勾选；确认框打开时列表不可操作。 */
    val canSelect: Boolean get() = canRenewControls && confirmation == null

    /** 是否正在显示上次同步的记录（刷新失败或需要重新认证）。 */
    val showingStale: Boolean
        get() = snapshot != null && (readError != null || access != LibraryAccess.Ok)

    /** 上一批续借已有逐本结果或提交前被阻止，刷新成功前不开放新的续借。 */
    val renewNeedsRefresh: Boolean
        get() = (outcomes.isNotEmpty() || renewBlocked) && access == LibraryAccess.Ok && readError == null

    val current: List<LibraryLoan> get() = snapshot?.current.orEmpty()
    val history: List<LibraryHistoryEntry> get() = snapshot?.history.orEmpty()

    /** 当前快照中可续借的借阅编号（按列表顺序）；已记录结果的不再可续借。 */
    val selectableIds: List<String>
        get() = if (snapshot == null) emptyList() else snapshot.current
            .filter { it.renewEligible && !outcomes.containsKey(it.id) }
            .map { it.id }

    /** 已选中的可续借编号（按列表顺序，忽略任何过期选择）。 */
    val selectedIds: List<String> get() = selectableIds.filter { it in selection }

    val allSelectableSelected: Boolean
        get() = selectableIds.isNotEmpty() && selectableIds.all { it in selection }

    /** 是否可打开续借确认框。 */
    val canRequestRenewConfirmation: Boolean
        get() = canRenewControls && confirmation == null && selectedIds.isNotEmpty()

    /** 当前确认框是否可提交（代次与快照一致且所选仍全部可续借）。 */
    val canConfirmRenew: Boolean
        get() {
            val draft = confirmation ?: return false
            val snap = snapshot ?: return false
            if (!canRenewControls || draft.generation != snap.generation) return false
            val selectable = selectableIds.toSet()
            return draft.items.isNotEmpty() && draft.items.size <= LIBRARY_MAX_RENEW_BATCH &&
                draft.items.all { it.id in selectable } && draft.items.map { it.id } == selectedIds
        }

    val truncated: Boolean get() = snapshot?.truncated == true

    fun outcome(id: String): LibraryRenewOutcome? = outcomes[id]

    fun isSelected(id: String): Boolean = id.isNotEmpty() && id in selection

    fun isSelectable(loan: LibraryLoan): Boolean =
        canSelect && loan.renewEligible && !outcomes.containsKey(loan.id)
}
