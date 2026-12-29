package cn.nynu.campusdemo.testing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/**
 * Shared dispatcher set backed by one TestScope scheduler. All repositories/controllers under test
 * run on the same virtual clock; `runCurrent()`/`advanceUntilIdle()` drive them deterministically.
 * Long-lived production code must never retain these dispatchers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatchers(scope: TestScope) {
    val io: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler)
    val computation: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler)
    val widgets: CoroutineDispatcher = io.limitedParallelism(1)
}
