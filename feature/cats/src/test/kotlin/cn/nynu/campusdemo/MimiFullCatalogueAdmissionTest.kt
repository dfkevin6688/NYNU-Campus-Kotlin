package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiFullCatalogueAdmission

class MimiFullCatalogueAdmissionTest {
    private val wellFormed = JSONObject("""{"code":"ABC-234","role":"user","status":"active"}""")

    @Test fun noStartBeforeRealSuccessOrAfterAnyUnconfirmedReply() {
        val admit = MimiFullCatalogueAdmission()
        val binding = "synthetic-current-install"
        assertNull(admit.registration(binding, false))
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        val trial = admit.registration(binding, true)!!
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        admit.confirm(trial,JSONObject("""{"role":"user"}"""),"")
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        for (response in listOf(JSONObject("""{"code":"ABC-234","role":"user","status":"blocked"}"""),
            JSONObject("""{"code":"ABC-234","role":"unexpected","status":"active"}"""),null)) {
            admit.confirm(admit.registration(binding,true)!!,response,"")
            assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        }
        admit.confirm(admit.registration(binding,true)!!,wellFormed,"upgrade_required")
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
    }

    @Test fun confirmedSameBindingCanUseOnlyOneReadAndNeverDuplicate() {
        val admit = MimiFullCatalogueAdmission()
        val binding = "synthetic-one"
        admit.confirm(admit.registration(binding,true)!!,wellFormed,"")
        val started = admit.admit("1",binding) as MimiFullCatalogueAdmission.Offer.Start
        assertEquals(MimiFullCatalogueAdmission.Offer.Duplicate,admit.admit("1",binding))
        assertEquals(MimiFullCatalogueAdmission.Offer.Busy,admit.admit("2",binding))
        assertTrue(admit.owns(started.ticket))
        assertTrue(admit.finish(started.ticket))
        assertFalse(admit.finish(started.ticket))
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("2",binding))
    }

    @Test fun lateRegistrationOrCompletionCannotCrossRetiredPageOrRotatedBinding() {
        val admit = MimiFullCatalogueAdmission()
        val binding = "synthetic-original"
        val stale = admit.registration(binding,true)!!
        admit.revoke()
        admit.confirm(stale,wellFormed,"")
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        admit.confirm(admit.registration(binding,true)!!,wellFormed,"")
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1","synthetic-rotated"))
        assertEquals(MimiFullCatalogueAdmission.Offer.Unavailable,admit.admit("1",binding))
        admit.confirm(admit.registration(binding,true)!!,wellFormed,"")
        val active = admit.admit("2",binding) as MimiFullCatalogueAdmission.Offer.Start
        assertSame(active.ticket,admit.revoke())
        assertFalse(admit.owns(active.ticket))
        assertFalse(admit.finish(active.ticket))
    }

    @Test fun unqueuedTransportDoesNotBecomeAnAcceptedRead() {
        val admit = MimiFullCatalogueAdmission()
        val binding = "synthetic-one"
        admit.confirm(admit.registration(binding,true)!!,wellFormed,"")
        val first = admit.admit("1",binding) as MimiFullCatalogueAdmission.Offer.Start
        admit.discard(first.ticket)
        assertFalse(admit.owns(first.ticket))
        val fresh = admit.admit("2",binding) as MimiFullCatalogueAdmission.Offer.Start
        assertNotSame(first.ticket,fresh.ticket)
        assertTrue(admit.owns(fresh.ticket))
    }
}
