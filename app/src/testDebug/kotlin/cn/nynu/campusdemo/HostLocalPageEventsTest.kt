package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test

class HostLocalPageEventsTest {
    @Test fun staleOrUnapprovedReadyDoesNotTouchCurrentPage() {
        HostLocalPageEvents.ready(false, { error("stale native probe") }, { error("marked ready") },
            { error("consumed") }, { error("went to intent") }, HostLocalPageEvents.Evaluate { _, _ -> error("sent") })
    }

    @Test fun anEmptyRecoveryIsStillRealAndTakesPriorityOverPendingIntent() {
        val events = mutableListOf<String>()
        HostLocalPageEvents.ready(true, { true }, { events += "native ready" },
            { events += "consumed"; "" }, { events += "intent" },
            HostLocalPageEvents.Evaluate { script, callback ->
                assertNull(callback)
                assertTrue(script.endsWith("window.accountRendererRecovered(\"\")"))
                events += "recovered"
            })
        assertEquals(listOf("native ready", "consumed", "recovered"), events)
    }

    @Test fun normalReadyConsumesFirstAndOnlyThenRoutesLocalIntent() {
        val events = mutableListOf<String>()
        HostLocalPageEvents.ready(true, { false }, { error("wrong host") },
            { events += "consumed"; null }, { events += "intent" },
            HostLocalPageEvents.Evaluate { _, _ -> error("render recovery not active") })
        assertEquals(listOf("consumed", "intent"), events)
    }

    @Test fun refreshChecksPermissionsOnlyWithPageAndAfterTheme() {
        val events = mutableListOf<String>()
        val page = HostLocalPageEvents.Evaluate { js, result ->
            assertNull(result)
            events += if ("refreshSystemTheme" in js) "theme" else "visible"
        }
        HostLocalPageEvents.resume({ null }, { error("no page") })
        HostLocalPageEvents.resume({ page }, { events += "denied"; false })
        HostLocalPageEvents.resume({ page }, { events += "allowed"; true })
        assertEquals(listOf("theme", "denied", "theme", "allowed", "visible"), events)
    }

    @Test fun nativeAndVerificationBackDoNotEvaluateCompatibilityPage() {
        val events = mutableListOf<String>()
        HostLocalPageEvents.back({ true }, { error("native cannot cancel") }, { error("JS page") }, { events += "fall" })
        HostLocalPageEvents.back({ false }, { events += "cancel"; true }, { error("verify canceled") }, { error("fall") })
        assertEquals(listOf("fall", "cancel"), events)
    }

    @Test fun missingPageOrUnhandledWebBackUsesAndroidFallback() {
        var count = 0
        HostLocalPageEvents.back({ false }, { false }, { null }, { count++ })
        assertEquals(1, count)
        for ((result, expected) in listOf(true.toString() to 1, "false" to 2, null to 3, "\"true\"" to 4)) {
            HostLocalPageEvents.back({ false }, { false }, { HostLocalPageEvents.Evaluate { js, callback ->
                assertEquals("window.dismissOrHome && window.dismissOrHome()", js)
                assertNotNull(callback)
                callback!!.accept(result)
            } }, { count++ })
            assertEquals(expected, count)
        }
    }
}
