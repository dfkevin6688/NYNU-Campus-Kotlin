package cn.nynu.campusdemo.host

import android.app.Application
import android.content.Context
import java.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import cn.nynu.campusdemo.CampusApplication
import cn.nynu.campusdemo.R
import cn.nynu.campusdemo.RoomStore
import cn.nynu.campusdemo.ScheduleStore
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.feature.academic.AcademicDataSource
import cn.nynu.campusdemo.feature.academic.AcademicRepository
import cn.nynu.campusdemo.feature.hot.HotEnvironment
import cn.nynu.campusdemo.feature.timetable.ScheduleRepository

/**
 * Explicit application-scoped dependency graph (manual constructor injection).
 *
 * Lifecycle: one instance per Application process, held lazily by CampusApplication. It only keeps
 * application-scoped stateless helpers/repositories; it never holds an Activity, View, WebView or
 * page CoroutineScope. Feature/view dependencies are created per screen and disposed with it.
 * Tests construct this class directly with fake stores/data sources/test dispatchers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AppDependencies(
    val application: Application,
    val clock: Clock = Clock.system(campusZone),
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    scheduleStoreFactory: (Application) -> ScheduleStore = { RoomStore(it) },
    academicFactory: (Application, CoroutineDispatcher) -> AcademicDataSource = { app, io ->
        AcademicRepository(app, io)
    },
) {
    val scheduleRepository: ScheduleRepository by lazy {
        ScheduleRepository(
            store = scheduleStoreFactory(application),
            io = ioDispatcher,
            computation = computationDispatcher,
            clock = clock::instant,
        )
    }

    val academicDataSource: AcademicDataSource by lazy {
        academicFactory(application, ioDispatcher)
    }

    /** Widget/update writes stay serial even when other IO work runs in parallel. */
    val widgetsDispatcher: CoroutineDispatcher by lazy { ioDispatcher.limitedParallelism(1) }

    /**
     * Only the self-hosted public service origin and identity headers cross into the hot feature.
     * School cookies/credentials never enter this environment; a missing origin yields an empty string.
     */
    fun hotEnvironment(): HotEnvironment = HotEnvironment(
        origin = application.getString(R.string.campus_service_origin),
        headers = { ClientHeaders.headers(application, mapOf("Accept" to "application/json")) },
    )
}

/** Process graph accessor for Activities/Composables; the manifest always installs CampusApplication. */
internal val Context.appDependencies: AppDependencies
    get() = (applicationContext as CampusApplication).dependencies

