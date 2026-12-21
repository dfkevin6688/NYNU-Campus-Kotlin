package cn.nynu.campusdemo

import java.util.concurrent.RejectedExecutionException
import java.util.function.Consumer
import org.junit.Assert.*
import org.junit.Test

class HostBrowserUiTest {
    @Test fun ordinaryPickerSkipsTheAuthorizedCameraFactoryAndLaunchesOnce() {
        val trace = mutableListOf<String>()
        HostBrowserUi.dispatchChooser(
            { trace += "create"; "picker" },
            { trace += "mark:$it" },
            { trace += "choose"; false },
            { error("ordinary picker must not create a camera operation") },
            { _, _ -> error("ordinary picker must not be wrapped") },
            { trace += "launch:$it" },
        )
        assertEquals(listOf("create", "mark:picker", "choose", "launch:picker"), trace)
    }

    @Test fun captureAddsExactlyTheExistingApprovedExtraAfterCreatingThePicker() {
        val trace = mutableListOf<String>()
        HostBrowserUi.dispatchChooser(
            { trace += "create"; "picker" },
            { trace += "mark:$it" },
            { trace += "choose"; true },
            { trace += "approved capture"; "one approved extra" },
            { picker, capture -> trace += "compose:$picker:$capture"; "composed" },
            { trace += "launch:$it" },
        )
        assertEquals(listOf("create", "mark:picker", "choose", "approved capture",
            "compose:picker:one approved extra", "launch:composed"), trace)
    }

    @Test fun failedCaptureFactoryOrLaunchDoesNotAttemptAnotherPicker() {
        val failure = IllegalStateException("synthetic launch failure")
        var launches = 0
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            HostBrowserUi.dispatchChooser({ "picker" }, {}, { true }, { throw failure },
                { _, _ -> error("no extra produced") }, { error("no launch after capture failure") })
        })
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            HostBrowserUi.dispatchChooser({ "picker" }, {}, { false }, { error("no extra requested") },
                { _, _ -> error("not a chooser") }, { launches++; throw failure })
        })
        assertEquals(1, launches)
    }

    @Test fun windowChoiceChecksTheLocalPageOnlyWhenItActuallyRuns() {
        val queued = mutableListOf<Runnable>()
        val choices = mutableListOf<Boolean>()
        var checks = 0
        var current = true
        HostBrowserUi.queueAppearance(true, { queued += it }, { checks++; current }, { choices += it })
        assertEquals(0, checks)
        current = false
        queued.removeAt(0).run()
        assertEquals(1, checks)
        assertTrue(choices.isEmpty())
        current = true
        HostBrowserUi.queueAppearance(false, { queued += it }, { checks++; current }, { choices += it })
        queued.removeAt(0).run()
        assertEquals(listOf(false), choices)
        assertEquals(2, checks)
    }
}
