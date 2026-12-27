package cn.nynu.campusdemo.feature.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 「我的图书馆」状态机：加载/刷新、选择、确认、提交中、成功/失败/部分失败、提示与重置。
 * 纯 Kotlin，不联网、不接触官方会话；官方读取与续借通过 [LibraryPersonalGateway] 交给宿主既有链路。
 *
 * ## 状态迁移与并发约束
 *  - 所有动作方法同步执行（锁内）；`state` 为 [StateFlow]，可在任意线程读取/收集。宿主回调可来自任意线程，
 *    但不得在回调内阻塞等待本模块锁。
 *  - 同一时刻至多一个读取与一个续借请求；提交中拒绝刷新/选择/再次确认；刷新中拒绝选择/续借。
 *  - 每次请求分配单调递增票据；回调必须匹配当前票据，否则（重置后、被新请求取代、重复回调）直接丢弃。
 *  - 成功读取后 `generation` 递增并清空选择/确认/续借结果/提示；失败读取保留旧快照与续借结果。
 *  - 续借回包写入逐本结果后，刷新成功前不再开放新的续借（`canRenewControls == false`）；宿主拒绝（未发出）
 *    则回滚到提交前并保留选择，允许用户稍后重试。
 *  - [reset] 清空全部状态并尽力取消在途请求；之后到达的旧回调一律忽略。
 */

/** 动作被拒绝的原因；拒绝时状态保持不变（回滚类拒绝会带上更新后的状态）。 */
internal enum class LibraryPersonalRejection {
    /** 读取或续借进行中。 */
    Busy,

    /** 当前状态不适用（需要登录/验证、最近读取失败、确认框已打开等）。 */
    NotAvailable,

    /** 指定的借阅不存在、官方标记不可续借，或已有续借结果。 */
    NotSelectable,

    /** 没有可提交的选择/确认草稿。 */
    NoSelection,

    /** 确认草稿对应的快照代次或所选图书已过期。 */
    Stale,

    /** 宿主拒绝启动官方请求（未发出）。 */
    HostRefused,
}

internal sealed interface LibraryPersonalResult {
    val state: LibraryPersonalState
    val accepted: Boolean

    data class Applied(override val state: LibraryPersonalState) : LibraryPersonalResult {
        override val accepted: Boolean get() = true
    }

    data class Rejected(
        override val state: LibraryPersonalState,
        val reason: LibraryPersonalRejection,
        val message: String? = null,
    ) : LibraryPersonalResult {
        override val accepted: Boolean get() = false
    }
}

