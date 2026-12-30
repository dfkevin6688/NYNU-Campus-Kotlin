package cn.nynu.campusdemo.feature.cats

import org.junit.Assert.*
import org.junit.Test

class MimiServiceDispatchTest {
    private class Harness {
        val posted = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        var validPage = true
        var acceptsNative = true
        fun submit(operation: String?) = MimiServiceDispatch.enqueue(operation, { posted.add(it) },
            { events += "check"; validPage },
            { events += "gallery"; acceptsNative },
            { events += "catalogue"; acceptsNative },
            { events += "original" })
        fun turn() = posted.removeFirst().run()
    }

    @Test fun admittedNativeGalleryDoesNotDispatchAnyOriginalRead() {
        val f = Harness()
        f.submit("catGallery")
        assertTrue(f.events.isEmpty())
        f.turn()
        assertEquals(listOf("check", "gallery"), f.events)
    }

    @Test fun bothCatalogueOperationsUseTheSameOwnerAndNativeDeclineFallsBackOnce() {
        val f = Harness()
        f.submit("catCatalog")
        f.turn()
        f.acceptsNative = false
        f.submit("catUpdates")
        f.turn()
        assertEquals(listOf("check", "catalogue", "check", "catalogue", "original"), f.events)
    }

    @Test fun pageSupersededBeforeTheUiTurnDoesNotInvokeEitherOwner() {
        val f = Harness()
        f.submit("catGallery")
        f.submit("catCatalog")
        f.submit("device")
        f.validPage = false
        repeat(3) { f.turn() }
        assertEquals(listOf("check", "check", "check"), f.events)
    }

    @Test fun legacyOrIneligibleGalleryDispatchesAtMostOneOriginalCall() {
        val f = Harness()
        f.acceptsNative = false
        f.submit("catGallery")
        f.turn()
        assertEquals(listOf("check", "gallery", "original"), f.events)
        assertTrue(f.posted.isEmpty())
    }

    @Test fun registrationAndOtherLegacyOperationsCannotUseNativeReadRouteByPrefix() {
        val f = Harness()
        val candidates = listOf("device", "catGallery2", "CatCatalog", " catUpdates", "catLike", "", null)
        candidates.forEach(f::submit)
        repeat(candidates.size) { f.turn() }
        assertEquals(candidates.flatMap { listOf("check", "original") }, f.events)
    }

    @Test fun registrationWitnessNeverDispatchesTheOrdinaryRequestAgain() {
        val events = mutableListOf<String>()
        MimiServiceDispatch.forwardOriginal("device", true, { true }, { "bound" },
            { error("like") }, { error("admin") },
            { events += "ordinary:$it" }, { events += "registration:$it" })
        assertEquals(listOf("registration:bound"), events)
    }

    @Test fun anOwnedActionCanObserveItsRealOperationButAlwaysHasOneOrdinaryDispatch() {
        val events = mutableListOf<String>()
        for (operation in listOf("catLike", "catDelete", "catGallery")) {
            MimiServiceDispatch.forwardOriginal(operation, true, { true }, { error("binding") },
                { "like" }, { "delete" }, { events += "ordinary:$it" }, { error("registration") })
        }
        assertEquals(listOf("ordinary:like", "ordinary:delete", "ordinary:null"), events)
    }

    @Test fun absentOrReplacedPagesDoNotEnrollWitnesses() {
        val events = mutableListOf<String?>()
        for ((present, owned) in listOf(false to true, true to false)) {
            MimiServiceDispatch.forwardOriginal("catLike", present, { owned }, { error("binding") },
                { error("not current") }, { error("admin") }, { events += it }, { error("registration") })
        }
        assertEquals(listOf(null, null), events)
    }

    @Test fun anObserverFailureDoesNotSwallowTheOrdinaryRequest() {
        var called = 0
        MimiServiceDispatch.forwardOriginal("catLike", true, { true }, { "wrong" },
            { throw IllegalStateException("fixture") }, { "wrong" }, { assertNull(it); called++ },
            { error("registration") })
        assertEquals(1, called)
    }
}
