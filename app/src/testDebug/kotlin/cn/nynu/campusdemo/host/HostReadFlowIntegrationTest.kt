package cn.nynu.campusdemo.host

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormPowerBridge
import cn.nynu.campusdemo.HostViewPresentation
import cn.nynu.campusdemo.ReadOnlyWebReply
import cn.nynu.campusdemo.compat.PublicLibraryBridge

class HostReadFlowIntegrationTest {
    @Test fun mismatchedBusyReplyDoesNotClearTheOwnerAndMatchingReplyDoes() {
        val f = Fixture()
        f.dorm.beginPower("owner")
        f.dorm.complete("busy", null, "busy", f.release)
        assertTrue(f.events.isEmpty())
        f.runNext()
        assertEquals("owner", f.dorm.currentPower())
        assertEquals(listOf("allow", "page", "live", "emit"), f.events)
        assertEquals(ReadOnlyWebReply.dormReading("busy", null, "busy"), f.scripts.single())
        f.events.clear()
        f.dorm.complete("owner", null, null, f.release)
        f.runNext()
        assertEquals("", f.dorm.currentPower())
        assertEquals(listOf("release:", "allow", "page", "live", "emit"), f.events)
    }

    @Test fun nativePowerConsumerRunsAfterOwnerReleaseAndSkipsLegacyScriptOnlyWhenConsumed() {
        val f = Fixture()
        f.dorm.beginPower("native")
        f.dorm.complete("native", null, null, f.release) { id, _, _ ->
            f.events += "native:$id"
            true
        }
        f.runNext()
        assertEquals(listOf("release:", "allow", "native:native"), f.events)
        assertTrue(f.scripts.isEmpty())
        f.events.clear()
        f.dorm.complete("legacy", null, "message", f.release) { _, _, _ -> false }
        f.runNext()
        assertEquals(ReadOnlyWebReply.dormReading("legacy", null, "message"), f.scripts.single())
        assertEquals(listOf("allow", "page", "live", "emit"), f.events)
    }

    @Test fun ownerIsReleasedEvenWhenCallbackIsNoLongerVisibleAndOnlyOnce() {
        val f = Fixture()
        f.allowed = false
        f.dorm.beginPower("held")
        repeat(2) {
            f.dorm.complete("held", null, null, f.release)
            f.runNext()
        }
        assertEquals(listOf("release:", "allow", "allow"), f.events)
        assertTrue(f.scripts.isEmpty())
    }

    @Test fun queuedOlderResultCannotReleaseAnotherStartedRequest() {
        val f = Fixture()
        f.dorm.beginPower("older")
        f.dorm.complete("older", null, null, f.release)
        f.dorm.beginPower("newer")
        f.runNext()
        assertEquals("newer", f.dorm.currentPower())
        assertTrue(f.events.none { it.startsWith("release") })
    }

    @Test fun emptyPowerIdSkipsAllWorkWhileLibraryChecksHostFirst() {
        val f = Fixture()
        f.dorm.complete("", null, null, f.release)
        f.catalogue.complete(null, null, null)
        f.runNext()
        f.runNext()
        assertEquals(listOf("allow"), f.events)
    }

    @Test fun libraryQueuesDisplayAndDoesNotNormalizeRequestIdOrResponse() {
        val f = Fixture()
        val data = JSONObject().put("sample", true)
        f.catalogue.complete(" ", data, null)
        assertTrue(f.events.isEmpty())
        f.runNext()
        assertEquals(listOf("allow", "page", "live", "emit"), f.events)
        assertEquals(ReadOnlyWebReply.librarySearch(" ", data, null), f.scripts.single())
    }

    @Test fun libraryChecksTheCurrentViewAndStopsAtMissingOrClosedPage() {
        val f = Fixture()
        f.catalogue.complete("public", null, "query")
        f.target = null
        f.runNext()
        assertEquals(listOf("allow", "page"), f.events)
        f.events.clear()
        f.catalogue.complete("public", null, "query")
        f.target = "restored"
        f.alive = false
        f.runNext()
        assertEquals(listOf("allow", "page", "live"), f.events)
        assertTrue(f.scripts.isEmpty())
    }

    @Test fun fixedProjectLinkChecksThePageAndHandlesOnlyTheExpectedException() {
        var opened = 0
        var feedback = 0
        val unavailable = { feedback++; Unit }
        HostViewPresentation.launchProjectLink({ false }, Missing::class.java, { opened++ }, unavailable)
        assertEquals(0, opened)
        HostViewPresentation.launchProjectLink({ true }, Missing::class.java, { opened++ }, unavailable)
        HostViewPresentation.launchProjectLink({ true }, Missing::class.java, { throw Missing() }, unavailable)
        assertEquals(1, opened)
        assertEquals(1, feedback)
        val unrelated = IllegalStateException()
        val thrown = assertThrows(IllegalStateException::class.java) {
            HostViewPresentation.launchProjectLink({ true }, Missing::class.java, { throw unrelated }, unavailable)
        }
        assertSame(unrelated, thrown)
    }

    @Test fun underlayMaintainsVisibilityAccessibilityAndBringToFrontOrder() {
        val events = mutableListOf<String>()
        fun update(page: String?, overlayVisible: Boolean) =
            HostViewPresentation.updateUnderlay(page, overlayVisible, { _, show -> events += "visible:$show" },
                { _, enabled -> events += "access:$enabled" }, { events += "raise" })
        update(null, overlayVisible = false)
        assertTrue(events.isEmpty())
        update("page", overlayVisible = true)
        assertEquals(listOf("visible:false", "access:false"), events)
        events.clear()
        update("page", overlayVisible = false)
        assertEquals(listOf("visible:true", "access:true", "raise"), events)
    }

    private class Missing : RuntimeException()

    private class Fixture {
        val queue = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val scripts = mutableListOf<String>()
        var target: String? = "page"
        var alive = true
        var allowed = true
        val reply = HostPageReadReply<String>(
            { queue.add(it) }, { events += "allow"; allowed },
            { events += "page"; target }, { events += "live"; alive },
            { _, script -> events += "emit"; scripts += script },
        )
        val dorm = DormPowerBridge(reply)
        val catalogue = PublicLibraryBridge(reply)
        val release = Runnable { events += "release:" + dorm.currentPower() }
        fun runNext() = queue.removeFirst().run()
    }
}
