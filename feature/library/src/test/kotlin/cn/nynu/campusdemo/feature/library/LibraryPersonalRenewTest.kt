package cn.nynu.campusdemo.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 续借提交与回填的合成测试：确认/取消/成功/失败/部分失败/未确认/宿主拒绝/刷新/迟到回包/列表代次。
 * 判定只依据官方提交前后的到期日观察；不把 HTTP 或提交成功当成续借成功。
 */
class LibraryPersonalRenewTest {

    private fun ready(
        gateway: FakeLibraryGateway,
        loans: List<OfficialLoanRow>,
        vararg select: String,
    ): LibraryPersonalMachine {
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = loans))
        for (id in select) applied(machine.toggleSelection(id))
        if (select.isNotEmpty()) applied(machine.requestRenewConfirmation())
        return machine
    }

    private val loanA = syntheticLoan(id = "a", title = "图书A", dueDate = "2026-12-01")
    private val loanB = syntheticLoan(id = "b", title = "图书B", dueDate = "2026-12-05")
    private val loanC = syntheticLoan(id = "c", title = "图书C", dueDate = "2026-12-09")

    @Test fun confirmSubmitsOnlySelectedIdsOnceAndBlocksConcurrentActions() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB, loanC), "a", "c")
        assertEquals(listOf("a", "c"), machine.state.value.confirmation?.items?.map { it.id })

        val submitting = applied(machine.confirmRenew())
        val job = checkNotNull(submitting.renewing)
        assertEquals(listOf("a", "c"), job.ids)
        assertNull(submitting.confirmation)
        assertEquals(listOf("a", "c"), submitting.selectedIds)
        assertFalse(submitting.canRefresh)
        assertFalse(submitting.canRenewControls)
        assertFalse(submitting.canSelect)
        assertEquals(1, gateway.renews.size)
        assertEquals(listOf("a", "c"), gateway.renews.single().ids)
        assertEquals(job.ticket.toString(), gateway.renews.single().requestId)

        rejected(machine.refresh(), LibraryPersonalRejection.Busy)
        rejected(machine.toggleSelection("b"), LibraryPersonalRejection.Busy)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.Busy)
        rejected(machine.clearSelection(), LibraryPersonalRejection.Busy)
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.Busy)
        rejected(machine.confirmRenew(), LibraryPersonalRejection.Busy)
        rejected(machine.dismissRenewNotice(), LibraryPersonalRejection.Busy)
        assertEquals("duplicate confirmation must never submit twice", 1, gateway.renews.size)
        assertEquals(1, gateway.reads.size)

        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05", "c" to "2026-12-09"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-05", "c" to "2026-12-23"),
            )
        )
        val done = machine.state.value
        assertNull(done.renewing)
        assertTrue(done.selection.isEmpty())
        assertNull(done.confirmation)
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("a")?.status)
        assertEquals("2026-12-20", done.outcome("a")?.dueDate)
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("c")?.status)
        assertEquals("2026-12-23", done.outcome("c")?.dueDate)
        assertNull(done.outcome("b"))
        assertEquals(LibraryNoticeTone.Success, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("共 2 本"))
        assertFalse(done.canRenewControls)
        assertEquals("no automatic replay", 1, gateway.renews.size)
    }

    @Test fun confirmedOutcomesBackfillNewDueDatesAndClearOnlyAfterSuccessfulRefresh() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB), "a", "b")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            )
        )
        val done = machine.state.value
        assertEquals("2026-12-20", done.outcome("a")?.dueDate)
        assertEquals("2026-12-22", done.outcome("b")?.dueDate)
        assertEquals("2026-12-01", done.current.first { it.id == "a" }.dueDate)
        assertEquals(1L, done.snapshot?.generation)
        assertEquals(LibraryPersonalStatus.Ready, done.status)
        assertFalse(done.showingStale)
        assertTrue(done.renewNeedsRefresh)

        val refreshing = applied(machine.refresh())
        assertTrue(refreshing.loading)
        assertTrue("outcomes stay visible while refreshing", refreshing.outcomes.isNotEmpty())
        assertNull(refreshing.renewNotice)
        assertFalse(refreshing.canRenewControls)
        assertFalse(refreshing.showingStale)

        gateway.completeRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "a", title = "图书A", dueDate = "2026-12-20"),
                    syntheticLoan(id = "b", title = "图书B", dueDate = "2026-12-22"),
                ),
            )
        )
        val fresh = machine.state.value
        assertEquals(2L, fresh.snapshot?.generation)
        assertTrue(fresh.outcomes.isEmpty())
        assertTrue(fresh.selection.isEmpty())
        assertNull(fresh.renewNotice)
        assertEquals("2026-12-20", fresh.current.first { it.id == "a" }.dueDate)
        assertEquals("2026-12-22", fresh.current.first { it.id == "b" }.dueDate)
        assertTrue(fresh.canRenewControls)
        assertTrue(fresh.canSelect)
        assertFalse(fresh.renewNeedsRefresh)
    }

    @Test fun partialFailureMapsConfirmedFailedAndUnknownPerBook() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB, loanC), "a", "b", "c")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05", "c" to "2026-12-09"),
                after = mapOf(
                    "a" to "2026-12-20", // 变化 → confirmed
                    "b" to "2026-12-05", // 未变化 → failed
                    "c" to "",           // 空日期 → unknown（不能核对）
                ),
            )
        )
        val done = machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("a")?.status)
        assertEquals("2026-12-20", done.outcome("a")?.dueDate)
        assertEquals(LibraryRenewStatus.Failed, done.outcome("b")?.status)
        assertEquals("", done.outcome("b")?.dueDate)
        assertEquals(LibraryRenewStatus.Unknown, done.outcome("c")?.status)
        assertEquals("", done.outcome("c")?.dueDate)
        assertEquals(LibraryNoticeTone.Warning, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("部分续借成功"))
        assertTrue(done.renewNotice?.message.orEmpty().contains("成功 1 本"))
        assertTrue(done.renewNotice?.message.orEmpty().contains("未成功 1 本"))
        assertTrue(done.renewNotice?.message.orEmpty().contains("未确认 1 本"))
        assertTrue(done.renewNotice?.message.orEmpty().contains("不要重复提交"))
        assertNull(done.outcome("unknown-id"))
        assertFalse(done.canRenewControls)
        assertFalse(done.canSelect)
        // 部分失败后刷新成功才清理结果并允许下一批。
        applied(machine.refresh())
        gateway.completeRead(syntheticRead(current = listOf(loanA, loanB, loanC)))
        assertTrue(machine.state.value.outcomes.isEmpty())
        assertEquals(2L, machine.state.value.snapshot?.generation)
        assertTrue(machine.state.value.canRenewControls)
    }

    @Test fun officialRejectionMarksAllFailedAndNeverClaimsRenewal() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB), "a", "b")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(
                accepted = false,
                message = " 借阅已超期，请先归还 ",
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            )
        )
        val done = machine.state.value
        assertEquals(LibraryRenewStatus.Failed, done.outcome("a")?.status)
        assertEquals(LibraryRenewStatus.Failed, done.outcome("b")?.status)
        assertTrue(done.outcomes.values.all { it.dueDate.isEmpty() })
        assertEquals(LibraryAccess.Ok, done.access)
        assertEquals(LibraryNoticeTone.Error, done.renewNotice?.tone)
        assertTrue(done.renewNotice?.message.orEmpty().contains("图书馆未接受本次续借：借阅已超期，请先归还"))
        // 官方拒绝后到期日虽变也不能当成成功；刷新前不开放新续借。
        assertFalse(done.canRenewControls)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        assertTrue(gateway.renews.size == 1)
    }

    @Test fun missingAfterReadIsUnknownAndAuthIssueGuidesOfficialFlow() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01"),
                after = null,
                afterIssue = LibraryIssue.LoginRequired,
            )
        )
        val unknown = machine.state.value
        assertEquals(LibraryRenewStatus.Unknown, unknown.outcome("a")?.status)
        assertTrue(unknown.outcome("a")?.dueDate.orEmpty().isEmpty())
        assertEquals(LibraryAccess.LoginRequired, unknown.access)
        assertEquals(LibraryPersonalStatus.NeedsLogin, unknown.status)
        assertNotNull(unknown.snapshot)
        assertTrue(unknown.showingStale)
        assertEquals(LibraryNoticeTone.Warning, unknown.renewNotice?.tone)
        assertTrue(unknown.renewNotice?.message.orEmpty().contains("重新登录"))
        assertTrue(unknown.renewNotice?.message.orEmpty().contains("不要重复提交"))
        assertFalse(unknown.canRenewControls)

        // 刷新开始：清认证引导与提示，但保留未确认结果（刷新成功前不能再次选择）。
        val refreshing = applied(machine.refresh())
        assertEquals(LibraryAccess.Ok, refreshing.access)
        assertNull(refreshing.readError)
        assertNull(refreshing.renewNotice)
        assertTrue(refreshing.loading)
        assertEquals(LibraryPersonalStatus.Ready, refreshing.status)
        assertEquals(LibraryRenewStatus.Unknown, refreshing.outcome("a")?.status)
        assertFalse(refreshing.canRenewControls)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.Busy)

        // 刷新失败：保留旧快照与未确认结果；仍不可续借。
        gateway.completeRead(LibraryReadReply.Failed(LibraryIssue.Network))
        val failedRefresh = machine.state.value
        assertFalse(failedRefresh.loading)
        assertEquals(LibraryRenewStatus.Unknown, failedRefresh.outcome("a")?.status)
        assertNotNull(failedRefresh.snapshot)
        assertEquals(LibraryIssue.Network, failedRefresh.readError?.issue)
        assertTrue(failedRefresh.showingStale)
        assertFalse(failedRefresh.canRenewControls)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        assertEquals("no automatic replay while unconfirmed", 1, gateway.renews.size)

        applied(machine.refresh())
        gateway.completeRead(syntheticRead(current = listOf(loanA)))
        val fresh = machine.state.value
        assertTrue(fresh.outcomes.isEmpty())
        assertTrue(fresh.canRenewControls)
        assertTrue(fresh.canSelect)
        assertNull(fresh.renewNotice)
    }

    @Test fun missingAfterReadWithoutAuthIssueIsUnknownWithGenericRetryGuidance() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        applied(machine.confirmRenew())
        gateway.completeRenew(syntheticRenew(before = mapOf("a" to "2026-12-01"), after = null))
        val state = machine.state.value
        assertEquals(LibraryRenewStatus.Unknown, state.outcome("a")?.status)
        assertEquals(LibraryAccess.Ok, state.access)
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertEquals(LibraryNoticeTone.Warning, state.renewNotice?.tone)
        assertTrue(state.renewNotice?.message.orEmpty().contains("未能重新读取到期日"))
        assertTrue(state.renewNotice?.message.orEmpty().contains("不要重复提交"))
        assertFalse(state.canRenewControls)
    }

    @Test fun hostRenewFailureIsAlwaysUnknownAndAuthIssuesGuideOfficialFlow() {
        for (issue in listOf(
            LibraryIssue.Timeout,
            LibraryIssue.Network,
            LibraryIssue.Blocked,
            LibraryIssue.Rejected,
            LibraryIssue.Response,
        )) {
            val gateway = FakeLibraryGateway()
            val machine = ready(gateway, listOf(loanA), "a")
            applied(machine.confirmRenew())
            gateway.completeRenew(LibraryRenewReply.Failed(issue))
            val state = machine.state.value
            assertEquals("$issue", LibraryRenewStatus.Unknown, state.outcome("a")?.status)
            assertTrue(state.outcome("a")?.dueDate.orEmpty().isEmpty())
            assertEquals("$issue access", LibraryAccess.Ok, state.access)
            assertEquals("$issue status", LibraryPersonalStatus.Ready, state.status)
            assertEquals(LibraryPersonalText.renewUnknown(issue), state.renewNotice?.message)
            assertFalse("$issue must block resubmission", state.canRenewControls)
            assertTrue(state.renewNotice?.message.orEmpty().contains("不要重复提交"))
            assertTrue(gateway.renews.size == 1)
        }

        val loginGateway = FakeLibraryGateway()
        val loginMachine = ready(loginGateway, listOf(loanA), "a")
        applied(loginMachine.confirmRenew())
        loginGateway.completeRenew(LibraryRenewReply.Failed(LibraryIssue.LoginRequired))
        val login = loginMachine.state.value
        assertEquals(LibraryRenewStatus.Unknown, login.outcome("a")?.status)
        assertEquals(LibraryAccess.LoginRequired, login.access)
        assertEquals(LibraryPersonalStatus.NeedsLogin, login.status)
        assertTrue(login.renewNotice?.message.orEmpty().contains("重新登录"))

        val verifyGateway = FakeLibraryGateway()
        val verifyMachine = ready(verifyGateway, listOf(loanA), "a")
        applied(verifyMachine.confirmRenew())
        verifyGateway.completeRenew(LibraryRenewReply.Failed(LibraryIssue.VerificationRequired))
        val verify = verifyMachine.state.value
        assertEquals(LibraryRenewStatus.Unknown, verify.outcome("a")?.status)
        assertEquals(LibraryAccess.VerificationRequired, verify.access)
        assertEquals(LibraryPersonalStatus.NeedsVerification, verify.status)
        assertTrue(verify.renewNotice?.message.orEmpty().contains("验证"))
    }

    @Test fun unconfirmedOutcomeBlocksResubmissionUntilManualRefreshSucceeds() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB), "a")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-01")),
        )
        val failed = machine.state.value
        assertEquals(LibraryRenewStatus.Failed, failed.outcome("a")?.status)
        assertFalse(failed.canRenewControls)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.toggleSelection("b"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.NotAvailable)
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.NotAvailable)
        assertEquals(1, gateway.renews.size)

        applied(machine.refresh())
        assertTrue(machine.state.value.outcomes.isNotEmpty())
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.Busy)
        gateway.completeRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "a", title = "图书A", dueDate = "2026-12-01"),
                    syntheticLoan(id = "b", title = "图书B", dueDate = "2026-12-05"),
                ),
            )
        )
        val fresh = machine.state.value
        assertTrue(fresh.outcomes.isEmpty())
        assertTrue(fresh.canRenewControls)
        assertTrue(applied(machine.toggleSelection("a")).selectedIds == listOf("a"))
        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        assertEquals("manual refresh then confirm may submit again", 2, gateway.renews.size)
    }

    @Test fun refreshFailureAfterRenewKeepsOutcomesAndDisablesRenewControls() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        applied(machine.confirmRenew())
        gateway.completeRenew(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20")),
        )
        assertTrue(machine.state.value.outcomes.isNotEmpty())
        applied(machine.refresh())
        gateway.completeRead(LibraryReadReply.Failed(LibraryIssue.Timeout))
        val state = machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, state.outcome("a")?.status)
        assertEquals("2026-12-20", state.outcome("a")?.dueDate)
        assertNotNull(state.snapshot)
        assertEquals(LibraryIssue.Timeout, state.readError?.issue)
        assertTrue(state.showingStale)
        assertFalse(state.canRenewControls)
        assertFalse(state.renewNeedsRefresh)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        assertEquals(1, gateway.renews.size)
    }

    @Test fun hostRefusalOrThrowRollsBackKeepsSelectionAndAllowsRetry() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB), "a", "b")

        gateway.refuseRenew = true
        val refused = rejected(machine.confirmRenew(), LibraryPersonalRejection.HostRefused)
        assertEquals(LibraryPersonalText.HOST_REFUSED, refused.message)
        val rolled = refused.state
        assertNull(rolled.renewing)
        assertNull(rolled.confirmation)
        assertEquals(listOf("a", "b"), rolled.selectedIds)
        assertTrue(rolled.outcomes.isEmpty())
        assertEquals(LibraryNoticeTone.Warning, rolled.renewNotice?.tone)
        assertEquals(LibraryPersonalText.HOST_REFUSED, rolled.renewNotice?.message)
        assertTrue(rolled.canRenewControls)
        assertTrue(rolled.canSelect)
        assertTrue(gateway.renews.isEmpty())
        assertTrue(machine.state.value.renewing == null)

        applied(machine.requestRenewConfirmation())
        gateway.refuseRenew = false
        gateway.throwRenew = true
        val thrown = rejected(machine.confirmRenew(), LibraryPersonalRejection.HostRefused)
        assertEquals(listOf("a", "b"), thrown.state.selectedIds)
        assertNull(thrown.state.renewing)
        assertTrue(thrown.state.outcomes.isEmpty())
        assertTrue(gateway.renews.isEmpty())

        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        assertEquals(1, gateway.renews.size)
        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            )
        )
        assertEquals(LibraryRenewStatus.Confirmed, machine.state.value.outcome("a")?.status)
        assertEquals(LibraryRenewStatus.Confirmed, machine.state.value.outcome("b")?.status)
    }

    @Test fun synchronousOfficialCallbackSettlesWithoutDoubleCounting() {
        val gateway = FakeLibraryGateway()
        gateway.autoRead = syntheticRead(current = listOf(loanA))
        val machine = testMachine(gateway)
        val loaded = applied(machine.refresh())
        assertFalse("synchronous read callback must settle loading", loaded.loading)
        assertEquals(LibraryPersonalStatus.Ready, loaded.status)
        assertEquals(1L, loaded.snapshot?.generation)
        assertEquals(1, gateway.reads.size)

        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())
        gateway.autoRenew = syntheticRenew(
            before = mapOf("a" to "2026-12-01"),
            after = mapOf("a" to "2026-12-20"),
        )
        val result = applied(machine.confirmRenew())
        assertNull(result.renewing)
        assertNull(result.confirmation)
        assertEquals(LibraryRenewStatus.Confirmed, result.outcome("a")?.status)
        assertEquals("2026-12-20", result.outcome("a")?.dueDate)
        assertEquals(LibraryNoticeTone.Success, result.renewNotice?.tone)
        assertEquals(1, gateway.renews.size)
        assertFalse(result.canRenewControls)
    }

    @Test fun duplicateAndStaleRenewCallbacksAreIgnored() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        applied(machine.confirmRenew())
        val call = gateway.renews.single()
        call.callback(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20"))
        )
        val settled = machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, settled.outcome("a")?.status)
        assertEquals(LibraryNoticeTone.Success, settled.renewNotice?.tone)

        // 同一票据重复回包（即使带不同/失败内容）不能改写结果。
        call.callback(LibraryRenewReply.Failed(LibraryIssue.LoginRequired))
        call.callback(
            syntheticRenew(accepted = false, message = "late", before = mapOf("a" to "2026-12-01"))
        )
        val afterDuplicates = machine.state.value
        assertEquals(LibraryRenewStatus.Confirmed, afterDuplicates.outcome("a")?.status)
        assertEquals("2026-12-20", afterDuplicates.outcome("a")?.dueDate)
        assertEquals(LibraryAccess.Ok, afterDuplicates.access)
        assertEquals(LibraryNoticeTone.Success, afterDuplicates.renewNotice?.tone)
        assertEquals(1, gateway.renews.size)
    }

    @Test fun lateRenewAfterResetOrNewSnapshotCannotTouchState() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        val job = applied(machine.confirmRenew()).renewing
        assertNotNull(job)
        val call = gateway.renews.single()

        machine.reset()
        assertEquals(LibraryPersonalState(), machine.state.value)
        assertTrue(gateway.cancels.contains(call.requestId))
        call.callback(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20"))
        )
        assertEquals("late renew after reset must be ignored", LibraryPersonalState(), machine.state.value)

        // 重置后新快照；旧票据回包仍然无效。
        machine.load(gateway, syntheticRead(current = listOf(loanA)))
        assertEquals(1L, machine.state.value.snapshot?.generation)
        call.callback(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20"))
        )
        val fresh = machine.state.value
        assertTrue(fresh.outcomes.isEmpty())
        assertEquals(LibraryPersonalStatus.Ready, fresh.status)
        assertTrue(fresh.canRenewControls)
        assertNull(fresh.renewNotice)
        assertEquals(2, gateway.reads.size)

        // 再次提交得到新票据；旧票据回包不能结算新请求。
        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        assertEquals(2, gateway.renews.size)
        call.callback(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20"))
        )
        assertTrue(machine.state.value.outcomes.isEmpty())
        assertNotNull(machine.state.value.renewing)
        gateway.completeRenew(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-21"))
        )
        assertEquals("2026-12-21", machine.state.value.outcome("a")?.dueDate)
    }

    @Test fun dismissRenewNoticeOnlyWhenIdleAndIdempotent() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA), "a")
        applied(machine.confirmRenew())
        rejected(machine.dismissRenewNotice(), LibraryPersonalRejection.Busy)
        gateway.completeRenew(
            syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-20"))
        )
        assertNotNull(machine.state.value.renewNotice)
        val dismissed = applied(machine.dismissRenewNotice())
        assertNull(dismissed.renewNotice)
        assertEquals("dismiss is idempotent", dismissed, applied(machine.dismissRenewNotice()))
        assertTrue(machine.state.value.outcomes.isNotEmpty())
    }

    @Test fun stateDerivationGuardsStaleConfirmationGenerationAndOutcomes() {
        val snapshot = LibrarySnapshot(
            generation = 1L,
            current = listOf(
                LibraryLoan(id = "a", title = "图书A", dueDate = "2026-12-01", renewable = true),
                LibraryLoan(id = "b", title = "图书B", dueDate = "2026-12-05", renewable = true),
            ),
            history = emptyList(),
            currentTotal = 2,
            historyTotal = 0,
            readAt = TEST_NOW,
        )
        val item = LibraryRenewItem("a", "图书A", "2026-12-01")
        val stale = LibraryPersonalState(
            snapshot = snapshot,
            selection = setOf("a"),
            confirmation = LibraryConfirmation(listOf(item), generation = 0L),
        )
        assertFalse("draft from an older generation cannot be confirmed", stale.canConfirmRenew)
        assertTrue(stale.canRenewControls)
        val current = stale.copy(confirmation = LibraryConfirmation(listOf(item), generation = 1L))
        assertTrue(current.canConfirmRenew)
        assertFalse(current.canRequestRenewConfirmation)
        assertFalse(current.canSelect)
        assertFalse(current.copy(selection = emptySet()).canConfirmRenew)
        assertFalse(current.copy(selection = setOf("a", "b")).canConfirmRenew)
        assertFalse(current.copy(confirmation = LibraryConfirmation(listOf(item), generation = 1L), outcomes = mapOf("x" to LibraryRenewOutcome(LibraryRenewStatus.Unknown))).canConfirmRenew)
        assertTrue(current.copy(confirmation = null).canSelect)
        assertTrue(current.copy(confirmation = null).canRequestRenewConfirmation)
        assertFalse(current.copy(confirmation = null, selection = emptySet()).canRequestRenewConfirmation)
        val withOutcome = current.copy(
            confirmation = null,
            selection = emptySet(),
            outcomes = mapOf("a" to LibraryRenewOutcome(LibraryRenewStatus.Unknown)),
        )
        assertFalse(withOutcome.canRenewControls)
        assertFalse(withOutcome.canSelect)
        assertTrue(withOutcome.renewNeedsRefresh)
        assertEquals(listOf("b"), withOutcome.selectableIds)
        val withReadError = current.copy(
            confirmation = null,
            readError = LibraryFailure(LibraryIssue.Network, "网络"),
        )
        assertFalse(withReadError.canRenewControls)
        assertTrue(withReadError.showingStale)
        assertFalse(withReadError.renewNeedsRefresh)
    }

    @Test fun confirmPassesConfirmedDueDatesAndPreSubmitBlockIsDistinctFromUnknown() {
        val gateway = FakeLibraryGateway()
        val machine = ready(gateway, listOf(loanA, loanB), "a", "b")
        applied(machine.confirmRenew())
        val call = gateway.renews.single()
        assertEquals(listOf("a", "b"), call.ids)
        assertEquals(mapOf("a" to "2026-12-01", "b" to "2026-12-05"), call.dueDates)

        call.callback(LibraryRenewReply.PreSubmitBlocked("list", null))
        val blocked = machine.state.value
        assertNull(blocked.renewing)
        assertTrue("pre-submit block must not fabricate per-book outcomes", blocked.outcomes.isEmpty())
        assertTrue(blocked.selection.isEmpty())
        assertNull(blocked.confirmation)
        assertTrue(blocked.renewBlocked)
        assertFalse(blocked.canRenewControls)
        assertTrue(blocked.renewNeedsRefresh)
        assertEquals(LibraryNoticeTone.Warning, blocked.renewNotice?.tone)
        assertTrue(blocked.renewNotice?.message.orEmpty().contains("未提交"))
        assertTrue(blocked.renewNotice?.message.orEmpty().contains("刷新后重新选择并确认"))
        assertFalse(blocked.renewNotice?.message.orEmpty().contains("尚未确认"))
        assertEquals(LibraryAccess.Ok, blocked.access)
        assertEquals(1, gateway.renews.size)

        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        applied(machine.refresh())
        gateway.completeRead(syntheticRead(current = listOf(loanA, loanB)))
        val fresh = machine.state.value
        assertFalse(fresh.renewBlocked)
        assertTrue(fresh.canRenewControls)
        assertNull(fresh.renewNotice)

        // 登录失效同样属于“提交前未发出”，不是“结果未知”。
        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        gateway.completeRenew(LibraryRenewReply.PreSubmitBlocked("login", LibraryIssue.LoginRequired))
        val login = machine.state.value
        assertTrue(login.outcomes.isEmpty())
        assertTrue(login.renewBlocked)
        assertEquals(LibraryAccess.LoginRequired, login.access)
        assertEquals(LibraryPersonalStatus.NeedsLogin, login.status)
        assertFalse(login.canRenewControls)
        assertTrue(login.renewNotice?.message.orEmpty().contains("未提交"))
        assertTrue(login.renewNotice?.message.orEmpty().contains("重新登录"))
        assertEquals(2, gateway.renews.size)
    }
}
