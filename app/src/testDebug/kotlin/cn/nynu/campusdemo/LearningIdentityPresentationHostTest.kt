package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningTerm
import cn.nynu.campusdemo.feature.learning.learningPrincipal
import cn.nynu.campusdemo.feature.learning.localLearningDashboard

/**
 * P6-11 宿主测试：首页学习看板对所有权摘要的拒绝规则依赖宿主 `localLearningDashboard`，留在宿主执行；
 * 凭据所有权纯规则已随 `:feature:learning` 的 LearningIdentityOwnershipTest。方法名与断言保持迁移前原样。
 */
class LearningIdentityPresentationHostTest {
    private val scope = "scope-fixture"
    private val phoneA = "13800000001"
    private val phoneB = "13800000002"
    private val principalA = learningPrincipal(scope, phoneA)
    private val principalB = learningPrincipal(scope, phoneB)

    private fun snapshot(principal: String?): JSONObject {
        val raw = JSONObject().put("scope", scope).put("connected", true)
            .put("homework", JSONObject().put("start", "2026-09-07").put("synced", 1)
                .put("items", JSONArray().put(JSONObject().put("course", "Fixture course")
                    .put("title", "Synthetic task").put("courseId", "fixture-a")
                    .put("due", "2026-12-15 22:30").put("status", "未提交"))))
        if (principal != null) raw.put("learningPrincipal", principal)
        return raw
    }

    @Test
    fun homeProjectionRejectsForeignOrUnattributedLearningCache() {
        val term = LearningTerm(LocalDate.parse("2026-09-07"), listOf("Fixture course"))
        val day = LocalDate.parse("2026-12-15")
        val matching = localLearningDashboard(snapshot(principalB).toString(), scope, "fixture-owner",
            true, term, day, principalB)
        assertTrue(matching.getBoolean("ready"))
        assertEquals(1, matching.getJSONArray("items").length())

        for (display in listOf(
            localLearningDashboard(snapshot(principalA).toString(), scope, "fixture-owner",
                true, term, day, principalB),
            localLearningDashboard(snapshot(null).toString(), scope, "fixture-owner",
                true, term, day, principalB),
            localLearningDashboard(snapshot(principalB).toString(), scope, "fixture-owner",
                true, term, day, ""),
        )) {
            assertFalse(display.getBoolean("ready"))
            assertEquals(0, display.getJSONArray("items").length())
        }
    }
}
