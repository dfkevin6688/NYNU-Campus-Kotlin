package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostPickerCallbacks

class HostPickerCallbacksTest {
    @Test fun oneApprovedPickerPrefersPlatformValueAndDeliversExactlyOnce() {
        val state = HostPickerCallbacks<Any, String>()
        val page = Any()
        val delivered = mutableListOf<String?>()
        var launches = 0
        assertTrue(state.launch(page, { delivered += it }, { true }, { launches++ }))
        state.completeActivityResult(77, true, { it === page }, { "chosen fixture" }, { error("must not use camera fallback") })
        state.completeActivityResult(77, true, { error("already complete") }, { error("already complete") }, { error("already complete") })
        assertEquals(1, launches)
        assertEquals(listOf("chosen fixture"), delivered)
    }

    @Test fun anUnrelatedActivityResultNeitherInspectsDataNorConsumesThePicker() {
        val state = HostPickerCallbacks<Any, String>()
        val page = Any()
        val delivered = mutableListOf<String?>()
        state.launch(page, { delivered += it }, { true }, {})
        state.completeActivityResult(78, true, { error("not the picker result") },
            { error("unrelated result data") }, { error("unrelated camera fallback") })
        assertTrue(delivered.isEmpty())
        state.completeActivityResult(77, true, { it === page }, { "original picker data" }, { error("unused") })
        assertEquals(listOf("original picker data"), delivered)
    }

    @Test fun platformCancelSkipsResolutionAndApprovedEmptySelectionUsesExistingFallback() {
        val state = HostPickerCallbacks<String, String>()
        val delivered = mutableListOf<String?>()
        state.launch("page", { delivered += it }, { true }, {})
        state.completeActivityResult(77, false, { it == "page" }, { error("canceled") }, { error("canceled") })
        state.launch("page", { delivered += it }, { true }, {})
        state.completeActivityResult(77, true, { it == "page" }, { null }, { "existing fake capture" })
        assertEquals(listOf(null, "existing fake capture"), delivered)
    }

    @Test fun replacementPageCannotResolveOrReceiveThePreviousPagesFile() {
        val state = HostPickerCallbacks<Any, String>()
        val original = Any()
        val replacement = Any()
        state.launch(original, { error("stale page got a callback") }, { true }, {})
        state.completeActivityResult(77, true, { it === replacement }, { error("stale intent read") }, { error("stale capture read") })
        assertTrue(state.launch(replacement, {}, { true }, {}))
    }

    @Test fun competingPickerReceivesCancellationWithoutStealingExistingResult() {
        val state = HostPickerCallbacks<String, String>()
        val delivered = mutableListOf<Pair<String, String?>>()
        val first = "first"
        assertTrue(state.launch(first, { delivered += first to it }, { true }, {}))
        assertTrue(state.launch("second", { delivered += "second" to it }, { true },
            { error("two Android activities used the same result code") }))
        state.completeActivityResult(77, true, { it == first }, { "first selection" }, { error("fallback") })
        assertEquals(listOf("second" to null, "first" to "first selection"), delivered)
    }

    @Test fun failedPlatformLaunchCanReturnFalseWithoutLeavingAnOutstandingCallback() {
        val state = HostPickerCallbacks<String, String>()
        assertFalse(state.launch("first", { error("launch failed") }, { true }, { throw IllegalStateException("fake") }))
        assertTrue(state.launch("second", {}, { true }, {}))
    }

    @Test fun disallowedPageCannotLaunchAndAfterDestroyNoProviderValueIsRead() {
        val state = HostPickerCallbacks<String, String>()
        var canceled = false
        assertTrue(state.launch("rejected", { assertNull(it); canceled = true }, { false }, { error("launch") }))
        assertTrue(canceled)
        state.launch("allowed", { error("activity destroyed") }, { true }, {})
        state.forget()
        state.completeActivityResult(77, true, { error("activity destroyed") }, { error("read disallowed") }, { error("read disallowed") })
    }

    @Test fun callbackCanLaunchTheNextPickerWithoutItsLeaseBeingClearedAfterward() {
        val state = HostPickerCallbacks<String, String>()
        val delivered = mutableListOf<String?>()
        state.launch("page", {
            delivered += it
            assertTrue(state.launch("page", { result -> delivered += result }, { true }, {}))
        }, { true }, {})
        state.completeActivityResult(77, true, { true }, { "one" }, { null })
        state.completeActivityResult(77, true, { true }, { "two" }, { null })
        assertEquals(listOf("one", "two"), delivered)
    }
}
