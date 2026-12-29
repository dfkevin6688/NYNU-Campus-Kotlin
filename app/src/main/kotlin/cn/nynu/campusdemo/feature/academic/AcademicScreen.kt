package cn.nynu.campusdemo.feature.academic

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import cn.nynu.campusdemo.CampusServicePalette
import cn.nynu.campusdemo.feature.trajectory.TraceServiceScreen

@Composable
internal fun AcademicScreen(
    page: AcademicPage,
    progress: String,
    back: () -> Unit,
    changeRoom: (RoomFilter) -> Unit,
    owner: String,
    fitnessReadBlock: () -> FitnessResult.Failure?,
    refreshFitnessSchoolAccount: () -> Unit,
    refresh: (Boolean) -> Unit,
) {
    CampusServicePalette {
        if (page.topic == Academic.Trace) {
            TraceServiceScreen(page, progress, back, refresh = { refresh(false) })
        } else {
            key(owner) {
                AcademicServiceScreen(page, progress, back, changeRoom, refresh, owner, fitnessReadBlock,
                    refreshFitnessSchoolAccount = refreshFitnessSchoolAccount)
            }
        }
    }
}
