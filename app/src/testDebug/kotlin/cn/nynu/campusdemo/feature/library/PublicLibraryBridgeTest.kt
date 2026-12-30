package cn.nynu.campusdemo.feature.library

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostPageReadReply
import cn.nynu.campusdemo.compat.PublicLibraryBridge

class PublicLibraryBridgeTest {
    @Test fun publicCatalogueDispatchKeepsOriginalCallerAndNullableOrExactMaximumPayload() {
        val f = Fixture()
        val reads = mutableListOf<Triple<String, String, String?>>()
        val start = PublicLibraryBridge.Start { id, op, params -> reads += Triple(id, op, params) }
        val max = "好".repeat(8192)
        f.catalogue.request("a", "search", null, start)
        f.catalogue.request("b".repeat(64), "items", max, start)
        f.catalogue.request("c", "dict", "", start)
        f.catalogue.request("d", "covers", "{}", start)
        assertTrue(f.ui.isEmpty())
        assertEquals(listOf(Triple("a", "search", null), Triple("b".repeat(64), "items", max),
            Triple("c", "dict", ""), Triple("d", "covers", "{}")), reads)
    }

    @Test fun publicCatalogueInvalidIdsUnsupportedOperationOrSizeCannotStartARead() {
        val f = Fixture()
        val start = PublicLibraryBridge.Start { _, _, _ -> error("should drop") }
        for (id in listOf(null, "", "has space", "字", "q".repeat(65))) {
            f.catalogue.request(id, "search", "{}", start)
        }
        f.catalogue.request("a", "renew", "{}", start)
        f.catalogue.request("a", null, "{}", start)
        f.catalogue.request("a", "search", "x".repeat(8193), start)
    }

    private class Fixture {
        val ui = ArrayDeque<Runnable>()
        val catalogue = PublicLibraryBridge(HostPageReadReply<String>({ ui.add(it) }, { true }, { "surface" }, { true }, { _, _ -> }))
    }
}
