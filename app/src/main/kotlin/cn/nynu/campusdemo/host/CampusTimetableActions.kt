package cn.nynu.campusdemo.host

import android.app.Application
import android.content.Context
import cn.nynu.campusdemo.feature.timetable.TimetableActions
import cn.nynu.campusdemo.feature.learning.cachedAssessmentRules
import cn.nynu.campusdemo.feature.learning.postCorrection
import cn.nynu.campusdemo.feature.map.mappableRoomTarget
import cn.nynu.campusdemo.feature.map.openCampusMap

internal fun campusTimetableActions(context: Context): TimetableActions {
    val app = context.applicationContext as Application
    return TimetableActions(
        cachedRules = { cachedAssessmentRules(app, it) },
        submitCorrection = { term, code, method, name -> postCorrection(app, term, code, method, name) },
        roomAction = { room -> mappableRoomTarget(room)?.let { target -> { context.openCampusMap(target) } } }
    )
}
