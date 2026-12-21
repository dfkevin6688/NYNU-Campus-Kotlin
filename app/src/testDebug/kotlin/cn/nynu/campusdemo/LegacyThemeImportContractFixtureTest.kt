package cn.nynu.campusdemo

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

/**
 * Test-only contract for the one upgrade value that has no login ownership.
 * No Android storage, WebView or application startup imports this fixture.
 * An eventual adapter must implement a real conditional *atomic* write.
 */
class LegacyThemeImportContractFixtureTest {
    private enum class Outcome { COPIED, KEPT_NATIVE, NO_SOURCE, INVALID_SOURCE, RETRY }
    private data class NativeState(val appearance: String? = null, val mark: String? = null)
    private val marker = "v061-appearance"

    private fun tryImport(
        readOldTheme: () -> String?,
        commitIfAbsent: (String, String) -> Outcome,
    ): Outcome {
        val old = try { readOldTheme() } catch (_: Exception) { return Outcome.RETRY }
        val appearance = when (old) {
            null -> return Outcome.NO_SOURCE
            "light" -> "浅色"
            "dark" -> "深色"
            "system" -> "跟随系统"
            else -> return Outcome.INVALID_SOURCE
        }
        return try { commitIfAbsent(appearance, marker) } catch (_: Exception) { Outcome.RETRY }
    }

    private class FakeTarget(var state: NativeState = NativeState()) {
        var failBeforeCommit = false
        var writes = 0
            private set

        fun atomicCommitIfAbsent(value: String, mark: String): Outcome {
            if (state.appearance != null || state.mark != null) return Outcome.KEPT_NATIVE
            if (failBeforeCommit) return Outcome.RETRY
            state = NativeState(appearance = value, mark = mark)
            writes++
            return Outcome.COPIED
        }
    }

    @Test fun validTaggedThemeMappingCommitsValueAndMarkerTogetherOnlyOnce() {
        for ((old, expected) in mapOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色")) {
            var readOnlyOldCopy = old
            val target = FakeTarget()
            assertEquals(Outcome.COPIED, tryImport({ readOnlyOldCopy }, target::atomicCommitIfAbsent))
            assertEquals(NativeState(expected, marker), target.state)
            assertEquals(old, readOnlyOldCopy)
            readOnlyOldCopy = if (old == "dark") "light" else "dark"
            assertEquals(Outcome.KEPT_NATIVE, tryImport({ readOnlyOldCopy }, target::atomicCommitIfAbsent))
            assertEquals(NativeState(expected, marker), target.state)
            assertEquals(1, target.writes)
        }
    }

    @Test fun readOrCommitFailureDoesNotConsumeTheOnlyRetryOrWriteEitherField() {
        val target = FakeTarget()
        assertEquals(Outcome.RETRY, tryImport({ throw IOException("synthetic source unavailable") }, target::atomicCommitIfAbsent))
        assertEquals(NativeState(), target.state)
        target.failBeforeCommit = true
        assertEquals(Outcome.RETRY, tryImport({ "dark" }, target::atomicCommitIfAbsent))
        assertEquals(NativeState(), target.state)
        assertEquals(0, target.writes)
        target.failBeforeCommit = false
        assertEquals(Outcome.COPIED, tryImport({ "dark" }, target::atomicCommitIfAbsent))
        assertEquals(NativeState("深色", marker), target.state)
    }

    @Test fun existingNativeChoiceAndAChoiceMadeBetweenReadAndCommitBothWin() {
        val alreadyChosen = FakeTarget(NativeState("浅色"))
        assertEquals(Outcome.KEPT_NATIVE, tryImport({ "dark" }, alreadyChosen::atomicCommitIfAbsent))
        assertEquals(NativeState("浅色"), alreadyChosen.state)
        val concurrent = FakeTarget()
        val result = tryImport({ "dark" }) { value, mark ->
            concurrent.state = NativeState("跟随系统") // User saved while import was pending.
            concurrent.atomicCommitIfAbsent(value, mark)
        }
        assertEquals(Outcome.KEPT_NATIVE, result)
        assertEquals(NativeState("跟随系统"), concurrent.state)
        assertEquals(0, concurrent.writes)
    }

    @Test fun absentOrMalformedLegacyValuesAreNotConsumed() {
        val target = FakeTarget()
        assertEquals(Outcome.NO_SOURCE, tryImport({ null }, target::atomicCommitIfAbsent))
        for (malformed in listOf("", "Dark", "dark ", "\"dark\"", "浅色")) {
            assertEquals(Outcome.INVALID_SOURCE, tryImport({ malformed }, target::atomicCommitIfAbsent))
        }
        assertEquals(NativeState(), target.state)
        assertEquals(0, target.writes)
    }
}
