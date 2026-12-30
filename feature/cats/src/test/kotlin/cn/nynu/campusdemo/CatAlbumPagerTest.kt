package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.CatAlbumPager
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.canRequestPage

class CatAlbumPagerTest {
    private val source = Any()
    private var view: PublicAlbum? = null
    private val pager = CatAlbumPager<Any> { view = it }

    private fun album(id: String = "fixture-album", vararg ids: String = arrayOf("a", "b"),
                      busy: Boolean = false, more: Boolean = true, retry: Boolean = false,
                      visit: String = "fixture1:1"): PublicAlbum {
        val rows = ids.map { PublicAlbumPhoto(it, "fixture-thumb", "", "", "") }
        return PublicAlbum(id, rows, AlbumPageInfo(more, busy, retry),visit)
    }

    @Test fun consumeOnlyTheCurrentActivityAndScopeTicketExactlyOnce() {
        val current = album()
        pager.present(source,1,current,null)
        val ticket = pager.request(source,1,current.id,null)!!
        assertFalse(pager.claim(Any(),1,ticket.album,ticket.sequence,ticket.visit))
        assertFalse(pager.claim(source,2,ticket.album,ticket.sequence,ticket.visit))
        assertFalse(pager.claim(source,1,"foreign",ticket.sequence,ticket.visit))
        assertFalse(pager.claim(source,1,ticket.album,ticket.sequence,"foreign:1"))
        assertTrue(pager.claim(source,1,ticket.album,ticket.sequence,ticket.visit))
        assertFalse(pager.claim(source,1,ticket.album,ticket.sequence,ticket.visit))
        assertTrue(view!!.info.busy)
    }

    @Test fun ageOutBeforeJavaScriptAndRetryWithoutClaimingExpiredOrClearedTickets() {
        val current = album()
        pager.present(source,1,current,null)
        val old = pager.request(source,1,current.id,null)!!
        pager.finish(old)
        val retry = pager.request(source,1,current.id,null)!!
        assertFalse(pager.claim(source,1,old.album,old.sequence,old.visit))
        assertTrue(pager.claim(source,1,retry.album,retry.sequence,retry.visit))
        pager.clear()
        assertFalse(pager.claim(source,1,retry.album,retry.sequence,retry.visit))
    }

    @Test fun newVisitOfSameAlbumCannotUseTheOldTicketEvenIfInterimSnapshotWasCoalesced() {
        val first = album()
        pager.present(source,1,first,null)
        val old = pager.request(source,1,first.id,null)!!
        val next = first.copy(visit = "fixture1:3")
        pager.present(source,1,next,null)
        val fresh = pager.request(source,1,next.id,null)!!
        assertFalse(pager.claim(source,1,old.album,old.sequence,old.visit))
        assertFalse(pager.claim(source,1,fresh.album,fresh.sequence,old.visit))
        assertTrue(pager.claim(source,1,fresh.album,fresh.sequence,fresh.visit))
        pager.finish(old)
        assertTrue(view!!.info.busy)
    }

    @Test fun gridAndViewerClaimExactlyOneTicketAndDisplayTheSameLoadingState() {
        val page = album()
        pager.present(source, 1, page, null)
        assertNull(pager.request(source, 1, page.id, "a"))
        val ticket = pager.request(source, 1, page.id, "b")!!
        assertTrue(view!!.info.busy)
        assertFalse(view!!.canRequestPage())
        assertFalse(view!!.canRequestPage("b"))
        assertNull(pager.request(source, 1, page.id, null))
        assertNull(pager.request(source, 1, page.id, "b"))
        val more = album("fixture-album", "a", "b", "c", more = false)
        pager.present(source, 1, more, ticket.sequence)
        assertSame(more, view)
        assertNull(pager.request(source, 1, page.id, "c"))
    }

    @Test fun aLateSnapshotAndCompletionCannotReleaseTheNewVisibleAlbumTicket() {
        val page = album()
        pager.present(source, 1, page, null)
        val old = pager.request(source, 1, page.id, null)!!
        val newSource = Any()
        val newPage = album("second", "x")
        pager.present(newSource, 2, newPage, null)
        assertNull(pager.request(source, 1, page.id, "b"))
        val current = pager.request(newSource, 2, newPage.id, "x")!!
        pager.finish(old)
        pager.present(newSource, 2, newPage, old.sequence)
        assertTrue(view!!.info.busy)
        pager.finish(current)
        assertSame(newPage, view)
    }

    @Test fun immediateRefusalAndTimeoutAreRetriableWithoutAutomaticRequests() {
        val page = album()
        pager.present(source, 1, page, null)
        val rejected = pager.request(source, 1, page.id, null)!!
        pager.finish(rejected)
        assertTrue(view!!.canRequestPage())
        val timedOut = pager.request(source, 1, page.id, null)!!
        pager.finish(timedOut)
        val retry = pager.request(source, 1, page.id, null)!!
        assertTrue(retry.sequence > timedOut.sequence)
        pager.finish(timedOut)
        assertTrue(view!!.info.busy)
    }

    @Test fun navigatingAwayAndReopeningTheSameAlbumNeverReusesATicket() {
        val page = album()
        pager.present(source, 1, page, null)
        val old = pager.request(source, 1, page.id, null)!!
        pager.present(source, 1, null, null)
        assertNull(view)
        pager.present(source, 1, page, old.sequence)
        val current = pager.request(source, 1, page.id, null)!!
        assertNotEquals(old, current)
        pager.clear()
        pager.finish(current)
        assertNull(view)
        assertNull(pager.request(source, 1, page.id, null))
    }

    @Test fun emptyAlbumRetryCanStartFromGridButNeverFromAnObsoleteViewerPhoto() {
        val page = PublicAlbum("empty", emptyList(), AlbumPageInfo(false, false, true),"fixture1:1")
        pager.present(source, 1, page, null)
        assertNull(pager.request(source, 1, page.id, "old"))
        assertNotNull(pager.request(source, 1, page.id, null))
        pager.present(source, 1, page.copy(info = page.info.copy(busy = true)), 1)
        assertNull(pager.request(source, 1, page.id, null))
    }
}
