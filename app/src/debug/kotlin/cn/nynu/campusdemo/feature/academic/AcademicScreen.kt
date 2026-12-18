package cn.nynu.campusdemo

import androidx.compose.runtime.Composable

@Composable
internal fun AcademicScreen(
    page: AcademicPage,
    progress: String,
    back: () -> Unit,
    changeRoom: (RoomFilter) -> Unit,
    refresh: (Boolean) -> Unit,
) {
    CampusServicePalette {
        if (page.topic == Academic.Trace) {
            TraceServiceScreen(page, progress, back, refresh = { refresh(false) })
        } else {
            AcademicServiceScreen(page, progress, back, changeRoom, refresh)
        }
    }
}
