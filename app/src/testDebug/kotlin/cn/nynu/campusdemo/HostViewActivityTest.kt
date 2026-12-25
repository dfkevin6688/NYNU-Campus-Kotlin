package cn.nynu.campusdemo

import android.webkit.JavascriptInterface
import java.lang.reflect.Modifier
import org.junit.Assert.*
import org.junit.Test

class HostViewActivityTest {
    private data class ViewToken(val name: String)

    @Test fun serviceActivityRunsWithTheKotlinHostWithoutTheRetiredPowerBridge() {
        assertEquals(NativeServiceHostActivity::class.java, ServiceActivity::class.java.superclass)
        assertFalse(generateSequence(ServiceActivity::class.java as Class<*>) { it.superclass }.any { it.simpleName == "MainActivity" })
        val bridge = LegacyServicePageBridge::class.java
        assertFalse(android.app.Activity::class.java.isAssignableFrom(bridge))
        assertEquals(listOf(NativeServiceHostActivity::class.java),
            bridge.declaredConstructors.single().parameterTypes.toList())
        val methods = bridge.methods.filter { it.isAnnotationPresent(JavascriptInterface::class.java) }
        assertTrue(methods.any { it.name == "bindingToken" })
        assertFalse(methods.any { it.name == "serviceRequest" || it.name == "powerQuery" })
    }

    @Test fun javaAdapterInheritsExactlyOneSetOfHostSlotsAndKeepsJsAbi() {
        val serviceHost = ServiceActivity::class.java.superclass
        assertEquals(NativeServiceHostActivity::class.java, serviceHost)
        val inherited = serviceHost.superclass
        assertEquals(HostViewActivity::class.java, inherited)
        assertEquals(ServiceBase::class.java, inherited.superclass)
        val viewSlots = setOf("root", "screen", "mainBridge")
        assertFalse(ServiceActivity::class.java.declaredFields.any { it.name in viewSlots })
        assertFalse(serviceHost.declaredFields.any { it.name in viewSlots })
        for (name in listOf("screen", "mainBridge")) {
            val slot = inherited.getDeclaredField(name)
            assertTrue(Modifier.isVolatile(slot.modifiers))
            assertTrue(Modifier.isProtected(slot.modifiers))
        }
        val exposed = LegacyServicePageBridge::class.java.methods
            .filter { it.isAnnotationPresent(JavascriptInterface::class.java) }.map { it.name }.toSet()
        assertTrue(exposed.containsAll(setOf("openAlipay", "installUpdate", "cancelStatistics", "reportError")))
    }

    @Test fun readyRequiresTheExactCurrentViewAndExistingApproval() {
        val current = ViewToken("page")
        val oldEqual = current.copy()
        val results = mutableListOf<String>()
        HostViewActivity.forwardPageReady(oldEqual, { current }, { error("obsolete renderer") }, { error("obsolete") })
        HostViewActivity.forwardPageReady(current, { current }, { results += "decline"; false }, { error("declined") })
        HostViewActivity.forwardPageReady(current, { current }, { results += "allow"; true }, {
            assertSame(current, it)
            results += "ready"
        })
        assertEquals(listOf("decline", "allow", "ready"), results)
    }

    @Test fun ownedPageSlotIsClearedBeforeUnregisterDetachAndDestroy() {
        val view = ViewToken("page")
        val events = mutableListOf<String>()
        var published: ViewToken? = view
        val taken = HostViewActivity.takePublishedView({ published }, { published = null; events += "cleared" })
        assertSame(view, taken)
        HostViewActivity.detachInOrder(taken!!, { assertNull(published); events += "unregister" },
            { events += "detach" }, { events += "destroy" })
        assertNull(HostViewActivity.takePublishedView({ published }, { error("no slot") }))
        assertEquals(listOf("cleared", "unregister", "detach", "destroy"), events)
    }

    @Test fun platformCleanupKeepsExistingExceptionAndShortCircuitOrder() {
        val marker = IllegalStateException("synthetic")
        val thrown = assertThrows(IllegalStateException::class.java) {
            HostViewActivity.detachInOrder(ViewToken("page"), {}, { throw marker }, { error("detach failed") })
        }
        assertSame(marker, thrown)
    }
}
