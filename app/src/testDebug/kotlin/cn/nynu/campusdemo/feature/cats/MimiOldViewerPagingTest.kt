package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.CatAlbumPager
import cn.nynu.campusdemo.feature.cats.MimiOldViewerFrame
import cn.nynu.campusdemo.feature.cats.MimiOldViewerPaging
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.readMimiOldViewerFrame

class MimiOldViewerPagingTest {
    private data class Document(val oldId: Int)
    private val source = Document(1)
    private val replacement = Document(1)
    private val gate = MimiOldViewerPaging<Document>()
    private val openAction = "cat-ui-3"
    private val album = PublicAlbum("fixture-album", listOf(
        PublicAlbumPhoto("first","thumb","preview","caption",openAction),
    ),AlbumPageInfo(true,false,false),"docscope:1")
    private val frame = MimiOldViewerFrame(album.id,album.visit!!,"docscope:2","first",album.info)

    @Test fun visibleFrameCannotOpenItsOwnAuthorityAndRequiresTheExactNativePhoto() {
        assertFalse(gate.showViewer(source,7,frame))
        gate.offer(source,7,album,"cat-ui-4")
        assertFalse(gate.showViewer(source,7,frame))
        gate.offer(source,7,album,openAction)
        assertFalse(gate.showViewer(source,7,frame.copy(openedPhoto="other")))
        gate.offer(source,7,album,openAction)
        assertFalse(gate.showViewer(replacement,7,frame))
        gate.offer(source,7,album,openAction)
        assertFalse(gate.showViewer(source,8,frame))
    }

    @Test fun sameNativeDetailCanConfirmThenShareTheExistingPagerOnlyOnce() {
        val pager = CatAlbumPager<Document> {}
        gate.offer(source,7,album,openAction)
        gate.showArchive(source,7,album)
        assertTrue(gate.showViewer(source,7,frame))
        val live = gate.current(source,7,album.id)!!
        assertEquals(frame.visit,live.visit)
        pager.present(source,7,album.copy(info=frame.info),null)
        val winner = pager.request(source,7,album.id,null)!!
        assertTrue(pager.claim(source,7,album.id,winner.sequence,live.visit))
        assertNull(pager.request(source,7,album.id,null))
        assertFalse(pager.claim(source,7,album.id,winner.sequence,live.visit))
        pager.finish(winner)
        assertFalse(pager.ownsClaim(source,7,winner))
    }

    @Test fun closingOldViewerAndReturningToSameArchiveDoesNotRecognizeAnOldSheetOrTicket() {
        val pager = CatAlbumPager<Document> {}
        gate.offer(source,7,album,openAction)
        assertTrue(gate.showViewer(source,7,frame))
        pager.present(source,7,album,null)
        val ticket = pager.request(source,7,album.id,null)!!
        assertTrue(pager.claim(source,7,album.id,ticket.sequence,frame.visit))
        val other = album.copy(id="fixture-other",visit="docscope:3")
        gate.showArchive(source,7,other)
        pager.present(source,7,other,null)
        val reopened = album.copy(visit="docscope:4")
        gate.showArchive(source,7,reopened)
        pager.present(source,7,reopened,null)
        assertNull(gate.current(source,7,album.id))
        assertFalse(pager.ownsClaim(source,7,ticket))
        assertFalse(gate.showViewer(source,7,frame))
        gate.offer(source,7,reopened,openAction)
        assertTrue(gate.showViewer(source,7,frame.copy(visit="docscope:4",viewer="docscope:5")))
    }

    @Test fun replacingTheViewerModalNeedsAnActualNewNativeOpening() {
        gate.offer(source,7,album,openAction)
        assertTrue(gate.showViewer(source,7,frame))
        assertFalse(gate.showViewer(source,7,frame.copy(viewer="docscope:6")))
        assertNull(gate.current(source,7,album.id))
        assertFalse(gate.showViewer(source,7,frame))
    }

    @Test fun displayFrameUsesActualShapeAndNeverParsesACursorOrAccessRole() {
        val json = JSONObject().put("album",frame.album).put("visit",frame.visit).put("viewer",frame.viewer)
            .put("openedPhoto",frame.openedPhoto).put("hasMore",true).put("busy",false).put("retry",false)
        assertEquals(frame,readMimiOldViewerFrame(json))
        assertNull(readMimiOldViewerFrame(json.put("openedPhoto","../other")))
        assertNull(readMimiOldViewerFrame(json.put("openedPhoto","first").put("hasMore","true")))
    }

    @Test fun archiveWithoutValidVisitCannotBackTheOldViewer() {
        gate.offer(source,7,album.copy(visit = null),openAction)
        assertFalse(gate.showViewer(source,7,frame))
        assertNull(gate.current(source,7,album.id))
        gate.offer(source,7,album.copy(visit = "bogus"),openAction)
        assertFalse(gate.showViewer(source,7,frame))
        assertNull(gate.current(source,7,album.id))
    }

    @Test fun duplicateDetailSnapshotBeforeViewerKeepsTheNativeOpening() {
        gate.offer(source,7,album,openAction)
        gate.showArchive(source,7,album)
        assertTrue(gate.showViewer(source,7,frame))
        assertEquals(frame.visit,gate.current(source,7,album.id)?.visit)
        gate.showArchive(source,7,album)
        assertNull(gate.current(source,7,album.id))
    }

    @Test fun anotherVisitFrameCannotReuseTheConfirmedOpening() {
        gate.offer(source,7,album,openAction)
        assertFalse(gate.showViewer(source,7,frame.copy(visit = "docscope:9")))
        gate.offer(source,7,album,openAction)
        assertTrue(gate.showViewer(source,7,frame))
        assertFalse(gate.showViewer(source,7,frame.copy(viewer = "docscope:5")))
        assertNull(gate.current(source,7,album.id))
        assertNull(gate.current(source,7,"other-album"))
    }
}
