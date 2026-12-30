package cn.nynu.campusdemo.feature.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 并发/线程合成测试：重复刷新、重复确认、重复回包、后台线程回包、重置与迟到回包竞争。
 * 不访问网络或真实官方会话；假 Gateway 可任意顺序/线程回填。
 */
class LibraryPersonalConcurrencyTest {

    @Test fun concurrentRefreshStartsAtMostOneOfficialRead() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) {
                pool.submit<LibraryPersonalResult> {
                    start.await()
                    machine.refresh()
                }
            }
            start.countDown()
            val results = calls.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals("exactly one refresh may win", 1, results.count { it.accepted })
            assertEquals(
                "all other refreshes must be rejected as busy",
                19,
                results.count { it is LibraryPersonalResult.Rejected && it.reason == LibraryPersonalRejection.Busy },
            )
            assertEquals(1, gateway.reads.size)
            assertTrue(machine.state.value.loading)
            assertEquals(LibraryPersonalStatus.Loading, machine.state.value.status)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun concurrentConfirmStartsAtMostOneOfficialRenew() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "a"), syntheticLoan(id = "b"))))
        applied(machine.toggleSelection("a"))
        applied(machine.toggleSelection("b"))
        applied(machine.requestRenewConfirmation())

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) {
                pool.submit<LibraryPersonalResult> {
                    start.await()
                    machine.confirmRenew()
                }
            }
            start.countDown()
            val results = calls.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals("exactly one confirmation may win", 1, results.count { it.accepted })
            assertEquals(
                "all other confirmations must be rejected as busy",
                19,
                results.count { it is LibraryPersonalResult.Rejected && it.reason == LibraryPersonalRejection.Busy },
            )
            assertEquals("duplicate confirms must not submit twice", 1, gateway.renews.size)
            assertEquals(listOf("a", "b"), gateway.renews.single().ids)
            assertNotNull(machine.state.value.renewing)

            // 提交中并发刷新/选择也全部拒绝，不增加读取或续借。
            val more = List(10) { index ->
                pool.submit<LibraryPersonalResult> {
                    when (index % 3) {
                        0 -> machine.refresh()
                        1 -> machine.toggleSelection("a")
                        else -> machine.confirmRenew()
                    }
                }
            }
            more.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, gateway.reads.size)
            assertEquals(1, gateway.renews.size)
            assertEquals(
                10,
                more.count { it.get() is LibraryPersonalResult.Rejected && (it.get() as LibraryPersonalResult.Rejected).reason == LibraryPersonalRejection.Busy },
            )
        } finally {
            pool.shutdownNow()
        }

        gateway.completeRenew(
            syntheticRenew(
                before = mapOf("a" to "2026-12-01", "b" to "2026-12-05"),
                after = mapOf("a" to "2026-12-20", "b" to "2026-12-22"),
            )
        )
        val done = machine.state.value
        assertNull(done.renewing)
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("a")?.status)
        assertEquals(LibraryRenewStatus.Confirmed, done.outcome("b")?.status)
        assertEquals(1, gateway.renews.size)
    }

    @Test fun concurrentDuplicateReadCallbacksApplyOnlyOnce() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        applied(machine.refresh())
        val call = gateway.reads.single()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) { index ->
                pool.submit {
                    start.await()
                    call.callback(
                        syntheticRead(
                            current = listOf(syntheticLoan(id = "loan-$index", title = "合成-$index")),
                        )
                    )
                }
            }
            start.countDown()
            calls.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val state = machine.state.value
        assertFalse(state.loading)
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertEquals("duplicate callbacks must not increment generation twice", 1L, state.snapshot?.generation)
        assertEquals(1, state.current.size)
        assertEquals("only one read was started", 1, gateway.reads.size)
    }

    @Test fun concurrentDuplicateRenewCallbacksApplyOnlyOnce() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "a"))))
        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        val call = gateway.renews.single()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) {
                pool.submit {
                    start.await()
                    call.callback(
                        syntheticRenew(
                            before = mapOf("a" to "2026-12-01"),
                            after = mapOf("a" to "2026-12-20"),
                        )
                    )
                }
            }
            start.countDown()
            calls.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val state = machine.state.value
        assertNull(state.renewing)
        assertEquals(LibraryRenewStatus.Confirmed, state.outcome("a")?.status)
        assertEquals("2026-12-20", state.outcome("a")?.dueDate)
        assertEquals(LibraryNoticeTone.Success, state.renewNotice?.tone)
        assertEquals(1, gateway.renews.size)
    }

    @Test fun callbackFromBackgroundThreadIsAppliedAndLateResetCallbackIsDropped() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        applied(machine.refresh())
        val worker = Thread { gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "bg")))) }
        worker.start()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertEquals(LibraryPersonalStatus.Ready, machine.state.value.status)
        assertEquals("bg", machine.state.value.current.single().id)
        assertEquals(1L, machine.state.value.snapshot?.generation)

        // 另一轮：重置后后台线程才回包 → 丢弃。
        applied(machine.refresh())
        machine.reset()
        val late = Thread {
            gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "late"))), index = 1)
        }
        late.start()
        late.join(5_000)
        assertFalse(late.isAlive)
        assertEquals(LibraryPersonalState(), machine.state.value)
        assertEquals(LibraryPersonalStatus.Initial, machine.state.value.status)
    }

    @Test fun concurrentResetAndCallbackEndInCleanInitialState() {
        repeat(10) {
            val gateway = FakeLibraryGateway()
            val machine = testMachine(gateway)
            applied(machine.refresh())
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val reset = pool.submit { start.await(); machine.reset() }
                val deliver = pool.submit {
                    start.await()
                    gateway.completeRead(syntheticRead(current = listOf(syntheticLoan(id = "raced"))))
                }
                start.countDown()
                reset.get(5, TimeUnit.SECONDS)
                deliver.get(5, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
            assertEquals(
                "reset must win regardless of callback ordering",
                LibraryPersonalState(),
                machine.state.value,
            )
            assertEquals(LibraryPersonalStatus.Initial, machine.state.value.status)
        }
    }

    @Test fun oldAndNewReadCallbacksRaceButOnlyNewGenerationIsApplied() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        applied(machine.refresh())
        val oldCall = gateway.reads.single()
        machine.reset()
        applied(machine.refresh())
        val newCall = gateway.reads.last()
        assertTrue(oldCall.requestId != newCall.requestId)

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val old = pool.submit {
                start.await()
                oldCall.callback(syntheticRead(current = listOf(syntheticLoan(id = "old", title = "旧代次"))))
            }
            val fresh = pool.submit {
                start.await()
                newCall.callback(syntheticRead(current = listOf(syntheticLoan(id = "new", title = "新代次"))))
            }
            start.countDown()
            old.get(5, TimeUnit.SECONDS)
            fresh.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
        val state = machine.state.value
        assertEquals(LibraryPersonalStatus.Ready, state.status)
        assertEquals("new", state.current.single().id)
        assertEquals("新代次", state.current.single().title)
        assertEquals(1L, state.snapshot?.generation)
        assertFalse(state.loading)
    }

    @Test fun refreshStormAfterUnknownOutcomeNeverReplaysRenew() {
        val gateway = FakeLibraryGateway()
        val machine = testMachine(gateway)
        machine.load(gateway, syntheticRead(current = listOf(syntheticLoan(id = "a"))))
        applied(machine.toggleSelection("a"))
        applied(machine.requestRenewConfirmation())
        applied(machine.confirmRenew())
        gateway.completeRenew(syntheticRenew(before = mapOf("a" to "2026-12-01"), after = mapOf("a" to "2026-12-01")))
        assertEquals(LibraryRenewStatus.Failed, machine.state.value.outcome("a")?.status)
        assertFalse(machine.state.value.canRenewControls)

        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val calls = List(20) { index ->
                pool.submit<LibraryPersonalResult> {
                    start.await()
                    when (index % 4) {
                        0 -> machine.refresh()
                        1 -> machine.toggleSelection("a")
                        2 -> machine.requestRenewConfirmation()
                        else -> machine.confirmRenew()
                    }
                }
            }
            start.countDown()
            calls.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals("unknown outcome must never auto-replay", 1, gateway.renews.size)
        assertEquals("at most one refresh may start", 2, gateway.reads.size)
        assertTrue(machine.state.value.outcomes.isNotEmpty())
    }
}
