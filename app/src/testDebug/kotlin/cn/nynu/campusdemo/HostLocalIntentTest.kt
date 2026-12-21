package cn.nynu.campusdemo

import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test

class HostLocalIntentTest {
    private fun script(action: String?, page: String?) =
        HostLocalIntent.script("fake-widget", "fake-shortcut", Supplier { action }, Supplier { page })

    @Test fun widgetNeedsTheOriginalExactHomeOrGridAllowlist() {
        assertEquals(
            """typeof window.openWidgetPage === 'function' && (window.openWidgetPage("home"),true)""",
            script("fake-widget","home"),
        )
        assertEquals(
            """typeof window.openWidgetPage === 'function' && (window.openWidgetPage("grid"),true)""",
            script("fake-widget","grid"),
        )
        for (other in listOf("Home", "profile", "power", " grid", null))
            assertNull(script("fake-widget",other))
    }

    @Test fun shortcutKeepsTheExactTwoToSixteenLowercaseAsciiPattern() {
        assertEquals(
            """typeof window.openShortcutPage === 'function' && (window.openShortcutPage("my-tool"),true)""",
            script("fake-shortcut","my-tool"),
        )
        assertNotNull(script("fake-shortcut","ab"))
        assertNotNull(script("fake-shortcut","a".repeat(16)))
        for (invalid in listOf("a", "a".repeat(17), "Ab", "a1", "a_b", " a", "页面", "a\n", null))
            assertNull(script("fake-shortcut",invalid))
    }

    @Test fun unknownActionDoesNotEvenReadThePageExtra() {
        var reads = 0
        val out = HostLocalIntent.script(
            "fake-widget", "fake-shortcut", Supplier { reads++; "unhandled" },
            Supplier { error("unapproved action must not read the page") },
        )
        assertNull(out)
        assertEquals(2,reads)
        assertNull(script(null,"home"))
    }

    @Test fun widgetDecisionDoesNotFallBackToShortcutValidation() {
        val command = HostLocalIntent.script("same", "same", Supplier { "same" }, Supplier { "power" })
        assertNull(command)
    }

    @Test fun anIntentIsConsumedOnlyByItsExactSuccessfulCallback() {
        var consumed = 0
        for (result in listOf(null, "", "false", "TRUE", " true", "true ", "\"true\""))
            HostLocalIntent.markHandled(result) { consumed++ }
        assertEquals(0,consumed)
        HostLocalIntent.markHandled("true") { consumed++ }
        assertEquals(1,consumed)
    }
}
