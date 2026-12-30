package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiAlbumCursor
import cn.nynu.campusdemo.feature.cats.MimiFullCatalogueAdmission
import cn.nynu.campusdemo.feature.cats.MimiSelectedAlbumAdmission

class MimiAlbumCursorTest {
    private val binding = "synthetic-installation"

    private fun response(cursor: Any?, revision: String, append: Boolean? = null): JSONObject =
        JSONObject().put("photos", org.json.JSONArray()).put("next_cursor",cursor ?: JSONObject.NULL)
            .put("photo_revision",revision).apply { if (append != null) put("append", append) }

    private fun owner(): MimiSelectedAlbumAdmission = MimiSelectedAlbumAdmission().apply {
        val registration = MimiFullCatalogueAdmission().registration(binding,true)!!
        observeRegistration(registration)
        confirm(registration,JSONObject("""{"status":"active","code":"ABC-234","role":"user"}"""),"")
    }

    private fun startInitial(gate: MimiSelectedAlbumAdmission, album: String, generation: Long) =
        (gate.admit("1",album,gate.choose(album)!!,binding,generation) as MimiSelectedAlbumAdmission.Offer.Start).ticket

    @Test fun opaqueFirstReplyIsTheOnlyCursorAndPagerTicketSource() {
        val gate=owner()
        assertFalse(gate.offerMore("cat-a","14"))
        val first=startInitial(gate,"cat-a",4)
        gate.finish(first,response("z@A=/ next","Rev-Z"),"",4)
        assertFalse(gate.offerMore("cat-b","14"))
        assertTrue(gate.offerMore("cat-a","15"))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admitMore("2","cat-a","16",binding,4))
        val next=(gate.admitMore("2","cat-a","15",binding,4) as MimiSelectedAlbumAdmission.Offer.Start).ticket
        assertEquals("z@A=/ next",next.prior?.before)
        assertEquals("Rev-Z",next.prior?.serverRevision)
        assertEquals(MimiSelectedAlbumAdmission.Offer.Duplicate,gate.admitMore("2","cat-a","15",binding,4))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Busy,gate.admitMore("3","cat-a","15",binding,4))
        gate.finish(next,response(null,"Rev-Z",true),"",4)
        assertFalse(gate.offerMore("cat-a","17"))
    }

    @Test fun appendFalseMayReplaceRevisionAndMalformedIsNotTerminal() {
        val gate=owner()
        val first=startInitial(gate,"cat-a",0)
        val initial=gate.finish(first,response("z-last","Z"),"",0)!!.next as MimiAlbumCursor.Result.More
        assertFalse(MimiAlbumCursor.fromReply(response(123,"Z"),null,0) is MimiAlbumCursor.Result.End)
        assertSame(MimiAlbumCursor.Result.End,MimiAlbumCursor.fromReply(response(null,"Z"),null,0))
        assertSame(MimiAlbumCursor.Result.InvalidContinuation,
            MimiAlbumCursor.fromReply(response(123,"Z"),null,0))
        assertSame(MimiAlbumCursor.Result.InvalidContinuation,
            MimiAlbumCursor.fromReply(response("z-last","Z",true),initial.cursor,0))
        assertSame(MimiAlbumCursor.Result.ContradictoryPage,
            MimiAlbumCursor.fromReply(response("known","new",true),initial.cursor,0))
        assertTrue(gate.offerMore("cat-a","21"))
        val more=(gate.admitMore("2","cat-a","21",binding,0) as MimiSelectedAlbumAdmission.Offer.Start).ticket
        assertFalse(gate.finish(more,response("A-first","A",false),"",0)!!.invalidReply)
        assertTrue(gate.offerMore("cat-a","22"))
        val afterReset=(gate.admitMore("3","cat-a","22",binding,0) as MimiSelectedAlbumAdmission.Offer.Start).ticket
        assertEquals("A-first",afterReset.prior?.before)
        assertEquals("A",afterReset.prior?.serverRevision)
    }

    @Test fun onlyExplicitEmptyRemovedAlbumCanResetToAnUnversionedTerminal() {
        val prior = (MimiAlbumCursor.fromReply(response("old","old.revision"),null,0) as MimiAlbumCursor.Result.More).cursor
        val removed = response(null,"",false).put("total",0)
        assertSame(MimiAlbumCursor.Result.End,MimiAlbumCursor.fromReply(removed,prior,0))
        val withPhoto = response(null,"",false).put("total",1)
            .put("photos",org.json.JSONArray().put(JSONObject().put("photo_id","fixture")))
        assertSame(MimiAlbumCursor.Result.ContradictoryPage,MimiAlbumCursor.fromReply(withPhoto,prior,0))
        val withMore = response("not-terminal","",false).put("total",0)
        assertSame(MimiAlbumCursor.Result.ContradictoryPage,MimiAlbumCursor.fromReply(withMore,prior,0))
        val unknown = response(null,"",false).put("total",0).apply { remove("photo_revision") }
        assertSame(MimiAlbumCursor.Result.ContradictoryPage,MimiAlbumCursor.fromReply(unknown,prior,0))
    }

    @Test fun oldReaderAndClearAndAChangedIdentityCannotRecreateAuthority() {
        val gate=owner()
        val first=startInitial(gate,"cat-a",3)
        gate.invalidateCursor("cat-a")
        assertNotNull(gate.finish(first,response("late-cursor","r"),"",3))
        assertFalse(gate.offerMore("cat-a","6"))
        val one=startInitial(gate,"cat-a",4)
        gate.finish(one,response("cursor-before-clear","r"),"",4)
        assertTrue(gate.offerMore("cat-a","7"))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admitMore("9","cat-a","7",binding,5))
        assertFalse(gate.offerMore("cat-a","8"))
        val stale=startInitial(gate,"cat-a",5)
        assertTrue(gate.finish(stale,response("late-after-clear","r"),"",6)!!.staleGeneration)
        val two=startInitial(gate,"cat-a",6)
        gate.finish(two,response("cursor-before-identity","r"),"",6)
        assertTrue(gate.offerMore("cat-a","9"))
        assertEquals(MimiSelectedAlbumAdmission.Offer.Unavailable,gate.admitMore("10","cat-a","9","new-binding",6))
        assertFalse(gate.offerMore("cat-a","10"))
    }

    @Test fun deniedOrClearedRequestCannotActivateTheNextPageAfterItCompletes() {
        val gate=owner()
        gate.finish(startInitial(gate,"cat-a",0),response("initial","r"),"",0)
        assertTrue(gate.offerMore("cat-a","2"))
        val typed=(gate.admitMore("2","cat-a","2",binding,0) as MimiSelectedAlbumAdmission.Offer.Start).ticket
        assertNotNull(gate.finish(typed,null,"upgrade_required",0))
        assertFalse(gate.offerMore("cat-a","3"))
        val other=owner()
        val initial=startInitial(other,"cat-a",0)
        other.clearAlbumCache()
        assertFalse(other.owns(initial))
        assertNull(other.finish(initial,response("too-late","r"),"",0))
        assertFalse(other.offerMore("cat-a","3"))
    }
}
