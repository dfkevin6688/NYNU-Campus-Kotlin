package cn.nynu.campusdemo.feature.cats

import java.io.File
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.HostActivityStartup
import cn.nynu.campusdemo.HostLocalPageEvents

class MimiEntryHostTest {
    private val scope = MimiEntryHost.Scope("current-fixture",4)
    private class EntryFixture {
        var roots = 0
        var webViews = 0
        var scriptStarts = 0
        val sent = mutableListOf<MimiEntryHost.Input>()
        val entry = MimiEntryHost<Any> { webViews++; scriptStarts++ }
        fun open(scope: MimiEntryHost.Scope, fresh: Boolean) {
            // The same inherited native startup contract used by ServiceActivity's super.onCreate.
            HostActivityStartup.mountRoot(Supplier { ++roots },BooleanSupplier { true },
                Consumer {}, Consumer {}, Runnable { error("Native Activity cannot mount the Legacy page") })
            entry.enter(scope,nativeOnly = fresh)
        }
        fun render(origin: Any, scope: MimiEntryHost.Scope?, ids: Set<String>, complete: Boolean = false) {
            val ready = entry.ready(origin,scope,true,complete,ids)
            if (ready is MimiEntryHost.Delivery.Execute) sent.add(ready.input)
        }
    }

    @Test fun nativeRootAndFreshCachedEntryDoNotCreateWebViewUntilExplicitRefresh() {
        val fixture = EntryFixture()
        fixture.open(scope,true)
        assertEquals(1,fixture.roots)
        assertEquals(0,fixture.webViews)
        assertEquals(0,fixture.scriptStarts)
        HostLocalPageEvents.resume(Supplier { null },BooleanSupplier { error("No existing page to refresh") })
        assertEquals(0,fixture.webViews)
        assertEquals(0,fixture.scriptStarts)
        assertTrue(fixture.entry.request(scope,MimiEntryHost.Input.Refresh))
        assertFalse(fixture.entry.request(scope,MimiEntryHost.Input.Refresh))
        assertEquals(1,fixture.webViews)
        val page=Any();fixture.entry.attach(page)
        fixture.render(page,scope,emptySet())
        fixture.render(page,scope,emptySet(),true)
        assertEquals(1,fixture.scriptStarts)
        assertEquals(MimiEntryHost.Phase.Live,fixture.entry.phase)
        assertEquals(emptyList<MimiEntryHost.Input>(),fixture.sent)
    }

    @Test fun ordinaryNoCacheAndExplicitRetryUseExactlyOneExistingBoot() {
        val fixture = EntryFixture()
        fixture.open(scope,false)
        assertEquals(1,fixture.webViews)
        assertEquals(1,fixture.scriptStarts)
        assertEquals(MimiEntryHost.Phase.Ordinary,fixture.entry.phase)
        assertFalse(fixture.entry.request(scope,MimiEntryHost.Input.Feature.Full))
        assertEquals(1,fixture.webViews)
    }

    @Test fun chosenAlbumWaitsForActualCatalogAndDispatchesJustOnceInSameLivePage() {
        val fixture = EntryFixture()
        fixture.open(scope,true)
        val album = MimiEntryHost.Input.Album("cat-fixture")
        assertFalse(fixture.entry.request(scope.copy(ownerEpoch="other"),album))
        assertTrue(fixture.entry.request(scope,album))
        val known = setOf(album.id)
        val own = Any()
        fixture.entry.attach(own)
        fixture.render(Any(),scope,known,true)
        fixture.render(own,scope.copy(revision=9),known,true)
        fixture.render(own,scope,known)
        assertEquals(emptyList<MimiEntryHost.Input>(),fixture.sent)
        fixture.render(own,scope,known,true)
        fixture.render(own,scope,known,true)
        assertEquals(listOf(album),fixture.sent)
        assertEquals(1,fixture.scriptStarts)
    }

    @Test fun missingReplacementTimeoutAndBackDoNotReplayUnexecutedInput() {
        val fixture = EntryFixture()
        fixture.open(scope,true)
        fixture.entry.request(scope,MimiEntryHost.Input.Album("cat-removed"))
        val view = Any()
        fixture.entry.attach(view)
        assertEquals(MimiEntryHost.Delivery.MissingAlbum,fixture.entry.ready(view,scope,true,true,emptySet()))
        assertEquals(MimiEntryHost.Delivery.None,fixture.entry.ready(view,scope,true,true,setOf("cat-removed")))

        val replacement = EntryFixture()
        replacement.open(scope,true)
        replacement.entry.request(scope,MimiEntryHost.Input.Feature.Ranking)
        replacement.entry.attach(view)
        assertTrue(replacement.entry.attach(Any()))
        replacement.render(view,scope,emptySet(),true)
        assertTrue(replacement.sent.isEmpty())

        val timeout = EntryFixture()
        timeout.open(scope,true)
        timeout.entry.request(scope,MimiEntryHost.Input.Feature.Full)
        timeout.entry.attach(view)
        assertTrue(timeout.entry.fail())
        timeout.render(view,scope,emptySet(),true)
        assertTrue(timeout.sent.isEmpty())
        timeout.entry.close()
        assertFalse(timeout.entry.request(scope,MimiEntryHost.Input.Refresh))

        val leaving = EntryFixture()
        leaving.open(scope,true)
        leaving.entry.request(scope,MimiEntryHost.Input.Album("cat-fixture"))
        leaving.entry.attach(view)
        leaving.entry.close()
        leaving.render(view,scope,setOf("cat-fixture"),true)
        assertTrue(leaving.sent.isEmpty())
        assertEquals(1,leaving.scriptStarts)
    }

  @Test fun regularMimiEntryStartsNativeSessionInsteadOfMountingLegacyPages() {
    fun sourceFile(name: String): File {
        val queue = ArrayDeque(listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).filter(File::isDirectory))
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            dir.listFiles()?.forEach { f -> if (f.isDirectory) queue.add(f) else if (f.name == name) return f }
        }
        error("missing source $name")
    }
    val source = sourceFile("ServiceActivity.kt").readText()
    val mimiHost = sourceFile("MimiServiceHost.kt").readText()
    assertTrue(source.contains("override fun nativeHost() = true"))
    assertFalse(source.contains("preparePowerCompatibilityBoot()"))
    assertFalse(source.contains("openMainPage()"))
    val nativeBranch = source.substringAfter("if (module == \"cats\") {").substringBefore("} else")
    assertFalse(nativeBranch.contains("openMainPage()"))
    assertTrue(nativeBranch.contains("MimiServiceHost("))
    assertTrue(nativeBranch.contains("host.start(revision)"))
    assertTrue(source.contains("NativeMimiPanel(mimi?.nativeMimi)"))
    assertTrue(mimiHost.contains("hostedNetwork()?.mimiNative("))
    assertFalse(source.contains("mimiEntry.enter(current,nativeOnly = mimiOpenedLocal)"))
    }
}
