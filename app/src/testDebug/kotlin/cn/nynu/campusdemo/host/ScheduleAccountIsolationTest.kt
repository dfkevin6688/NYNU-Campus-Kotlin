package cn.nynu.campusdemo.host

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cn.nynu.campusdemo.CampusApplication
import cn.nynu.campusdemo.CampusViewModel
import cn.nynu.campusdemo.CampusWidget
import cn.nynu.campusdemo.ScheduleStore
import cn.nynu.campusdemo.accountHistory
import cn.nynu.campusdemo.Session
import cn.nynu.campusdemo.feature.academic.AcademicDataSource
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.academic.SchoolSyncGateway
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.timetable.ScheduleDecoder
import cn.nynu.campusdemo.feature.timetable.ScheduleRepository
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.testing.TestDispatchers
import cn.nynu.campusdemo.widget.widgetPayload
import java.time.Instant
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CampusApplication::class)
class ScheduleAccountIsolationTest {
    private val main = StandardTestDispatcher()

    @Before fun setUpMain() = Dispatchers.setMain(main)
    @After fun tearDownMain() = Dispatchers.resetMain()

    @Test
    fun successfulOldReplyAfterLogoutCannotRestorePageCacheOrWidget() = runTest(main.scheduler, timeout = 15.seconds) {
        val fixture = Fixture(this)
        try {
            fixture.awaitInitialAccount()
            val old = fixture.request(ACCOUNT_A)
            fixture.logout()

            old.stage("obsolete progress")
            old.done(reply(ACCOUNT_A, "Late A"))
            runCurrent()

            assertEquals(LoginState.SignedOut, fixture.vm.state.value.login)
            assertEquals("", fixture.vm.state.value.session.owner)
            assertNull(fixture.vm.state.value.schedule)
            assertNull(fixture.store.cached(ACCOUNT_A))
            assertTrue(fixture.store.commits.isEmpty())
            assertNull(fixture.widgetSnapshot())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun failedOldReplyAfterSwitchCannotOverwriteNewAccount() = runTest(main.scheduler, timeout = 15.seconds) {
        val fixture = Fixture(this)
        try {
            fixture.awaitInitialAccount()
            val old = fixture.request(ACCOUNT_A)
            fixture.logout(nextLogin = ACCOUNT_B)
            assertEquals(ACCOUNT_B, fixture.vm.loginHint)

            fixture.request(ACCOUNT_B).done(reply(ACCOUNT_B, "New B"))
            fixture.awaitPublishedLesson("New B")
            val published = fixture.vm.state.value
            val widget = fixture.widgetSnapshot()
            assertNotNull(widget)
            assertEquals("New B", fixture.widgetLesson())
            assertEquals(ACCOUNT_B, published.session.owner)
            assertEquals("New B", fixture.store.cached(ACCOUNT_B)?.rows?.single()?.name)

            old.stage("obsolete progress")
            old.done(SyncReply(ACCOUNT_A, "", null, true, "obsolete failure"))
            runCurrent()

            assertEquals(published, fixture.vm.state.value)
            assertEquals(listOf(ACCOUNT_B), fixture.store.commits)
            assertNull(fixture.store.cached(ACCOUNT_A))
            assertEquals(widget, fixture.widgetSnapshot())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun sameAccountSuccessUpdatesPageCacheAndWidget() = runTest(main.scheduler, timeout = 15.seconds) {
        val fixture = Fixture(this)
        try {
            fixture.awaitInitialAccount()
            fixture.request(ACCOUNT_A).done(reply(ACCOUNT_A, "Updated A"))
            fixture.awaitPublishedLesson("Updated A")

            assertEquals(ACCOUNT_A, fixture.vm.state.value.session.owner)
            assertEquals(listOf(ACCOUNT_A), fixture.store.commits)
            assertEquals("Updated A", fixture.store.cached(ACCOUNT_A)?.rows?.single()?.name)
            assertEquals("Updated A", fixture.widgetLesson())
        } finally {
            fixture.close()
        }
    }

    private class Fixture(private val scope: TestScope) {
        private val app = RuntimeEnvironment.getApplication() as Application
        private val host = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        private val gateway = ManualGateway()
        val store = MemoryStore()
        val vm: CampusViewModel

        init {
            // Keep the independent public assessment rules request within its cache window.
            app.getSharedPreferences("course_rules", 0).edit()
                .putLong("updated-2026-1", System.currentTimeMillis()).apply()
            CampusWidget.save(app, widgetPayload(store.schedule))
            val dispatchers = TestDispatchers(scope)
            var history = emptyList<String>()
            val factory = viewModelFactory {
                initializer {
                    CampusViewModel(
                        app,
                        ScheduleRepository(store, dispatchers.io, dispatchers.computation) { FIXED_DATE },
                        UnusedAcademic,
                        dispatchers.io,
                        dispatchers.computation,
                        persistAccountHistory = { active, remove ->
                            accountHistory(active, history, remove).also { history = it }
                        },
                    )
                }
            }
            vm = ViewModelProvider(host, factory)[CampusViewModel::class.java]
        }

        suspend fun awaitInitialAccount() {
            val initial = vm.state.first { it.login != LoginState.Restoring }
            assertEquals(LoginState.SignedIn, initial.login)
            assertEquals(ACCOUNT_A, initial.session.owner)
            assertEquals("Original A", initial.schedule?.rows?.single()?.name)
        }

        fun request(owner: String): PendingRead {
            val count = gateway.started
            vm.sync(gateway, owner, "", false)
            assertEquals(count + 1, gateway.started)
            return gateway.last
        }

        suspend fun logout(nextLogin: String = "") {
            vm.logout(gateway, nextLogin)
            val signedOut = vm.state.first { it.login == LoginState.SignedOut || it.login == LoginState.ReadFailure }
            assertEquals(signedOut.message, LoginState.SignedOut, signedOut.login)
            assertEquals(1, gateway.closed)
        }

        suspend fun awaitPublishedLesson(name: String) {
            vm.state.first { !it.busy && it.schedule?.rows?.singleOrNull()?.name == name }
            scope.runCurrent()
        }

        fun widgetSnapshot(): String? =
            app.getSharedPreferences("campus_widget", 0).getString("timetable_snapshot", null)

        fun widgetLesson(): String =
            JSONObject(checkNotNull(widgetSnapshot())).getJSONArray("lessons").getJSONObject(0).getString("name")

        fun close() = host.viewModelStore.clear()
    }

    private class MemoryStore : ScheduleStore {
        private var session = Session(owner = ACCOUNT_A, name = "Synthetic")
        var schedule: Schedule? = ScheduleDecoder.decode(scheduleData(ACCOUNT_A, "Original A"), ACCOUNT_A, FIXED_DATE)
            private set
        val commits = mutableListOf<String>()

        override suspend fun restore() = session
        override suspend fun cached(owner: String) = schedule?.takeIf { it.owner == owner }
        override suspend fun commit(session: Session, schedule: Schedule?) {
            commits += session.owner
            this.session = session
            if (schedule != null) this.schedule = schedule
        }
        override suspend fun logout() {
            session = Session()
            schedule = null
        }
        override suspend fun isWeekly() = false
        override suspend fun setWeekly(value: Boolean) = Unit
    }

    private data class PendingRead(val stage: (String) -> Unit, val done: (SyncReply) -> Unit)

    private class ManualGateway : SchoolSyncGateway {
        var started = 0
            private set
        var closed = 0
            private set
        lateinit var last: PendingRead
            private set

        override fun sync(owner: String, secret: String, remember: Boolean, kind: String, query: String,
                          stage: (String) -> Unit, done: (SyncReply) -> Unit) {
            assertEquals("account", kind)
            started++
            last = PendingRead(stage, done)
        }

        override fun close() { closed++ }
    }

    private object UnusedAcademic : AcademicDataSource {
        override suspend fun load(owner: String, page: AcademicPage): AcademicPage = error("Unexpected academic page")
        override suspend fun accept(owner: String, page: AcademicPage, reply: SyncReply, search: Boolean): AcademicPage =
            error("Unexpected academic page")
    }

    companion object {
        private const val ACCOUNT_A = "student-a"
        private const val ACCOUNT_B = "student-b"
        private val FIXED_DATE = Instant.parse("2026-09-10T02:00:00Z")

        private fun reply(owner: String, name: String) = SyncReply(owner, "Synthetic", scheduleData(owner, name), false, "")

        private fun scheduleData(owner: String, name: String): JSONObject =
            JSONObject().put("source", "nynu-kingosoft").put("version", 2)
                .put("schoolAccount", owner).put("week", 1).put("startOfTerm", "2026-09-07")
                .put("term", "2026-1").put("importDate", FIXED_DATE.toString())
                .put("slots", JSONArray(listOf("08:00–08:45")))
                .put("covered", JSONArray(listOf(1)))
                .put("courses", JSONArray().put(JSONObject().put("day", 1).put("start", 1)
                    .put("length", 1).put("room", "").put("name", name).put("weeks", JSONArray(listOf(1)))))
    }
}
