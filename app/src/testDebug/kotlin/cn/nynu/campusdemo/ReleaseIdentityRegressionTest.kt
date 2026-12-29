package cn.nynu.campusdemo

import cn.nynu.campusdemo.feature.laundry.currentLaundryOrder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.learningIdentityConnected

class ReleaseIdentityRegressionTest {
    @Test fun sameCampusAndTermDoNotProveLearningAccountOwnership() {
        val old = JSONObject().put("scope", "campus").put("homework", JSONObject().put("start", "2026-09-01"))
            .put("pick", JSONObject()).put("learningPrincipal", "A")
        assertFalse(learningIdentityConnected(old, "campus", "B").has("homework"))
        assertFalse(learningIdentityConnected(old, "campus", "B").has("pick"))
        assertTrue(learningIdentityConnected(old, "campus", "A").has("homework"))
        old.remove("learningPrincipal")
        assertFalse(learningIdentityConnected(old, "campus", "A").has("homework"))
    }

    @Test fun oldLaundryReceiptCannotClearEvenTheSameOrderIdUnderAnotherSession() {
        assertFalse(currentLaundryOrder("session-a", "session-b", "11", "11"))
        assertFalse(currentLaundryOrder("session-a", "session-a", "11", "22"))
        assertTrue(currentLaundryOrder("session-b", "session-b", "22", "22"))
        assertFalse(currentLaundryOrder("", "", "22", "22"))
    }

    @Test fun allSensitiveWidgetsAreAttemptedAndARejectedUpdateIsReported() {
        val attempted = mutableListOf<Int>()
        assertFalse(revokeWidgetViews(listOf(1, 2, 3)) { id ->
            attempted += id
            check(id != 2)
        })
        assertEquals(listOf(1, 2, 3), attempted)
        assertTrue(revokeWidgetViews(listOf(1, 2, 3)) {})
    }
}
