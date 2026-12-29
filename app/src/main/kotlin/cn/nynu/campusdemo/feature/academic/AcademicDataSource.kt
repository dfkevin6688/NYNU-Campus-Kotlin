package cn.nynu.campusdemo.feature.academic

import cn.nynu.campusdemo.feature.timetable.SyncReply

/** Narrow academic data boundary used by CampusViewModel; keeps the host testable without Room. */
internal interface AcademicDataSource {
    suspend fun load(owner: String, page: AcademicPage): AcademicPage
    suspend fun accept(owner: String, page: AcademicPage, reply: SyncReply, search: Boolean): AcademicPage
}
