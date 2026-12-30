package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiFullCatalogueAdmission
import cn.nynu.campusdemo.feature.cats.MimiSelectedAlbumAdmission

class MimiSelectedAlbumAdmissionTest {
    private val binding = "synthetic-installation"
    private val activeReply = JSONObject("""{"code":"ABC-234","role":"user","status":"active"}""")

    private fun prove(gate: MimiSelectedAlbumAdmission): MimiFullCatalogueAdmission.Registration {
        val witness = MimiFullCatalogueAdmission().registration(binding,true)!!
        gate.observeRegistration(witness)
        gate.confirm(witness,activeReply,"")
        return witness
    }

    @Test fun noFirstPageBeforeExplicitCurrentMemberAndVerifiedBinding() {
        val gate = MimiSelectedAlbumAdmission()
        assertNull(gate.choose("../not-a-member"))
        val before = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("1","cat-a",before,binding))
        prove(gate)
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("1","cat-a",before,binding))
        val selected = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("1","cat-b",selected,binding))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("1","cat-a","999",binding))
        gate.leaveChoice()
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("1","cat-a",selected,binding))
    }

    @Test fun aThenBCanCompleteSeparatelyWithoutDuplicateReadOrCrossSelection() {
        val gate = MimiSelectedAlbumAdmission()
        prove(gate)
        val a = gate.choose("cat-a")!!
        val one = gate.admit("1","cat-a",a,binding) as MimiSelectedAlbumAdmission.Offer.Start
        assertEquals(MimiSelectedAlbumAdmission.Offer.Duplicate,gate.admit("1","cat-a",a,binding))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Busy,gate.admit("2","cat-a",a,binding))
        val b = gate.choose("cat-b")!!
        val two = gate.admit("3","cat-b",b,binding) as MimiSelectedAlbumAdmission.Offer.Start
        assertNotNull(gate.finish(two.ticket,JSONObject("""{"photos":[],"next_cursor":null}"""),"",0L))
        assertTrue(gate.owns(one.ticket))
        assertNull(gate.finish(two.ticket,JSONObject("""{"photos":[],"next_cursor":null}"""),"",0L))
        assertNotNull(gate.finish(one.ticket,JSONObject("""{"photos":[],"next_cursor":null}"""),"",0L))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("4","cat-a",a,binding))
    }

    @Test fun invalidAuthorityAndLastRegistrationCannotChangeOrDoubleSend() {
        val gate = MimiSelectedAlbumAdmission()
        val older = prove(gate)
        val attempt = MimiFullCatalogueAdmission().registration(binding,true)!!
        gate.observeRegistration(attempt)
        gate.confirm(older,activeReply,"")
        gate.confirm(attempt,JSONObject("""{"code":"ABC-234","role":"user","status":"blocked"}"""),"")
        val blocked = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("4","cat-a",blocked,binding))
        prove(gate)
        val staleOwner = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("5","cat-a",staleOwner,"other-binding"))
        val missing = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("6","cat-a",missing,binding))
    }

    @Test fun cancellationRetiresExactRequestWithoutAffectingItsPeer() {
        val gate = MimiSelectedAlbumAdmission()
        prove(gate)
        val a = gate.admit("7","cat-a",gate.choose("cat-a")!!,binding) as MimiSelectedAlbumAdmission.Offer.Start
        val b = gate.admit("8","cat-b",gate.choose("cat-b")!!,binding) as MimiSelectedAlbumAdmission.Offer.Start
        gate.cancel("7","cat-b")
        assertTrue(gate.owns(a.ticket));assertTrue(gate.owns(b.ticket))
        gate.cancel("7","cat-a")
        assertNull(gate.finish(a.ticket,JSONObject("""{"photos":[],"next_cursor":null}"""),"",0L))
        assertNotNull(gate.finish(b.ticket,null,"failed",0L))
        val discardedAuthority = gate.choose("cat-a")!!
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admit("9","cat-a",discardedAuthority,binding))
    }
}
