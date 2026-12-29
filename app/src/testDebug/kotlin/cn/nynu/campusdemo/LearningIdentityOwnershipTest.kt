package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningLoginCredentialGate
import cn.nynu.campusdemo.feature.learning.LearningTerm
import cn.nynu.campusdemo.feature.learning.learningPrincipal
import cn.nynu.campusdemo.feature.learning.learningCredentialOwnedBy
import cn.nynu.campusdemo.feature.learning.learningSavedOwnerAllowed
import cn.nynu.campusdemo.feature.learning.settleLearningLoginCredential
import cn.nynu.campusdemo.feature.learning.localLearningDashboard

/**
 * AND-004 synthetic regression: learning credential ownership across account switches.
 * Pure JVM only; no real credentials, network, Android keystore or WebView.
 */
class LearningIdentityOwnershipTest {
    private val scope = "scope-fixture"
    private val phoneA = "13800000001"
    private val phoneB = "13800000002"
    private val principalA = learningPrincipal(scope, phoneA)
    private val principalB = learningPrincipal(scope, phoneB)

    private class FakeGate(var owner: String?) : LearningLoginCredentialGate {
        var failForget = false
        var failDisable = false
        var throwOwner = false
        var ownerCalls = 0
        var forgetCalls = 0
        var disableCalls = 0

        override fun savedOwner(): String? {
            ownerCalls++
            if (throwOwner) throw IllegalStateException("synthetic vault read failure")
            return owner
        }

        override fun forgetSaved(): Boolean {
            forgetCalls++
            if (failForget) return false
            owner = null
            return true
        }

        override fun disableAutoRenew(): Boolean {
            disableCalls++
            return !failDisable
        }
    }

    @Test
    fun confirmedPrincipalUsesExistingScopeAndTrimmedAccountDigest() {
        assertEquals(principalA, learningPrincipal(scope, "  $phoneA  "))
        assertEquals(64, principalA.length)
        assertTrue(principalA.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(principalA == principalB)
        assertFalse(learningPrincipal("scope-other", phoneA) == principalA)
    }

    @Test
    fun savedOwnerMustMatchConfirmedPrincipalAndScopeAndNeverUnknownRecords() {
        assertTrue(learningCredentialOwnedBy(scope, principalA, phoneA))
        assertFalse("A credential under confirmed B", learningCredentialOwnedBy(scope, principalB, phoneA))
        assertFalse("wrong scope", learningCredentialOwnedBy("scope-other", principalA, phoneA))
        assertFalse("missing principal", learningCredentialOwnedBy(scope, null, phoneA))
        assertFalse("empty principal", learningCredentialOwnedBy(scope, "", phoneA))
        assertFalse("missing owner", learningCredentialOwnedBy(scope, principalA, null))
        assertFalse("blank owner", learningCredentialOwnedBy(scope, principalA, "  "))
        assertFalse("missing scope", learningCredentialOwnedBy(null, principalA, phoneA))
    }

    @Test
    fun autoRenewEntryRejectsForeignOwnerAndPendingLoginLease() {
        assertTrue(learningSavedOwnerAllowed(scope, principalA, "lease-a", phoneA))
        assertFalse("A selected for confirmed B", learningSavedOwnerAllowed(scope, principalB, "lease-b", phoneA))
        assertFalse("pending login may not auto-auth", learningSavedOwnerAllowed(scope, principalA, "pending:1", phoneA))
        assertFalse("missing lease", learningSavedOwnerAllowed(scope, principalA, null, phoneA))
        assertFalse("missing owner", learningSavedOwnerAllowed(scope, principalA, "lease-a", null))
    }

    @Test
    fun switchWithoutRememberRevokesOldOwnerBeforeBBecomesActive() {
        val gate = FakeGate(phoneA)
        val result = settleLearningLoginCredential(scope, principalB, remember = false, gate = gate)
        assertFalse(result.retained)
        assertTrue(result.cleared)
        assertTrue(result.autoRenewDisabled)
        assertEquals(1, gate.forgetCalls)
        assertEquals(1, gate.disableCalls)
        assertFalse(learningCredentialOwnedBy(scope, principalB, gate.owner))
    }

    @Test
    fun switchWithoutRememberKeepsUnusableAndRecoverableStateWhenClearFails() {
        val gate = FakeGate(phoneA).apply { failForget = true }
        val result = settleLearningLoginCredential(scope, principalB, remember = false, gate = gate)
        assertFalse(result.retained)
        assertFalse(result.cleared)
        assertTrue(result.autoRenewDisabled)
        assertEquals(phoneA, gate.owner)
        // Old credential remains on disk because deletion failed, but B can never auto-select it.
        assertFalse(learningSavedOwnerAllowed(scope, principalB, "lease-b", gate.owner))
    }

    @Test
    fun rememberedSwitchKeepsMatchingSavedBAndNeverTouchesIt() {
        val gate = FakeGate(phoneB)
        val result = settleLearningLoginCredential(scope, principalB, remember = true, gate = gate)
        assertTrue(result.retained)
        assertFalse(result.cleared)
        assertFalse(result.autoRenewDisabled)
        assertEquals(0, gate.forgetCalls)
        assertEquals(0, gate.disableCalls)
        assertEquals(phoneB, gate.owner)
        assertTrue(learningSavedOwnerAllowed(scope, principalB, "lease-b", gate.owner))
    }

    @Test
    fun rememberedSaveFailureRemovesResidualAAndBlocksItEvenIfRemovalFails() {
        val clearedGate = FakeGate(phoneA)
        val cleared = settleLearningLoginCredential(scope, principalB, remember = true, gate = clearedGate)
        assertFalse(cleared.retained)
        assertTrue(cleared.cleared)
        assertFalse(learningCredentialOwnedBy(scope, principalB, clearedGate.owner))

        val failingGate = FakeGate(phoneA).apply { failForget = true; failDisable = true }
        val failed = settleLearningLoginCredential(scope, principalB, remember = true, gate = failingGate)
        assertFalse(failed.retained)
        assertFalse(failed.cleared)
        assertFalse(failed.autoRenewDisabled)
        assertEquals(phoneA, failingGate.owner)
        assertFalse(learningSavedOwnerAllowed(scope, principalB, "lease-b", failingGate.owner))
    }

    @Test
    fun unreadableVaultIsTreatedAsNotRetainedAndUsesCleanupPath() {
        val gate = FakeGate(phoneA).apply { throwOwner = true }
        val result = settleLearningLoginCredential(scope, principalB, remember = true, gate = gate)
        assertFalse(result.retained)
        assertTrue(result.cleared)
        assertEquals(1, gate.forgetCalls)
        assertEquals(1, gate.disableCalls)
    }

    @Test
    fun sameAccountReloginWithRememberKeepsOwnCredential() {
        val gate = FakeGate(phoneA)
        val result = settleLearningLoginCredential(scope, principalA, remember = true, gate = gate)
        assertTrue(result.retained)
        assertEquals(0, gate.forgetCalls)
        assertTrue(learningSavedOwnerAllowed(scope, principalA, "lease-a2", gate.owner))
    }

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
