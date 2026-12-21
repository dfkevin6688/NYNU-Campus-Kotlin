package cn.nynu.campusdemo

import android.webkit.JavascriptInterface
import java.lang.reflect.Modifier
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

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

    @Test fun localProgressStaysQueuedAndChecksCurrentVisiblePageWhenDelivered() {
        val fixture = PageFixture()
        fixture.page.progress(JSONObject().put("state", "demo"))
        assertTrue(fixture.emitted.isEmpty())
        fixture.target = "restored"
        fixture.tasks.removeFirst().run()
        assertEquals(listOf("restored"), fixture.emitted.map { it.first })
    }

    @Test fun missingPageOrDestroyedHostCannotRenderLateQueuedProgress() {
        val fixture = PageFixture()
        fixture.page.progress(JSONObject())
        fixture.target = null
        fixture.tasks.removeFirst().run()
        fixture.target = "restored"
        fixture.alive = false
        fixture.page.progress(JSONObject())
        fixture.tasks.removeFirst().run()
        assertTrue(fixture.emitted.isEmpty())
    }

    @Test fun emissionRechecksAvailabilityEvenAfterAnEarlierReplyCheckSucceeded() {
        val fixture = PageFixture()
        assertTrue(fixture.page.canReply())
        fixture.alive = false
        fixture.page.evaluate("demo")
        assertTrue(fixture.emitted.isEmpty())
    }

    @Test fun progressPreservesBothCompatibilityCallbacksAndQuotesOneObject() {
        val obj = JSONObject().put("label", "quoted \"phrase\"\n括号 )\\")
        val script = HostIlifeBridge.progressScript(obj)
        val eventNames = "(function(i){window.waterPointsProgress&&window.waterPointsProgress(i);" +
            "window.pointsProgress&&window.pointsProgress(i)})(JSON.parse("
        assertTrue(script.startsWith(eventNames))
        assertTrue(script.endsWith("))"))
        val javaScriptString = script.removePrefix(eventNames).removeSuffix("))")
        val recovered = JSONTokener(javaScriptString).nextValue() as String
        assertEquals(obj.getString("label"), JSONObject(recovered).getString("label"))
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
