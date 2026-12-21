package cn.nynu.campusdemo.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「我的图书馆」状态机合成测试（读取/空态/未登录/验证/错误/选择/确认/刷新/重置）。
 * 全部使用假 Gateway 与合成官方数据；无网络、无真实账号/馆藏/馆方会话。
 */
class LibraryPersonalMachineTest {

    @Test fun initialAndLoadingAreDistinctAndBusyActionsAreRejected() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        val initial = machine.state.value
        assertEquals(LibraryPersonalStatus.Initial, initial.status)
        assertNull(initial.snapshot)
        assertFalse(initial.loading)
        assertTrue(initial.canRefresh)
        assertFalse(initial.canRenewControls)
        assertFalse(initial.canSelect)
        assertFalse(initial.showingStale)
        rejected(machine.toggleSelection("loan-1"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.NotAvailable)

        val refreshing = applied(machine.refresh())
        assertTrue(refreshing.loading)
        assertEquals(LibraryPersonalStatus.Loading, refreshing.status)
        assertFalse(refreshing.canRefresh)
        assertFalse(refreshing.canRenewControls)
        assertEquals(1, gateway.reads.size)

        rejected(machine.refresh(), LibraryPersonalRejection.Busy)
        rejected(machine.toggleSelection("loan-1"), LibraryPersonalRejection.Busy)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.Busy)
        rejected(machine.clearSelection(), LibraryPersonalRejection.Busy)
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.Busy)
        rejected(machine.confirmRenew(), LibraryPersonalRejection.Busy)
        assertEquals("busy guards must not start extra reads", 1, gateway.reads.size)

        gateway.completeRead(
            syntheticRead(
                current = listOf(syntheticLoan(id = "loan-a"), syntheticLoan(id = "loan-b", renewable = false)),
                currentTotal = 2,
                historyTotal = 0,
            )
        )
        val ready = machine.state.value
        assertFalse(ready.loading)
        assertEquals(LibraryPersonalStatus.Ready, ready.status)
        assertEquals(1L, ready.snapshot?.generation)
        assertEquals(TEST_NOW, ready.snapshot?.readAt)
        assertEquals(2, ready.current.size)
        assertEquals(LibraryAccess.Ok, ready.access)
        assertNull(ready.readError)
        assertTrue(ready.outcomes.isEmpty())
        assertTrue(ready.canRefresh)
        assertTrue(ready.canRenewControls)
        assertTrue(ready.canSelect)
        assertFalse(ready.showingStale)
    }

    @Test fun explicitEmptyOfficialListIsEmptyStateNotErrorAndKeepsHistory() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(
            gateway,
            syntheticRead(
                current = emptyList(),
                history = listOf(syntheticHistory(title = "历史一")),
                currentTotal = 0,
                historyTotal = 4,
            ),
        )
        val state = machine.state.value
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertNotNull(state.snapshot)
        assertTrue(state.current.isEmpty())
        assertEquals(1, state.history.size)
        assertEquals(4, state.snapshot?.historyTotal)
        assertTrue(state.snapshot?.historyTruncated == true)
        assertTrue(state.snapshot?.truncated == true)
        assertFalse(state.showingStale)
        assertTrue(state.canRenewControls)
        assertTrue(state.selectableIds.isEmpty())
        assertFalse(state.canRequestRenewConfirmation)
        assertTrue(applied(machine.selectAllRenewable()).selection.isEmpty())
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.NoSelection)
        rejected(machine.confirmRenew(), LibraryPersonalRejection.NoSelection)
    }

    @Test fun readFailureWithoutSnapshotIsAnErrorNotAnEmptySuccess() {
        val expected = listOf(
            LibraryIssue.Timeout,
            LibraryIssue.Network,
            LibraryIssue.Blocked,
            LibraryIssue.Response,
        )
        val messages = mutableListOf<String>()
        for (issue in expected) {
            val gateway = FakeLibraryGateway()
            val machine = testMachine(gateway)
            applied(machine.refresh())
            gateway.completeRead(LibraryReadReply.Failed(issue))
            val state = machine.state.value
            assertEquals("$issue status", LibraryPersonalStatus.Error, state.status)
            assertFalse(state.loading)
            assertNull("$issue must not fabricate a snapshot", state.snapshot)
            assertTrue("$issue must not become empty success", state.current.isEmpty())
            assertEquals(issue, state.readError?.issue)
            assertEquals(LibraryPersonalText.readFailure(issue), state.readError?.message)
            assertTrue(state.canRefresh)
            assertFalse(state.canRenewControls)
            assertFalse(state.showingStale)
            messages += state.readError?.message.orEmpty()

            // 重试：清理错误并重新进入加载；成功后才恢复 Ready。
            val retried = applied(machine.refresh())
            assertTrue(retried.loading)
            assertNull(retried.readError)
            assertEquals(LibraryPersonalStatus.Loading, retried.status)
            assertEquals(2, gateway.reads.size)
            gateway.completeRead(syntheticRead(current = emptyList(), currentTotal = 0))
            assertEquals(LibraryPersonalStatus.Ready, machine.state.value.status)
            assertNull(machine.state.value.readError)
        }
        assertEquals("each issue needs distinct user-facing copy", messages.size, messages.toSet().size)
    }

    @Test fun loginFailureGuidesOfficialLoginAndKeepsStaleSnapshot() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "loan-a", title = "旧题名"))))
        assertEquals(1L, machine.state.value.snapshot?.generation)

        applied(machine.refresh())
        gateway.completeRead(LibraryReadReply.Failed(LibraryIssue.LoginRequired))
        val stale = machine.state.value
        assertEquals(LibraryPersonalStatus.NeedsLogin, stale.status)
        assertEquals(LibraryAccess.LoginRequired, stale.access)
        assertEquals(LibraryIssue.LoginRequired, stale.readError?.issue)
        assertTrue(stale.readError?.message.orEmpty().contains("登录"))
        assertNotNull(stale.snapshot)
        assertEquals("旧题名", stale.current.single().title)
        assertTrue(stale.showingStale)
        assertFalse(stale.loading)
        assertFalse(stale.canRenewControls)
        assertFalse(stale.canSelect)
        assertTrue(stale.canRefresh)
        rejected(machine.toggleSelection("loan-a"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.NotAvailable)

        // 宿主完成官方登录后触发刷新：先清认证引导，成功后才替换快照。
        val afterLogin = applied(machine.refresh())
        assertEquals(LibraryAccess.Ok, afterLogin.access)
        assertNull(afterLogin.readError)
        assertTrue(afterLogin.loading)
        assertEquals(LibraryPersonalStatus.Ready, afterLogin.status)
        assertNotNull(afterLogin.snapshot)
        assertFalse(afterLogin.showingStale)
        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "loan-a", title = "新题名"))))
        val fresh = machine.state.value
        assertEquals(LibraryPersonalStatus.Ready, fresh.status)
        assertEquals(LibraryAccess.Ok, fresh.access)
        assertNull(fresh.readError)
        assertEquals(2L, fresh.snapshot?.generation)
        assertEquals("新题名", fresh.current.single().title)
        assertFalse(fresh.showingStale)
        assertTrue(fresh.canRenewControls)
    }

    @Test fun verificationFailureGuidesOfficialVerification() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        applied(machine.refresh())
        gateway.completeRead(LibraryReadReply.Failed(LibraryIssue.VerificationRequired))
        val state = machine.state.value
        assertEquals(LibraryPersonalStatus.NeedsVerification, state.status)
        assertEquals(LibraryAccess.VerificationRequired, state.access)
        assertEquals(LibraryIssue.VerificationRequired, state.readError?.issue)
        assertTrue(state.readError?.message.orEmpty().contains("验证"))
        assertNull(state.snapshot)
        assertFalse(state.showingStale)
        assertTrue(state.canRefresh)
        assertFalse(state.canRenewControls)

        applied(machine.refresh())
        assertEquals(LibraryAccess.Ok, machine.state.value.access)
        gateway.completeRead(syntheticRead(current = emptyList(), currentTotal = 0))
        assertEquals(LibraryPersonalStatus.Ready, machine.state.value.status)
        assertNull(machine.state.value.readError)
    }

    @Test fun malformedReadKeepsPreviousSnapshotButBlocksRenewControlsUntilRefresh() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "loan-a", title = "旧题名"))))
        applied(machine.refresh())
        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "loan-a", renewable = null))))
        val state = machine.state.value
        assertFalse(state.loading)
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertEquals(LibraryIssue.Response, state.readError?.issue)
        assertEquals(LibraryPersonalText.readFailure(LibraryIssue.Response), state.readError?.message)
        assertEquals("旧题名", state.current.single().title)
        assertEquals(1L, state.snapshot?.generation)
        assertEquals("malformed response must not increment generation", 1L, state.snapshot?.generation)
        assertTrue(state.showingStale)
        assertFalse(state.canRenewControls)
        assertFalse(state.canSelect)
        rejected(machine.toggleSelection("loan-a"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.NotAvailable)

        applied(machine.refresh())
        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "loan-a", title = "新题名"))))
        val recovered = machine.state.value
        assertNull(recovered.readError)
        assertEquals("新题名", recovered.current.single().title)
        assertEquals(2L, recovered.snapshot?.generation)
        assertTrue(recovered.canRenewControls)
    }

    @Test fun firstMalformedReadIsAnErrorWithoutSnapshot() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(title = "  "))))
        val state = machine.state.value
        assertEquals(LibraryPersonalStatus.Error, state.status)
        assertNull(state.snapshot)
        assertEquals(LibraryIssue.Response, state.readError?.issue)
        assertTrue(state.current.isEmpty())
        assertTrue(state.canRefresh)
    }

    @Test fun hostRefusedOrThrownReadBecomesRetryableError() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)

        gateway.refuseRead = true
        val refused = applied(machine.refresh())
        assertFalse(refused.loading)
        assertEquals(LibraryPersonalStatus.Error, refused.status)
        assertEquals(LibraryIssue.Response, refused.readError?.issue)
        assertNull(refused.snapshot)
        assertTrue(refused.canRefresh)
        assertTrue(gateway.reads.isEmpty())

        gateway.refuseRead = false
        gateway.throwRead = true
        val thrown = applied(machine.refresh())
        assertFalse(thrown.loading)
        assertEquals(LibraryPersonalStatus.Error, thrown.status)
        assertEquals(LibraryIssue.Response, thrown.readError?.issue)
        assertTrue(gateway.reads.isEmpty())

        applied(machine.refresh())
        assertEquals(1, gateway.reads.size)
        assertTrue(machine.state.value.loading)
        gateway.completeRead(syntheticRead(current = emptyList(), currentTotal = 0))
        assertEquals(LibraryPersonalStatus.Ready, machine.state.value.status)
    }

    @Test fun renewabilityComesFromOfficialFieldsNotLocalDateGuessing() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(
            gateway,
            syntheticRead(
                current = listOf(
                    // 已过期但官方标记可续借 → 仍可选（不按日期推断）。
                    syntheticLoan(id = "a", title = "官方可续A", dueDate = "2000-01-01", renewable = true),
                    // 远未到期但官方标记不可续借 → 不可选；展示官方原因。
                    syntheticLoan(
                        id = "b",
                        title = "官方不可续B",
                        dueDate = "2999-01-01",
                        renewable = false,
                        blockedReason = "已达续借上限",
                    ),
                    // 官方次数/上限原样展示，不本地累计。
                    syntheticLoan(
                        id = "c",
                        title = "官方可续C",
                        dueDate = "2026-12-31",
                        renewable = true,
                        renewCount = 1,
                        renewLimit = 2,
                    ),
                ),
            ),
        )
        val state = machine.state.value
        assertEquals(listOf("a", "c"), state.selectableIds)
        assertEquals(listOf("a", "c"), state.current.filter { it.renewEligible }.map { it.id })
        assertEquals("可续借", state.current[0].renewabilityLabel)
        assertEquals("不可续借：已达续借上限", state.current[1].renewabilityLabel)
        assertEquals("已续借 1 次 · 上限 2 次", state.current[2].renewCountLabel)
        assertNull(state.current[0].renewCountLabel)

        rejected(machine.toggleSelection("b"), LibraryPersonalRejection.NotSelectable)
        rejected(machine.toggleSelection("missing"), LibraryPersonalRejection.NotSelectable)
        rejected(machine.toggleSelection("  "), LibraryPersonalRejection.NotSelectable)
        assertTrue(machine.state.value.selection.isEmpty())

        applied(machine.toggleSelection("a"))
        assertEquals(listOf("a"), machine.state.value.selectedIds)
        assertTrue(machine.state.value.isSelected("a"))
        assertFalse(machine.state.value.isSelected("b"))
        assertEquals("可续借", machine.state.value.current[0].renewabilityLabel)
    }

    @Test fun multiSelectSelectAllToggleAndClearSelection() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(
            gateway,
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "a", title = "A"),
                    syntheticLoan(id = "b", title = "B"),
                    syntheticLoan(id = "c", title = "C", renewable = false),
                ),
            ),
        )
        applied(machine.toggleSelection("a"))
        assertEquals(listOf("a"), machine.state.value.selectedIds)
        applied(machine.toggleSelection("b"))
        assertEquals(listOf("a", "b"), machine.state.value.selectedIds)
        applied(machine.toggleSelection("a"))
        assertEquals(listOf("b"), machine.state.value.selectedIds)

        applied(machine.selectAllRenewable())
        assertEquals(listOf("a", "b"), machine.state.value.selectedIds)
        assertTrue(machine.state.value.allSelectableSelected)
        applied(machine.selectAllRenewable())
        assertTrue(machine.state.value.selectedIds.isEmpty())
        assertFalse(machine.state.value.allSelectableSelected)

        applied(machine.toggleSelection("a"))
        applied(machine.selectAllRenewable())
        assertEquals(listOf("a", "b"), machine.state.value.selectedIds)
        applied(machine.clearSelection())
        assertTrue(machine.state.value.selection.isEmpty())
        assertTrue(applied(machine.clearSelection()).selection.isEmpty())

        rejected(machine.toggleSelection("c"), LibraryPersonalRejection.NotSelectable)
        applied(machine.toggleSelection("a"))
        assertEquals(listOf("a"), machine.state.value.selectedIds)
    }

    @Test fun confirmationCancelAndStaleDraftAfterRefresh() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(
            gateway,
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "a", title = "A", dueDate = "2026-12-01"),
                    syntheticLoan(id = "b", title = "B", dueDate = "2026-12-05"),
                ),
            ),
        )
        applied(machine.toggleSelection("a"))
        applied(machine.toggleSelection("b"))
        val opened = applied(machine.requestRenewConfirmation())
        val draft = opened.confirmation
        assertNotNull(draft)
        assertEquals(listOf("a", "b"), draft?.items?.map { it.id })
        assertEquals(listOf("A", "B"), draft?.items?.map { it.title })
        assertEquals(listOf("2026-12-01", "2026-12-05"), draft?.items?.map { it.dueDate })
        assertEquals(1L, draft?.generation)
        assertTrue(opened.canConfirmRenew)
        assertFalse(opened.canSelect)
        assertEquals("idempotent confirmation request", opened, applied(machine.requestRenewConfirmation()))

        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.NotAvailable)
        rejected(machine.clearSelection(), LibraryPersonalRejection.NotAvailable)
        assertTrue(gateway.renews.isEmpty())

        val cancelled = applied(machine.cancelRenewConfirmation())
        assertNull(cancelled.confirmation)
        assertEquals(listOf("a", "b"), cancelled.selectedIds)
        assertTrue(cancelled.canSelect)
        assertTrue(cancelled.canRequestRenewConfirmation)
        assertEquals("cancel is idempotent", cancelled, applied(machine.cancelRenewConfirmation()))
        rejected(machine.confirmRenew(), LibraryPersonalRejection.NoSelection)
        assertTrue(gateway.renews.isEmpty())

        // 打开确认框后刷新：草稿与选择被清空；旧代次的确认不能提交。
        applied(machine.requestRenewConfirmation())
        val refreshing = applied(machine.refresh())
        assertNull(refreshing.confirmation)
        assertTrue(refreshing.selection.isEmpty())
        assertTrue(refreshing.loading)
        assertEquals(2, gateway.reads.size)
        gateway.completeRead(
            syntheticRead(
                current = listOf(
                    syntheticLoan(id = "a", title = "A2", dueDate = "2026-12-11"),
                    syntheticLoan(id = "b", title = "B", dueDate = "2026-12-05"),
                ),
            ),
        )
        val fresh = machine.state.value
        assertEquals(2L, fresh.snapshot?.generation)
        assertNull(fresh.confirmation)
        assertTrue(fresh.selection.isEmpty())
        assertTrue(fresh.canRenewControls)
        rejected(machine.confirmRenew(), LibraryPersonalRejection.NoSelection)
        assertTrue(gateway.renews.isEmpty())
    }

    @Test fun selectionAndActionsAreRejectedWhileRefreshingWithStaleSnapshot() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "a"))))
        applied(machine.toggleSelection("a"))
        val loading = applied(machine.refresh())
        assertTrue(loading.loading)
        assertEquals(LibraryPersonalStatus.Ready, loading.status)
        assertTrue(loading.selection.isEmpty())
        assertFalse(loading.canRenewControls)
        assertFalse(loading.canSelect)
        assertFalse(loading.canRefresh)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.Busy)
        rejected(machine.selectAllRenewable(), LibraryPersonalRejection.Busy)
        rejected(machine.clearSelection(), LibraryPersonalRejection.Busy)
        rejected(machine.requestRenewConfirmation(), LibraryPersonalRejection.Busy)
        rejected(machine.confirmRenew(), LibraryPersonalRejection.Busy)
        assertEquals(2, gateway.reads.size)
        assertTrue(gateway.renews.isEmpty())
        gateway.completeRead(LibraryReadReply.Failed(LibraryIssue.Timeout))
        val failed = machine.state.value
        assertFalse(failed.loading)
        assertNotNull(failed.snapshot)
        assertEquals(LibraryIssue.Timeout, failed.readError?.issue)
        assertTrue(failed.showingStale)
        assertFalse(failed.canRenewControls)
        rejected(machine.toggleSelection("a"), LibraryPersonalRejection.NotAvailable)
    }

    @Test fun resetClearsEverythingCancelsInflightReadAndDropsLateReply() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "a"))))
        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())

        // 在途读取被取消，重置后旧回包不能恢复快照。
        applied(machine.refresh())
        val oldRequest = gateway.reads.last().requestId
        machine.reset()
        assertEquals(LibraryPersonalState(), machine.state.value)
        assertTrue(gateway.cancels.contains(oldRequest))
        assertEquals(LibraryPersonalStatus.Initial, machine.state.value.status)
        assertTrue(machine.state.value.canRefresh)

        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "a"))))
        assertEquals("late read after reset must be ignored", LibraryPersonalState(), machine.state.value)

        // 重置后新读取使用新票据；旧票据的回包仍被丢弃。
        val newRequest = applied(machine.refresh()).let { gateway.reads.last().requestId }
        assertTrue(newRequest != oldRequest)
        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "late"))), index = 1)
        assertEquals("old ticket must not settle new read", LibraryPersonalStatus.Loading, machine.state.value.status)
        assertNull(machine.state.value.snapshot)
        gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "fresh"))), index = 2)
        val fresh = machine.state.value
        assertEquals(LibraryPersonalStatus.Ready, fresh.status)
        assertEquals(1L, fresh.snapshot?.generation)
        assertEquals("fresh", fresh.current.single().id)

        // 空闲重置：清理全部状态；重复重置安全。
        applied(machine.toggleSelection("fresh"))
        machine.reset()
        machine.reset()
        assertEquals(LibraryPersonalState(), machine.state.value)
    }
}
