package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiFirstGalleryReply
import cn.nynu.campusdemo.feature.cats.MimiOrdinaryGalleryCompletion

class MimiOrdinaryGalleryCompletionTest {
    private data class Page(val reused: Int)
    private val origin = Page(3)
    private val replacement = Page(3)

    private fun owner(generation: Long?) =
        MimiOrdinaryGalleryCompletion(MimiFirstGalleryReply(origin, 7), "fixture-cat", generation)

    @Test fun onlyOriginalPageAndGenerationAttestTheAlreadyRequestedAlbumOnce() {
        val receipt = owner(2)
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Observed("fixture-cat", 2),
            receipt.finish(origin, 7, true, 2, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore, receipt.finish(origin, 7, true, 2, true))
    }

    @Test fun replacementDocumentAndExitDoNotInheritAnOldCompletion() {
        val receipt = owner(2)
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore,
            receipt.finish(replacement, 7, true, 2, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore,
            receipt.finish(origin, 7, true, 2, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore,
            owner(2).finish(origin, 8, true, 2, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore,
            owner(2).finish(origin, 7, false, 2, true))
    }

    @Test fun oldCacheCannotAcceptLateSuccessAndMissingObservationDoesNotInventProof() {
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.RetiredCache,
            owner(2).finish(origin, 7, true, 3, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.RetiredCache,
            owner(2).finish(origin, 7, true, null, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Forward,
            owner(null).finish(origin, 7, true, 3, true))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Observed("fixture-cat", 0),
            owner(0).finish(origin, 7, true, 0, true))
    }

    @Test fun cacheStillCurrentButAReplacedContinuationVisitUsesOriginalDeliveryWithoutAttestation() {
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Forward,
            owner(2).finish(origin, 7, true, 2, true, observationStillCurrent = false))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.RetiredCache,
            owner(2).finish(origin, 7, true, 3, true, observationStillCurrent = false))
    }

    @Test fun existingFailureOrMalformedPayloadIsStillForwardedNotAttested() {
        val receipt = owner(2)
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Forward,
            receipt.finish(origin, 7, true, 3, false))
        assertEquals(MimiOrdinaryGalleryCompletion.Delivery.Ignore,
            receipt.finish(origin, 7, true, 2, true))
    }
}
