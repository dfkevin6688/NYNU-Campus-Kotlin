package cn.nynu.campusdemo

import java.util.function.Consumer
import org.junit.Assert.*
import org.junit.Test

class HostEntryLifecycleTest {
    @Test fun legacyStartupOrderRestoresAppearanceBeforeServicesAndMountsBeforeOpening() {
        val events = mutableListOf<String>()
        HostActivityStartup.beforeServices({ false }, { events += "warm" }, { events += "debug allowed"; true },
            { events += "package"; "synthetic.test" }, { events += "debug" }, { events += "restore" })
        events += "existing services"
        HostActivityStartup.mountRoot({ events += "create"; "same root" }, { false }, {
            assertEquals("same root", it)
            events += "publish"
        }, {
            assertEquals("same root", it)
            events += "attach"
        }, { events += "open" })
        assertEquals(listOf("warm", "debug allowed", "package", "debug", "restore", "existing services",
            "create", "publish", "attach", "open"), events)
    }

    @Test fun nativeStartupDoesNotOpenTheCompatibilityPageAndLegacyDevCannotEnableDebugTools() {
        val events = mutableListOf<String>()
        HostActivityStartup.beforeServices({ true }, { error("native warming") }, { error("native debugging") },
            { error("native package") }, { error("native debug enable") }, { events += "native appearance" })
        HostActivityStartup.mountRoot({ "native root" }, { true }, { events += "native publish" },
            { events += "native attach" }, { error("native opened compatibility") })
        HostActivityStartup.beforeServices({ false }, { events += "warm legacy" }, { true },
            { "synthetic.dev.legacy" }, { error("Legacy dev must not enable debugging") }, { events += "legacy appearance" })
        HostActivityStartup.beforeServices({ false }, {}, { false },
            { error("unnecessary package read") }, { error("debug forbidden") }, {})
        assertEquals(listOf("native appearance", "native publish", "native attach", "warm legacy", "legacy appearance"), events)
    }

    @Test fun failedMountDoesNotOpenOrReorderThePlatformFailure() {
        val failure = IllegalStateException("synthetic root failure")
        val thrown = assertThrows(IllegalStateException::class.java) {
            HostActivityStartup.mountRoot({ "root" }, { error("no open after attach failure") },
                { assertEquals("root", it) }, { throw failure }, { error("did open") })
        }
        assertSame(failure, thrown)
    }

    @Test fun onlyEstablishedLocalIntentRoutesAcknowledgeAnExplicitTrue() {
        var pending: Consumer<String?>? = null
        var count = 0
        val send = HostWidgetEvents.Evaluate { script, result ->
            assertTrue(script.contains("window.openWidgetPage"))
            assertTrue(script.contains("grid"))
            pending = result
        }
        HostWidgetEvents.routeIntent("synthetic.widget", { "unexpected" }, { error("untrusted page read") }, send, { count++ })
        HostWidgetEvents.routeIntent("synthetic.widget", { "synthetic.widget" }, { "library" }, send, { count++ })
        assertNull(pending)
        HostWidgetEvents.routeIntent("synthetic.widget", { "synthetic.widget" }, { "grid" }, send, { count++ })
        assertNotNull(pending)
        pending!!.accept(null)
        pending!!.accept("\"true\"")
        assertEquals(0, count)
        pending!!.accept("true")
        assertEquals(1, count)
    }

    @Test fun widgetPinChecksThePageAtDeliveryAndPreservesLauncherFallbacks() {
        val posted = mutableListOf<Runnable>()
        var page = true
        var request = 0
        var fallback = 0
        HostWidgetEvents.pin({ posted += it }, { page }, { request++; true }, { fallback++ })
        page = false
        posted.removeAt(0).run()
        assertEquals(0, request)
        assertEquals(0, fallback)
        page = true
        HostWidgetEvents.pin({ it.run() }, { page }, { request++; true }, { fallback++ })
        HostWidgetEvents.pin({ it.run() }, { page }, { request++; false }, { fallback++ })
        HostWidgetEvents.pin({ it.run() }, { page }, { request++; throw SecurityException("fixture") }, { fallback++ })
        assertEquals(3, request)
        assertEquals(2, fallback)
    }

    @Test fun widgetCompatibilityBridgeCanPinButCannotReplaceNativeSnapshot() {
        val bridge = LegacyServicePageBridge::class.java.methods.filter {
            it.isAnnotationPresent(android.webkit.JavascriptInterface::class.java)
        }.map { it.name }
        assertFalse("saveWidgets" in bridge)
        assertTrue("pinScheduleWidget" in bridge)
    }
}
