package cn.nynu.campusdemo.feature.library

import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * 「我的图书馆」JVM 合成测试支撑：假 Gateway 与合成官方数据构造器；无网络、无真实账号/凭据/馆方会话。
 */

internal class FakeLibraryGateway : LibraryPersonalGateway {
    data class ReadCall(val requestId: String, val callback: (LibraryReadReply) -> Unit)
    data class RenewCall(
        val requestId: String,
        val ids: List<String>,
        val dueDates: Map<String, String>,
        val callback: (LibraryRenewReply) -> Unit,
    )

    private val readItems = Collections.synchronizedList(mutableListOf<ReadCall>())
    private val renewItems = Collections.synchronizedList(mutableListOf<RenewCall>())
    private val cancelItems = Collections.synchronizedList(mutableListOf<String>())

    val reads: List<ReadCall> get() = synchronized(readItems) { readItems.toList() }
    val renews: List<RenewCall> get() = synchronized(renewItems) { renewItems.toList() }
    val cancels: List<String> get() = synchronized(cancelItems) { cancelItems.toList() }

    @Volatile var refuseRead = false
    @Volatile var throwRead = false
    @Volatile var refuseRenew = false
    @Volatile var throwRenew = false

    /** 设置后下一次读取/续借会在 `read`/`renew` 内同步回调一次（用后清空）。 */
    @Volatile var autoRead: LibraryReadReply? = null
    @Volatile var autoRenew: LibraryRenewReply? = null

    override fun read(request: LibraryReadRequest, callback: (LibraryReadReply) -> Unit): Boolean {
        if (throwRead) {
            throwRead = false
            throw IllegalStateException("synthetic read failure")
        }
        if (refuseRead) return false
        readItems += ReadCall(request.requestId, callback)
        val auto = autoRead
        if (auto != null) {
            autoRead = null
            callback(auto)
        }
        return true
    }

    override fun renew(request: LibraryRenewRequest, callback: (LibraryRenewReply) -> Unit): Boolean {
        if (throwRenew) {
            throwRenew = false
            throw IllegalStateException("synthetic renew failure")
        }
        if (refuseRenew) return false
        renewItems += RenewCall(request.requestId, request.ids, request.dueDates, callback)
        val auto = autoRenew
        if (auto != null) {
            autoRenew = null
            callback(auto)
        }
        return true
    }

    override fun cancel(requestId: String) {
        cancelItems += requestId
    }

    fun completeRead(reply: LibraryReadReply, index: Int = readItems.size - 1) {
        readItems[index].callback(reply)
    }

    fun completeRenew(reply: LibraryRenewReply, index: Int = renewItems.size - 1) {
        renewItems[index].callback(reply)
    }
}

internal const val TEST_NOW = 1_700_000_000_000L

internal fun syntheticLoan(
    id: String = "loan-1",
    title: String = "合成图书",
    dueDate: String = "2026-12-31",
    renewable: Boolean? = true,
    renewCount: Int? = null,
    renewLimit: Int? = null,
    blockedReason: String? = null,
): OfficialLoanRow = OfficialLoanRow(
    id = id,
    title = title,
    dueDate = dueDate,
    renewable = renewable,
    renewCount = renewCount,
    renewLimit = renewLimit,
    blockedReason = blockedReason,
)

internal fun syntheticHistory(
    title: String = "合成历史图书",
    returnedDate: String = "2026-01-02",
): OfficialHistoryRow = OfficialHistoryRow(title = title, returnedDate = returnedDate)

internal fun syntheticRead(
    current: List<OfficialLoanRow> = listOf(syntheticLoan()),
    history: List<OfficialHistoryRow> = emptyList(),
    currentTotal: Int? = null,
    historyTotal: Int? = null,
): LibraryReadReply.Observed = LibraryReadReply.Observed(
    current = current,
    history = history,
    currentTotal = currentTotal,
    historyTotal = historyTotal,
)

internal fun syntheticRenew(
    accepted: Boolean = true,
    message: String = "",
    before: Map<String, String>,
    after: Map<String, String>? = null,
    afterIssue: LibraryIssue? = null,
): LibraryRenewReply.Observed = LibraryRenewReply.Observed(
    accepted = accepted,
    message = message,
    before = before,
    after = after,
    afterIssue = afterIssue,
)

internal fun testMachine(
    gateway: FakeLibraryGateway = FakeLibraryGateway(),
    now: Long = TEST_NOW,
): LibraryPersonalMachine = LibraryPersonalMachine(gateway) { now }

internal fun applied(result: LibraryPersonalResult): LibraryPersonalState {
    assertTrue("expected Applied but got $result", result is LibraryPersonalResult.Applied)
    return result.state
}

internal fun rejected(
    result: LibraryPersonalResult,
    reason: LibraryPersonalRejection,
): LibraryPersonalResult.Rejected {
    assertTrue("expected Rejected($reason) but got $result", result is LibraryPersonalResult.Rejected)
    val rejected = result as LibraryPersonalResult.Rejected
    assertEquals(reason, rejected.reason)
    return rejected
}

/** 读取一次合成快照并返回更新后的状态（不触发任何官方登录）。 */
internal fun LibraryPersonalMachine.load(
    gateway: FakeLibraryGateway,
    reply: LibraryReadReply = syntheticRead(),
): LibraryPersonalState {
    applied(refresh())
    gateway.completeRead(reply)
    return state.value
}

/** 选择全部可续借图书并打开确认框。 */
internal fun LibraryPersonalMachine.selectAllAndPreview(): LibraryPersonalState {
    applied(selectAllRenewable())
    applied(requestRenewConfirmation())
    return state.value
}
