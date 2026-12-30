package cn.nynu.campusdemo.feature.library

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostPageReadReply
import cn.nynu.campusdemo.compat.PublicCatalogueLifetime
import cn.nynu.campusdemo.compat.PublicLibraryBridge
import cn.nynu.campusdemo.feature.cats.MimiEntryHost

class PublicCatalogueLifetimeTest {
    @Test fun nativeStartupAndDestroyWithoutARequestNeverConstructTheCompatibilityClient() {
        val life = PublicCatalogueLifetime<Any>({ error("not initialized") }, { error("did not allocate") })
        life.startForHost(native = true)
        val mimi = MimiEntryHost<Any> { error("fresh Mimi never builds its compatibility view") }
        mimi.enter(MimiEntryHost.Scope("fixture-owner", 1L), nativeOnly = true)
        assertEquals(MimiEntryHost.Phase.Local, mimi.phase)
        life.close()
        life.close()
        life.use { error("closed owner cannot start requests") }
    }

    @Test fun legacyWarmAndMultipleReadsStillUseTheSameClientOnce() {
        val events = mutableListOf<String>()
        val expected = Any()
        val life = PublicCatalogueLifetime({ events += "warm"; expected }, {
            assertSame(expected, it)
            events += "close"
        })
        life.startForHost(native = false)
        assertEquals(listOf("warm"), events)
        repeat(2) {
            life.use {
                assertSame(expected, it)
                events += "start"
            }
        }
        life.close()
        life.close()
        life.use { error("already released") }
        assertEquals(listOf("warm", "start", "start", "close"), events)
    }

    @Test fun existingPublicBridgeAdmitsBeforeInitializingTheClient() {
        val page = HostPageReadReply<Any>({ error("no reply needed") }, { true },
            { error("no page access") }, { true }, { _, _ -> error("no scripts") })
        val bridge = PublicLibraryBridge(page)
        val events = mutableListOf<String>()
        val life = PublicCatalogueLifetime({ events += "create"; Any() }, { events += "close" })
        fun submit(id: String, op: String, body: String?) =
            bridge.request(id, op, body) { _, _, _ -> life.use { events += "admitted" } }
        submit("invalid id", "search", null)
        submit("request", "renew", null)
        submit("request", "search", "a".repeat(8193))
        assertTrue(events.isEmpty())
        submit("request-2", "search", null)
        life.close()
        assertEquals(listOf("create", "admitted", "close"), events)
    }

    @Test fun parallelBridgeCallsShareOneFixtureClientAndOneRelease() {
        val created = AtomicInteger()
        val called = AtomicInteger()
        val released = AtomicInteger()
        val instance = Any()
        val life = PublicCatalogueLifetime({ created.incrementAndGet(); instance }, { released.incrementAndGet() })
        val queue = Executors.newFixedThreadPool(6)
        try {
            val calls = List(12) {
                queue.submit {
                    life.use {
                        assertSame(instance, it)
                        called.incrementAndGet()
                    }
                }
            }
            calls.forEach { it.get(5, TimeUnit.SECONDS) }
            val closes = List(4) { queue.submit { life.close() } }
            closes.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, created.get())
            assertEquals(12, called.get())
            assertEquals(1, released.get())
        } finally {
            queue.shutdownNow()
        }
    }

    @Test fun destroyCannotReleaseTheClientBeforeAnAdmittedSubmissionFinishes() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val useStarted = CountDownLatch(1)
        val releaseUse = CountDownLatch(1)
        val closeCalled = CountDownLatch(1)
        val life = PublicCatalogueLifetime({ Any() }, { events += "release" })
        val bg = Executors.newFixedThreadPool(2)
        try {
            val submitted = bg.submit {
                life.use {
                    events += "start"
                    useStarted.countDown()
                    assertTrue(releaseUse.await(5, TimeUnit.SECONDS))
                    events += "posted"
                }
            }
            assertTrue(useStarted.await(5, TimeUnit.SECONDS))
            val closed = bg.submit {
                closeCalled.countDown()
                life.close()
            }
            assertTrue(closeCalled.await(5, TimeUnit.SECONDS))
            releaseUse.countDown()
            submitted.get(5, TimeUnit.SECONDS)
            closed.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("start", "posted", "release"), events)
        } finally {
            releaseUse.countDown()
            bg.shutdownNow()
        }
    }
}
