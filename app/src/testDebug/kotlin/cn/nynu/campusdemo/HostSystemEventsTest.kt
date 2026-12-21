package cn.nynu.campusdemo

import android.content.Intent
import android.content.res.Configuration
import org.junit.Assert.*
import org.junit.Test

class HostSystemEventsTest {
    @Test fun bothAndroidVariantsInheritTheKotlinSystemEventOwners() {
        val callbacks = mapOf(
            "onConfigurationChanged" to Configuration::class.java,
            "onNewIntent" to Intent::class.java,
            "onStart" to null, "onStop" to null, "onResume" to null, "onBackPressed" to null,
        )
        for ((method, arg) in callbacks) {
            val args = if (arg == null) emptyArray() else arrayOf(arg)
            val inherited = HostViewActivity::class.java.getDeclaredMethod(method, *args)
            assertEquals(Void.TYPE, inherited.returnType)
            assertFalse(LegacyServicePageBridge::class.java.declaredMethods.any { it.name == method })
            assertFalse(NativeServiceHostActivity::class.java.declaredMethods.any { it.name == method })
        }
        assertEquals(NativeServiceHostActivity::class.java, ServiceActivity::class.java.superclass)
        assertEquals(HostViewActivity::class.java, NativeServiceHostActivity::class.java.superclass)
    }

    @Test fun foregroundIsPublishedAfterPlatformStartAndClearedBeforePlatformStop() {
        val events = mutableListOf<String>()
        val lease = LegacyHomeworkForegroundWindow(Any())
        HostViewActivity.foregroundStart({ events += "start" }, { events += "clock"; 123L },
            { lease.mark(it); events += "opened" })
        assertEquals(123L, lease.opened())
        HostViewActivity.foregroundStop({ lease.mark(it); events += "cleared" }, {
            assertEquals(0L, lease.opened())
            events += "stop"
        })
        assertEquals(listOf("start", "clock", "opened", "cleared", "stop"), events)
    }

    @Test fun platformStartFailureNeverPublishesAnOpening() {
        val failure = IllegalStateException("synthetic")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            HostViewActivity.foregroundStart({ throw failure }, { error("no clock") }, { error("no publish") })
        })
    }

    @Test fun androidIntentCallbackStoresTheSameIncomingInstanceBeforeRoutingOnce() {
        val incoming = Any()
        var stored: Any? = null
        val events = mutableListOf<String>()
        HostViewActivity.routeSystemIntent(incoming, { assertSame(incoming, it); events += "platform" },
            { stored = it; events += "store" }, { assertSame(stored, it); events += "route" })
        assertEquals(listOf("platform", "store", "route"), events)
    }
}