internal class LibraryPersonalMachine(
    private val gateway: LibraryPersonalGateway,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(LibraryPersonalState())
    val state: StateFlow<LibraryPersonalState> = _state.asStateFlow()

    /** 单调递增的请求票据；重置后也不回退，保证旧回调永远无法匹配新请求。 */
    private var ticketSeq = 0L
    private var readTicket: Long? = null
    private var renewTicket: Long? = null

    // ---------------------------------------------------------------- 读取

    /**
     * 主动刷新借阅列表。提交中/刷新中拒绝（[LibraryPersonalRejection.Busy]）。
     * 开始时清空旧错误、认证引导、选择、确认框与续借提示，保留旧快照与续借结果；成功后整体替换快照并清空
     * 选择/结果/提示；失败则保留旧快照与续借结果，并按失败类型给出原生文案与认证引导。
     * 宿主拒绝启动或抛异常时按数据异常处理（不进入永久加载态）。
     */
    @Synchronized
    fun refresh(): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        val ticket = ++ticketSeq
        readTicket = ticket
        val started = current.copy(
            loading = true,
            readError = null,
            access = LibraryAccess.Ok,
            selection = emptySet(),
            confirmation = null,
            renewNotice = null,
        )
        _state.value = started
        val request = LibraryReadRequest(ticket.toString())
        val accepted = try {
            gateway.read(request) { reply -> acceptRead(ticket, reply) }
        } catch (_: Exception) {
            false
        }
        // 宿主可能同步回调（甚至同步回调后又返回 false/抛异常）：以回调是否已结算为准。
        if (readTicket != ticket) return LibraryPersonalResult.Applied(_state.value)
        if (!accepted) {
            readTicket = null
            val failed = _state.value.copy(
                loading = false,
                readError = LibraryFailure(LibraryIssue.Response, LibraryPersonalText.readFailure(LibraryIssue.Response)),
                access = LibraryAccess.Ok,
            )
            _state.value = failed
            return LibraryPersonalResult.Applied(failed)
        }
        return LibraryPersonalResult.Applied(_state.value)
    }

    @Synchronized
    private fun acceptRead(ticket: Long, reply: LibraryReadReply) {
        if (readTicket != ticket) return
        readTicket = null
        val current = _state.value
        when (reply) {
            is LibraryReadReply.Failed -> {
                val message = LibraryPersonalText.readFailure(reply.issue)
                val access = when (reply.issue) {
                    LibraryIssue.LoginRequired -> LibraryAccess.LoginRequired
                    LibraryIssue.VerificationRequired -> LibraryAccess.VerificationRequired
                    else -> LibraryAccess.Ok
                }
                _state.value = current.copy(
                    loading = false,
                    readError = LibraryFailure(reply.issue, message),
                    access = access,
                    confirmation = null,
                )
            }
            is LibraryReadReply.Observed -> {
                val readAt = readAt()
                val generation = (current.snapshot?.generation ?: 0L) + 1
                val parsed = try {
                    LibraryPersonalContract.parseRead(reply, generation, readAt)
                } catch (_: Exception) {
                    LibraryReadParse.Malformed
                }
                _state.value = when (parsed) {
                    is LibraryReadParse.Valid -> current.copy(
                        snapshot = parsed.snapshot,
                        loading = false,
                        readError = null,
                        access = LibraryAccess.Ok,
                        selection = emptySet(),
                        confirmation = null,
                        outcomes = emptyMap(),
                        renewNotice = null,
                        renewBlocked = false,
                    )
                    LibraryReadParse.Malformed -> current.copy(
                        loading = false,
                        readError = LibraryFailure(
                            LibraryIssue.Response,
                            LibraryPersonalText.readFailure(LibraryIssue.Response),
                        ),
                        access = LibraryAccess.Ok,
                        confirmation = null,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- 选择

    /**
     * 勾选/取消勾选一本官方允许续借且尚无续借结果的图书。加载/提交中 → Busy；确认框打开、需要认证或最近读取
     * 失败 → NotAvailable；图书不存在/不可续借/已有结果 → NotSelectable。
     */
    @Synchronized
    fun toggleSelection(loanId: String): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (current.confirmation != null) {
            return reject(current, LibraryPersonalRejection.NotAvailable, LibraryPersonalText.CONFIRMATION_OPEN)
        }
        if (!current.canRenewControls) {
            return reject(current, LibraryPersonalRejection.NotAvailable, "当前无法续借，请先刷新借阅记录。")
        }
        val id = loanId.trim()
        val loan = current.current.firstOrNull { it.id == id && id.isNotEmpty() }
        if (loan == null || !loan.renewEligible || current.outcomes.containsKey(id)) {
            return reject(current, LibraryPersonalRejection.NotSelectable, "这本图书当前不可续借。")
        }
        val selection = if (id in current.selection) current.selection - id else current.selection + id
        if (selection.size > LIBRARY_MAX_RENEW_BATCH) {
            return reject(current, LibraryPersonalRejection.NotAvailable, LibraryPersonalText.TOO_MANY_SELECTED)
        }
        val next = current.copy(selection = selection)
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    /** 全选可续借 / 取消全选。无单独可续借图书时幂等；加载/提交中 → Busy；确认框打开/不可操作 → NotAvailable。 */
    @Synchronized
    fun selectAllRenewable(): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (current.confirmation != null) {
            return reject(current, LibraryPersonalRejection.NotAvailable, LibraryPersonalText.CONFIRMATION_OPEN)
        }
        if (!current.canRenewControls) {
            return reject(current, LibraryPersonalRejection.NotAvailable, "当前无法续借，请先刷新借阅记录。")
        }
        val ids = current.selectableIds
        if (ids.isEmpty()) return LibraryPersonalResult.Applied(current)
        val selection = if (current.allSelectableSelected) {
            emptySet()
        } else {
            ids.take(LIBRARY_MAX_RENEW_BATCH).toSet()
        }
        val next = current.copy(selection = selection)
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    /** 清空选择；确认框打开时拒绝（先确认或取消）。幂等。 */
    @Synchronized
    fun clearSelection(): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (current.confirmation != null) {
            return reject(current, LibraryPersonalRejection.NotAvailable, LibraryPersonalText.CONFIRMATION_OPEN)
        }
        if (current.selection.isEmpty()) return LibraryPersonalResult.Applied(current)
        val next = current.copy(selection = emptySet())
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    // ---------------------------------------------------------------- 确认

    /**
     * 按当前选择生成确认草稿（含题名与提交前官方到期日）；重复调用幂等。没有选择 → NoSelection；
     * 不可续借/加载/提交中 → Busy/NotAvailable。确认草稿绑定当前快照代次。
     */
    @Synchronized
    fun requestRenewConfirmation(): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (!current.canRenewControls) {
            return reject(current, LibraryPersonalRejection.NotAvailable, "当前无法续借，请先刷新借阅记录。")
        }
        val ids = current.selectedIds
        if (ids.isEmpty()) {
            return reject(current, LibraryPersonalRejection.NoSelection, LibraryPersonalText.NOTHING_SELECTED)
        }
        if (ids.size > LIBRARY_MAX_RENEW_BATCH) {
            return reject(current, LibraryPersonalRejection.NotAvailable, LibraryPersonalText.TOO_MANY_SELECTED)
        }
        val snapshot = current.snapshot ?: return reject(current, LibraryPersonalRejection.NotAvailable, "当前无法续借，请先刷新借阅记录。")
        val byId = snapshot.current.associateBy { it.id }
        val items = ids.mapNotNull { id -> byId[id]?.let { LibraryRenewItem(it.id, it.title, it.dueDate) } }
        if (items.size != ids.size) {
            return reject(current, LibraryPersonalRejection.NotSelectable, "所选图书已变化，请重新选择。")
        }
        val draft = LibraryConfirmation(items, snapshot.generation)
        if (current.confirmation == draft) return LibraryPersonalResult.Applied(current)
        val next = current.copy(confirmation = draft)
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    /** 取消确认框；不改变选择。幂等；提交中 → Busy。 */
    @Synchronized
    fun cancelRenewConfirmation(): LibraryPersonalResult {
        val current = _state.value
        if (current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (current.confirmation == null) return LibraryPersonalResult.Applied(current)
        val next = current.copy(confirmation = null)
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    /**
     * 用户确认续借：把所选图书交给宿主官方链路一次。前置：确认草稿存在且与当前快照代次、所选完全一致；
     * 提交中/刷新中 → Busy；草稿过期 → 清空草稿并 Stale；宿主拒绝（未发出）→ 回滚并保留选择、给出提示。
     * 回包由 [acceptRenew] 处理；重复确认/重复回包/旧代次回包均被拒绝或忽略。
     */
    @Synchronized
    fun confirmRenew(): LibraryPersonalResult {
        val current = _state.value
        if (current.loading || current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        val draft = current.confirmation
            ?: return reject(current, LibraryPersonalRejection.NoSelection, LibraryPersonalText.NOTHING_SELECTED)
        val snapshot = current.snapshot
        val ids = draft.items.map { it.id }
        val selectable = current.selectableIds.toSet()
        val valid = snapshot != null && current.canRenewControls && draft.generation == snapshot.generation &&
            ids.isNotEmpty() && ids.size <= LIBRARY_MAX_RENEW_BATCH && ids == current.selectedIds &&
            ids.all { it in selectable }
        val byId = snapshot?.current?.associateBy { it.id }.orEmpty()
        val dueDates = LinkedHashMap<String, String>(ids.size)
        val datesValid = valid && ids.all { id ->
            val expected = draft.items.first { it.id == id }.dueDate
            val loan = byId[id]
            val normalized = expected.trim()
            normalized.isNotEmpty() && normalized.length <= LIBRARY_DATE_MAX &&
                loan != null && loan.dueDate == normalized &&
                dueDates.put(id, normalized) == null
        }
        if (!valid || !datesValid) {
            val cleared = current.copy(confirmation = null)
            _state.value = cleared
            return reject(cleared, LibraryPersonalRejection.Stale, LibraryPersonalText.LIST_CHANGED)
        }
        val ticket = ++ticketSeq
        renewTicket = ticket
        val job = LibraryRenewJob(ticket = ticket, ids = ids, generation = checkNotNull(snapshot).generation)
        _state.value = current.copy(confirmation = null, renewing = job, renewNotice = null)
        val request = LibraryRenewRequest(ticket.toString(), ids, dueDates)
        val accepted = try {
            gateway.renew(request) { reply -> acceptRenew(ticket, ids, reply) }
        } catch (_: Exception) {
            false
        }
        // 宿主可能同步回调（甚至同步回调后又返回 false/抛异常）：以回调是否已结算为准。
        if (renewTicket != ticket) return LibraryPersonalResult.Applied(_state.value)
        if (!accepted) {
            renewTicket = null
            val notice = LibraryNotice(LibraryPersonalText.HOST_REFUSED, LibraryNoticeTone.Warning)
            val rolled = _state.value.copy(renewing = null, confirmation = null, renewNotice = notice)
            _state.value = rolled
            return LibraryPersonalResult.Rejected(rolled, LibraryPersonalRejection.HostRefused, notice.message)
        }
        return LibraryPersonalResult.Applied(_state.value)
    }

    @Synchronized
    private fun acceptRenew(ticket: Long, ids: List<String>, reply: LibraryRenewReply) {
        if (renewTicket != ticket) return
        renewTicket = null
        val current = _state.value
        if (current.renewing?.ticket != ticket) return
        if (reply is LibraryRenewReply.PreSubmitBlocked) {
            _state.value = current.copy(
                renewing = null,
                selection = emptySet(),
                confirmation = null,
                renewBlocked = true,
                renewNotice = LibraryNotice(LibraryPersonalText.preSubmitBlocked(reply.issue), LibraryNoticeTone.Warning),
                access = when (reply.issue) {
                    LibraryIssue.LoginRequired -> LibraryAccess.LoginRequired
                    LibraryIssue.VerificationRequired -> LibraryAccess.VerificationRequired
                    else -> LibraryAccess.Ok
                },
            )
            return
        }
        val judgement = try {
            LibraryPersonalContract.judgeRenew(ids, reply)
        } catch (_: Exception) {
            LibraryRenewJudgement(
                outcomes = ids.associateWith {
                    LibraryRenewOutcome(LibraryRenewStatus.Unknown, message = "回包处理失败")
                },
                notice = LibraryNotice(
                    "续借结果尚未确认：处理回包时出错，请刷新后查看，不要重复提交。",
                    LibraryNoticeTone.Warning,
                ),
            )
        }
        // 保留此前的逐本结果（若之前已续借过其他批次）；同批结果覆盖同名项。
        val outcomes = LinkedHashMap<String, LibraryRenewOutcome>(current.outcomes.size + judgement.outcomes.size)
        outcomes.putAll(current.outcomes)
        outcomes.putAll(judgement.outcomes)
        _state.value = current.copy(
            renewing = null,
            selection = emptySet(),
            confirmation = null,
            outcomes = outcomes,
            renewNotice = judgement.notice,
            access = judgement.access,
            renewBlocked = false,
        )
    }

    // ---------------------------------------------------------------- 提示/重置

    /** 关闭续借提示；提交中 → Busy；已无提示时幂等。 */
    @Synchronized
    fun dismissRenewNotice(): LibraryPersonalResult {
        val current = _state.value
        if (current.renewing != null) {
            return reject(current, LibraryPersonalRejection.Busy, LibraryPersonalText.BUSY)
        }
        if (current.renewNotice == null) return LibraryPersonalResult.Applied(current)
        val next = current.copy(renewNotice = null)
        _state.value = next
        return LibraryPersonalResult.Applied(next)
    }

    /**
     * 宿主在退出服务/销毁页面/切换账号/退出登录时调用：清空全部状态（含快照、选择、结果、提示），递增请求票据
     * 并尽力取消在途读取/续借。之后到达的旧回调因票据不匹配被丢弃。
     */
    @Synchronized
    fun reset() {
        val read = readTicket
        val renew = renewTicket
        readTicket = null
        renewTicket = null
        _state.value = LibraryPersonalState()
        read?.let(::cancelSafely)
        renew?.let(::cancelSafely)
    }

    /** 宿主生命周期别名；与 [reset] 等价。 */
    fun close() = reset()

    private fun cancelSafely(ticket: Long) {
        try {
            gateway.cancel(ticket.toString())
        } catch (_: Exception) {
            // 取消只是尽力而为；旧回调仍会被票据守卫丢弃。
        }
    }

    private fun readAt(): Long = try {
        val value = clock()
        if (value >= 0) value else 0L
    } catch (_: Exception) {
        0L
    }

    private fun reject(
        current: LibraryPersonalState,
        reason: LibraryPersonalRejection,
        message: String? = null,
    ): LibraryPersonalResult.Rejected = LibraryPersonalResult.Rejected(current, reason, message)
}
