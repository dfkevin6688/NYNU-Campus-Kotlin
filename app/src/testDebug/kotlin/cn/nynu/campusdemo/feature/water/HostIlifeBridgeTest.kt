package cn.nynu.campusdemo.feature.water

import android.webkit.JavascriptInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import cn.nynu.campusdemo.feature.water.HostIlifeBridge
import cn.nynu.campusdemo.LegacyServicePageBridge

class HostIlifeBridgeTest {
    @Test fun nativeUtilityRoutesAreNotExposedToTheOldPage() {
        val exposed = LegacyServicePageBridge::class.java.methods
            .filter { it.isAnnotationPresent(JavascriptInterface::class.java) }.map { it.name }.toSet()
        assertTrue(exposed.intersect(setOf("ilifeCall", "ujingCall")).isEmpty())
    }

    @Test fun selectsExactlyOneExistingHandlerInOriginalOrder() {
        val events = mutableListOf<String>()
        HostIlifeBridge.dispatch({ events += "classify"; true }, { events += "read" }, { events += "other" })
        HostIlifeBridge.dispatch({ events += "classify"; false }, { events += "read" }, { events += "other" })
        assertEquals(listOf("classify", "read", "classify", "other"), events)
    }

    @Test fun extraReadGuardAndMissingPageShortCircuitInOrder() {
        val events = mutableListOf<String>()
        val page = HostIlifeBridge.Page<String>(
            { events += "page"; null }, { events += "alive"; true }, {},
            { _, _ -> events += "emit" },
        )
        assertFalse(page.canReply { events += "extra"; false })
        assertEquals(listOf("extra"), events)
        assertFalse(page.canReply { events += "extra"; true })
        assertEquals(listOf("extra", "extra", "page"), events)
    }

    @Test fun emissionRechecksAvailabilityEvenAfterAnEarlierReplyCheckSucceeded() {
        val fixture = PageFixture()
        assertTrue(fixture.page.canReply())
        fixture.alive = false
        fixture.page.evaluate("demo")
        assertTrue(fixture.emitted.isEmpty())
    }

    @Test fun browserRunsOnceOnUiAndOnlyExpectedFailureGetsFeedback() {
        val tasks = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        HostIlifeBridge.openBrowser({ tasks.add(it) }, { events += "launch" }, { events += "unavailable" })
        assertEquals(1, tasks.size)
        assertTrue(events.isEmpty())
        tasks.removeFirst().run()
        assertEquals(listOf("launch"), events)
        HostIlifeBridge.openBrowser({ tasks.add(it) }, { throw IllegalArgumentException() }, { events += "unavailable" })
        tasks.removeFirst().run()
        assertEquals(listOf("launch", "unavailable"), events)
        HostIlifeBridge.openBrowser({ tasks.add(it) }, { throw AssertionError() }, { events += "incorrect" })
        assertThrows(AssertionError::class.java) { tasks.removeFirst().run() }
        assertEquals(listOf("launch", "unavailable"), events)
    }

    private class PageFixture {
        var target: String? = "original"
        var alive = true
        val tasks = ArrayDeque<Runnable>()
        val emitted = mutableListOf<Pair<String, String>>()
        val page = HostIlifeBridge.Page<String>(
            { target }, { alive }, { tasks.add(it) }, { target, script -> emitted += target to script },
        )
    }
}
