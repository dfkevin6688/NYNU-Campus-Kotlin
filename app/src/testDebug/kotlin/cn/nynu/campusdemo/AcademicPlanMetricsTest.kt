package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.PlanRow
import cn.nynu.campusdemo.feature.academic.planTermMetrics

class AcademicPlanMetricsTest {
    private val row = PlanRow("2026-1", "A", "课程", "2.5", "考试", "必修", "40")

    @Test fun sumsOnlyCompleteColumnsAndKeepsRowsWithDuplicateCodes() {
        val rows = listOf(row, row.copy(credits = "0.50", hours = "8"))
        assertEquals(
            listOf("3" to "学分合计", "48" to "学时合计", "2" to "课程门数"),
            planTermMetrics(rows),
        )
    }

    @Test fun doesNotTreatPracticeWeeksOrMissingCreditsAsZero() {
        val practice = row.copy(hours = "2周", credits = "1")
        assertEquals(
            listOf("3.5" to "学分合计", "2" to "课程门数"),
            planTermMetrics(listOf(row, practice)),
        )
        assertEquals(
            listOf("2" to "课程门数"),
            planTermMetrics(listOf(row, practice.copy(credits = ""))),
        )
    }
}
