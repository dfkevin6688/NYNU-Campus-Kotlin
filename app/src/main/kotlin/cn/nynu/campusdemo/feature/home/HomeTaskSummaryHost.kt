package cn.nynu.campusdemo.feature.home

import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.StudyJournal
import cn.nynu.campusdemo.feature.learning.studyJournal

internal fun homeTaskSummary(
    snapshot: JSONObject, journal: StudyJournal = studyJournal(snapshot, System.currentTimeMillis())
): String = homeTaskSummaryInput(snapshot, journal.tasks.size, journal.today)
