package cn.nynu.campusdemo

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiEntryHost
import cn.nynu.campusdemo.host.HostServiceTransportLifetime

class HostServiceTransportLifetimeTest {
    @Test fun approvedFreshNativeMimiKeepsTheRealTransportStarterDormantUntilExistingHostNeedsIt() {
        val instance = Any()
        val calls = mutableListOf<String>()
        val life = HostServiceTransportLifetime<Any> {
            assertSame(instance, it)
            calls += "close"
        }
        life.start(nativeHost = true) { calls += "create"; instance }
        val scope = MimiEntryHost.Scope("synthetic", 9L)
        val view = Any()
        val entry = MimiEntryHost<Any> { calls += "open existing page" }
        entry.enter(scope,nativeOnly = true)
        assertEquals(MimiEntryHost.Phase.Local, entry.phase)
        assertNull(life.existing())
        assertTrue(calls.isEmpty())

        assertTrue(entry.request(scope, MimiEntryHost.Input.Refresh))
        assertFalse(entry.request(scope, MimiEntryHost.Input.Refresh))
        assertNull(life.existing()) // A view start alone does not request the existing client.
        assertSame(instance, life.open()) // First live original read/bridge metadata.
        entry.attach(view)
        assertSame(MimiEntryHost.Delivery.None, entry.ready(view,scope,onList = true,complete = true,ids = emptySet()))
        assertSame(instance, life.open()) // A later eligible typed read is the same owner.
        life.close()
        assertEquals(listOf("open existing page","create","close"), calls)
    }

    @Test fun legacyStillCreatesBeforeContinuingItsOriginalInitializationOrder() {
        val events = mutableListOf("platform")
        val life = HostServiceTransportLifetime<Any> { events += "release" }
        life.start(nativeHost = false) { events += "create"; Any() }
        events += "other dependencies"
        assertNotNull(life.existing())
        assertSame(life.existing(), life.open())
        life.close()
        assertEquals(listOf("platform","create","other dependencies","release"), events)
    }

    @Test fun cancelOrCloseNeverAllocatesAnUnusedTransportOrReopensAfterDestroy() {
        val life = HostServiceTransportLifetime<Any> { error("no resource") }
        assertNull(life.open())
        life.start(nativeHost = true) { error("no real operation") }
        assertNull(life.existing())
        life.close()
        life.close()
        life.start(nativeHost = false) { error("should not reopen") }
        assertNull(life.open())
        assertNull(life.existing())
    }

    @Test fun multipleLiveBridgeConsumersUseOneTransportAndItClosesOnce() {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val instance = Any()
        val life = HostServiceTransportLifetime<Any> {
            assertSame(instance,it)
            closes.incrementAndGet()
        }
        life.start(nativeHost = true) { opens.incrementAndGet(); instance }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val contexts = List(12) { pool.submit<Any?> { life.open() } }
            contexts.forEach { assertSame(instance,it.get(5,TimeUnit.SECONDS)) }
            val release = List(4) { pool.submit { life.close() } }
            release.forEach { it.get(5,TimeUnit.SECONDS) }
            assertEquals(1, opens.get())
            assertEquals(1, closes.get())
            assertNull(life.open())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun aLateOwnerOnlySeesNoTransportAndCannotActivateItsOriginalFactory() {
        val life = HostServiceTransportLifetime<Any> { error("late caller never had a client") }
        var requests = 0
        life.start(nativeHost = true) { requests++; Any() }
        val existingLateUiCallback = { life.open()?.let { error("transport was already invalidated") } }
        life.close()
        existingLateUiCallback()
        assertEquals(0, requests)
    }
}
