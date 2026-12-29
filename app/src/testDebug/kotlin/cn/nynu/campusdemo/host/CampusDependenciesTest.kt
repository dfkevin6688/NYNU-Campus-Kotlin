package cn.nynu.campusdemo.host

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import cn.nynu.campusdemo.AcademicCache
import cn.nynu.campusdemo.ScheduleStore
import cn.nynu.campusdemo.Session
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.feature.academic.AcademicDataSource
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.timetable.ScheduleRepository
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.CampusViewModel
import cn.nynu.campusdemo.testing.FakeClock
import cn.nynu.campusdemo.testing.TestDispatchers
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = cn.nynu.campusdemo.CampusApplication::class)
class CampusDependenciesTest {
    private val main = StandardTestDispatcher()

    @Before fun setUpMain() = Dispatchers.setMain(main)
    @After fun tearDownMain() = Dispatchers.resetMain()

    private class FakeScheduleStore(var current: Session = Session()) : ScheduleStore {
        var restoreCalls = 0
        var commitCalls = 0
        override suspend fun restore(): Session { restoreCalls++; return current }
        override suspend fun cached(owner: String): Schedule? = null
        override suspend fun planCache(owner: String): AcademicCache? = null
        override suspend fun commit(session: Session, schedule: Schedule?) { commitCalls++; current = session }
        override suspend fun logout() { current = Session() }
        override suspend fun isWeekly(): Boolean = false
        override suspend fun setWeekly(value: Boolean) = Unit
    }

    private class FakeAcademic : AcademicDataSource {
        var loadCalls = 0
        override suspend fun load(owner: String, page: AcademicPage): AcademicPage { loadCalls++; return page }
        override suspend fun accept(owner: String, page: AcademicPage, reply: SyncReply, search: Boolean): AcademicPage = page
    }

    private class Host : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @Test fun dependencyGraph_injectsFakeStoreAndAcademicSource() = runTest {
        val dispatchers = TestDispatchers(this)
        val clock = FakeClock.at("2026-09-07T00:00:00Z")
        val store = FakeScheduleStore(Session(owner = "student01", name = "Synthetic"))
        val academic = FakeAcademic()
        val app = RuntimeEnvironment.getApplication() as Application
        val deps = AppDependencies(
            application = app,
            clock = clock,
            ioDispatcher = dispatchers.io,
            computationDispatcher = dispatchers.computation,
            scheduleStoreFactory = { store },
            academicFactory = { _, _ -> academic },
        )
        val repository = deps.scheduleRepository
        assertSame(repository, deps.scheduleRepository)
        val restored = repository.restoreFast()
        assertEquals(LoginState.SignedIn, restored.login)
        assertEquals("student01", restored.session.owner)
        assertEquals(1, store.restoreCalls)
        assertTrue(deps.hotEnvironment().headers().containsKey("X-NYNU-Package"))
    }

    @Test fun viewModelFactory_buildsCampusViewModelFromInjectedGraph() = runTest(main.scheduler) {
        val dispatchers = TestDispatchers(this)
        val store = FakeScheduleStore()
        val app = RuntimeEnvironment.getApplication() as Application
        val deps = AppDependencies(
            application = app,
            clock = FakeClock.at("2026-09-07T00:00:00Z"),
            ioDispatcher = dispatchers.io,
            computationDispatcher = dispatchers.computation,
            scheduleStoreFactory = { store },
            academicFactory = { _, _ -> FakeAcademic() },
        )
        val host = Host()
        val vm = ViewModelProvider(host, CampusViewModel.factory(deps))[CampusViewModel::class.java]
        assertNotNull(vm)
        advanceUntilIdle()
        // Main dispatcher in this test is separate from TestScope's dispatcher; drain it explicitly.
        main.scheduler.advanceUntilIdle()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        main.scheduler.advanceUntilIdle()
        // The injected store was reached through the explicit factory-created ViewModel.
        assertEquals(1, store.restoreCalls)
        assertTrue(vm.state.value.login != LoginState.ReadFailure)
        host.viewModelStore.clear()
    }

    @Test fun scheduleRepository_usesInjectedClockForFreshness() = runTest {
        val fixed = Instant.parse("2026-09-07T00:00:00Z")
        val clock = FakeClock(fixed)
        val start = LocalDate.of(2026, 9, 7)
        val schedule = Schedule(
            owner = "student01", termStart = start, synced = Instant.parse("2026-09-07T00:00:00Z"),
            covered = setOf(1), slots = listOf("08:00–08:45"),
            rows = listOf(Occurrence(1, 1, 1, 1, "Synthetic", "A101", "08:00–08:45", meta = AssessmentMeta())),
        )
        assertEquals(1, schedule.weekAt(start))
        assertTrue(!schedule.outdated(clock.instant()))
        assertEquals(1, CampusClock.week(start, start))
        assertEquals("2026-1", cn.nynu.campusdemo.core.model.termKey(start))
        val restored = ScheduleRepository(FakeScheduleStore(), Dispatchers.Unconfined, Dispatchers.Unconfined, clock::instant).restoreFast()
        assertEquals(cn.nynu.campusdemo.feature.timetable.LoginState.SignedOut, restored.login)
    }
}
