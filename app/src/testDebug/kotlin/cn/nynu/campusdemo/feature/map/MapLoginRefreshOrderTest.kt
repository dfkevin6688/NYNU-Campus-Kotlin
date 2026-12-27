package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MAP-003 回归：登录刷新按请求代次排序，最新请求主导；迟到的旧结果/旧读取错误不得
 * 覆盖新账号、触发取消或授权失效。分别用基础包宿主与高清宿主两种授权应用方式验证。
 */
class MapLoginRefreshOrderTest {
    private class ControlledSessionSource {
        val calls = ArrayList<CompletableDeferred<Pair<HdLocalLogin, String?>>>()
        suspend fun read(): Pair<HdLocalLogin, String?> {
            val deferred = CompletableDeferred<Pair<HdLocalLogin, String?>>()
            synchronized(calls) { calls.add(deferred) }
            return deferred.await()
        }
        fun complete(index: Int, state: HdLocalLogin, owner: String?) {
            synchronized(calls) { calls[index] }.complete(state to owner)
        }
        fun fail(index: Int) {
            synchronized(calls) { calls[index] }.completeExceptionally(IllegalStateException("synthetic read failure"))
        }
    }

    private class HostSimulation(val label: String, initialState: HdLocalLogin = HdLocalLogin.Unknown, initialOwner: String? = null) {
        var state: HdLocalLogin = initialState
        var owner: String? = initialOwner
        var cancels = 0
        var invalidations = 0
        val applied = ArrayList<String>()

        fun apply(next: HdLocalLogin, nextOwner: String?) {
            applied.add("${next.name}:${nextOwner.orEmpty()}")
            val changed = next != state || nextOwner != owner
            if (changed) {
                cancels++
                invalidations++
            }
            state = next
            owner = nextOwner
        }
    }

    private suspend fun awaitCalls(source: ControlledSessionSource, count: Int) {
        withTimeout(3_000) {
            while (true) {
                val size = synchronized(source.calls) { source.calls.size }
                if (size >= count) return@withTimeout
                delay(5)
            }
        }
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        withTimeout(3_000) {
            while (!condition()) delay(5)
        }
    }

    private suspend fun settle() = delay(60)

    private fun runScenario(
        host: HostSimulation,
        source: ControlledSessionSource,
        block: suspend (MapLoginRefreshDriver, CoroutineScope) -> Unit,
    ) = runBlocking {
        var disposed = false
        lateinit var driver: MapLoginRefreshDriver
        driver = MapLoginRefreshDriver(
            isDisposed = { disposed },
            readSession = { source.read() },
            apply = { token, state, owner ->
                if (driver.isCurrent(token)) host.apply(state, owner)
            },
        )
        block(driver, this)
    }

    private fun hosts(): List<HostSimulation> = listOf(
        HostSimulation("base"),
        HostSimulation("hd"),
    )

    @Test fun lateSignedOutResultCannotOverrideLatestSignedInForEitherHost() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                driver.refresh(scope)
                awaitCalls(source, 2)

                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { host.state == HdLocalLogin.SignedIn }
                val afterLatest = host.applied.toList()
                assertEquals(listOf("SignedIn:B"), afterLatest)

                // 第一次读取的未登录旧结果迟到返回：不得把 B 重置为未登录，也不得再取消/失效。
                source.complete(0, HdLocalLogin.SignedOut, null)
                settle()
                assertEquals(HdLocalLogin.SignedIn, host.state)
                assertEquals("B", host.owner)
                assertEquals(listOf("SignedIn:B"), host.applied)
                assertEquals(afterLatest.size, host.applied.size)
            }
        }
    }

    @Test fun lateAccountAResultCannotOverrideLatestAccountBForEitherHost() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                driver.refresh(scope)
                awaitCalls(source, 2)

                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { host.state == HdLocalLogin.SignedIn && host.owner == "B" }
                source.complete(0, HdLocalLogin.SignedIn, "A")
                settle()
                assertEquals(HdLocalLogin.SignedIn, host.state)
                assertEquals("B", host.owner)
                assertEquals(listOf("SignedIn:B"), host.applied)
            }
        }
    }

    @Test fun duplicateSameAccountRefreshAppliesOnlyLatestAndNeverCancelsTwice() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            val preSignedIn = HostSimulation(host.label, HdLocalLogin.SignedIn, "B")
            runScenario(preSignedIn, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                driver.refresh(scope)
                awaitCalls(source, 2)
                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { preSignedIn.applied.isNotEmpty() }
                source.complete(0, HdLocalLogin.SignedIn, "B")
                settle()
                assertEquals(HdLocalLogin.SignedIn, preSignedIn.state)
                assertEquals("B", preSignedIn.owner)
                assertEquals(listOf("SignedIn:B"), preSignedIn.applied)
                assertEquals(0, preSignedIn.cancels)
                assertEquals(0, preSignedIn.invalidations)
            }
        }
    }

    @Test fun inOrderSignedOutThenSignedInStillEndsOnLatestAccount() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                source.complete(0, HdLocalLogin.SignedOut, null)
                waitUntil { host.applied.isNotEmpty() }
                driver.refresh(scope)
                awaitCalls(source, 2)
                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { host.state == HdLocalLogin.SignedIn }
                assertEquals("B", host.owner)
                assertEquals(listOf("SignedOut:", "SignedIn:B"), host.applied)
            }
        }
    }

    @Test fun lateReadErrorDoesNotBecomeLogoutOrInvalidateCurrentSession() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                driver.refresh(scope)
                awaitCalls(source, 2)
                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { host.state == HdLocalLogin.SignedIn }
                source.fail(0)
                settle()
                assertEquals(HdLocalLogin.SignedIn, host.state)
                assertEquals("B", host.owner)
                assertEquals(listOf("SignedIn:B"), host.applied)
            }
        }
    }

    @Test fun disposedHostDropsDelayedSessionResult() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runBlocking {
                var disposed = false
                lateinit var driver: MapLoginRefreshDriver
                driver = MapLoginRefreshDriver({ disposed }, { source.read() }) { token, state, owner ->
                    if (driver.isCurrent(token)) host.apply(state, owner)
                }
                driver.refresh(this)
                awaitCalls(source, 1)
                disposed = true
                source.complete(0, HdLocalLogin.SignedIn, "B")
                settle()
                assertTrue(host.applied.isEmpty())
            }
        }
    }

    @Test fun syncLoginSupersedesEarlierAsyncRefresh() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                driver.syncLogin(HdLocalLogin.SignedIn, "B")
                assertEquals(HdLocalLogin.SignedIn, host.state)
                source.complete(0, HdLocalLogin.SignedOut, null)
                settle()
                assertEquals(HdLocalLogin.SignedIn, host.state)
                assertEquals("B", host.owner)
                assertEquals(listOf("SignedIn:B"), host.applied)
            }
        }
    }
    @Test fun failedSessionReadDoesNotBecomeSignedOutWhenNoNewerRequestExists() {
        for (host in hosts()) {
            val source = ControlledSessionSource()
            runScenario(host, source) { driver, scope ->
                driver.refresh(scope)
                awaitCalls(source, 1)
                source.fail(0)
                settle()
                assertEquals("read failure must not overwrite with SignedOut", HdLocalLogin.Unknown, host.state)
                assertTrue(host.applied.isEmpty())
                // 后续正常请求仍可应用最新状态。
                driver.refresh(scope)
                awaitCalls(source, 2)
                source.complete(1, HdLocalLogin.SignedIn, "B")
                waitUntil { host.state == HdLocalLogin.SignedIn }
                assertEquals("B", host.owner)
            }
        }
    }

}
