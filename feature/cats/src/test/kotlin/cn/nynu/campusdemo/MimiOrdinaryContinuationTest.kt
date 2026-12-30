package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.CatAlbumPager
import cn.nynu.campusdemo.feature.cats.MimiFirstGalleryReply
import cn.nynu.campusdemo.feature.cats.MimiOrdinaryContinuation
import cn.nynu.campusdemo.feature.cats.PublicAlbum

class MimiOrdinaryContinuationTest {
    private data class Page(val reused: Int)
    private val source = Page(1)
    private val replacement = Page(1)
    private val work = MimiOrdinaryContinuation()
    private val pager = CatAlbumPager<Page> {}
    private val wire = MimiOrdinaryContinuation.Wire("fixture-album","fixture-cursor","fixture-revision")

    private fun show(origin: Page = source, epoch: Long = 8, visit: String = "fixturex:1") {
        pager.present(origin,epoch,PublicAlbum(wire.album, emptyList(), AlbumPageInfo(true,false,false),visit),null)
    }

    private fun claim(visit: String = "fixturex:1"): CatAlbumPager.Ticket {
        show(visit = visit)
        val ticket = pager.request(source, 8, wire.album, null)!!
        assertNull(pager.claimedFor(source,8,wire.album,ticket.sequence))
        assertTrue(pager.claim(source,8,wire.album,ticket.sequence,visit))
        assertSame(ticket,pager.claimedFor(source,8,wire.album,ticket.sequence))
        return ticket
    }

    @Test fun sameAlreadyClaimedRequestConsumesTheActualWirePredecessorOnlyOnce() {
        val ticket = claim()
        work.offer("17",ticket,4)
        assertNull(work.take("18",wire,4) { pager.ownsClaim(source,8,it) })
        val received = work.take("17",wire,4) { pager.ownsClaim(source,8,it) }!!
        assertSame(ticket,received.ticket)
        assertEquals(wire,received.predecessor)
        assertEquals(4L,received.cacheGeneration)
        work.offer("99",ticket,4)
        assertNull(work.take("99",wire,4) { pager.ownsClaim(source,8,it) })
        assertNull(work.take("17",wire,4) { pager.ownsClaim(source,8,it) })
    }

    @Test fun wrongAlbumAndMissingCacheEvidenceCannotLaterBePresentedForTheSameId() {
        val ticket = claim()
        work.offer("17",ticket,4)
        assertNull(work.take("17",wire.copy(album="changed"),4) { true })
        assertNull(work.take("17",wire,4) { true })
        pager.finish(ticket)
        work.offer("18",claim(),4)
        assertNull(work.take("18",wire,null) { true })
        assertNull(work.take("18",wire,4) { true })
    }

    @Test fun replacementDocumentExitAndRepeatVisitCannotReuseAPriorClaim() {
        val old = claim()
        work.offer("17",old,0)
        assertFalse(pager.ownsClaim(replacement,8,old))
        assertFalse(pager.ownsClaim(source,9,old))
        show(visit="fixturex:2")
        val current = claim("fixturex:2")
        assertNull(work.take("17",wire,0) { pager.ownsClaim(source,8,it) })
        work.offer("18",current,0)
        work.retire(old.sequence)
        assertEquals(current,work.take("18",wire,0) { pager.ownsClaim(source,8,it) }?.ticket)
    }

    @Test fun onlyTheExistingTwelveRowOriginalPacketShapeHasAnObservablePredecessor() {
        fun packet(before: String, revision: String, limit: Int = 12): String = org.json.JSONObject()
            .put("cat_id",wire.album).put("limit",limit).put("before",before).put("revision",revision).toString()
        assertEquals(wire,MimiFirstGalleryReply.existingContinuation(packet(wire.before,wire.revision)))
        assertNull(MimiFirstGalleryReply.existingContinuation(packet(wire.before,wire.revision,6)))
        assertNull(MimiFirstGalleryReply.existingContinuation(packet("",wire.revision)))
        assertNull(MimiFirstGalleryReply.existingContinuation(packet(wire.before,"bad\nline")))
    }
}
