package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.MimiOldViewerFrame
import cn.nynu.campusdemo.feature.cats.MimiOldViewerPaging
import cn.nynu.campusdemo.feature.cats.MimiOrdinaryLikeCompletion
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto

class MimiOrdinaryLikeCompletionTest {
    private class Page
    private val day = Page()
    private val owner = MimiOldViewerPaging<Page>()
    private val source = PublicAlbum("fixture", listOf(
        PublicAlbumPhoto("first","t1","b1","","cat-ui-1"),
        PublicAlbumPhoto("swiped","t2","b2","","cat-ui-2"),
    ),AlbumPageInfo(true,false,false),"fakepage:1")
    private val view = MimiOldViewerFrame(source.id,source.visit!!,"fakepage:2","first",source.info)
    private fun open(album: PublicAlbum = source, frame: MimiOldViewerFrame = view) {
        owner.offer(day,7,album,"cat-ui-1")
        assertTrue(owner.showViewer(day,7,frame))
    }
    private fun prepare(body: String = """{"photo_id":"swiped"}""") =
        owner.prepareLikeWitness(day,7,source,11,"catLike",body)
    private fun affirmative() = JSONObject().put("liked",true).put("likes",2)
    private fun store(value: MimiOrdinaryLikeCompletion.Observation<Page>, current: PublicAlbum = source,
        page: Page = day, revision: Long = 7, generation: Long? = 11) =
        owner.recordLike(value,page,revision,current,generation)

    @Test fun originalResultFalseAndZeroObservesExactRequestTargetNotOpeningPhoto() {
        open()
        val ticket = prepare()!!
        assertEquals("swiped",ticket.target)
        val reply = JSONObject().put("liked",false).put("likes",0)
        val received = ticket.receive(reply,"")!!
        assertFalse(received.liked)
        assertEquals(0L,received.likes)
        assertTrue(store(received))
        assertNull(ticket.receive(affirmative(),""))
        assertFalse(store(received))
        assertFalse(reply.getBoolean("liked"))
        assertEquals(0,reply.getInt("likes"))
    }

    @Test fun observationRequiresAlreadyConfirmedViewerAndKnownUniqueTarget() {
        assertNull(prepare())
        open()
        for (body in listOf("{}", """{"photo_id":"unseen"}""", """{"photo_id":2}""", """{"photo_id":".."}""",
            "malformed", "x".repeat(4_097))) assertNull(prepare(body))
        val duplicate = source.copy(photos = source.photos + source.photos.last())
        assertNull(owner.prepareLikeWitness(day,7,duplicate,11,"catLike","""{"photo_id":"swiped"}"""))
        assertNull(owner.prepareLikeWitness(day,7,source,null,"catLike","""{"photo_id":"swiped"}"""))
        assertNull(owner.prepareLikeWitness(day,7,source,11,"catGallery","""{"photo_id":"swiped"}"""))
    }

    @Test fun malformedDeniedOrUpgradeConsumeOnlyTheObservation() {
        open()
        val bad = listOf(null, JSONObject(), JSONObject().put("liked","false").put("likes",0),
            affirmative().put("likes","2"),affirmative().put("likes",-1),affirmative().put("likes",2.5),
            affirmative().put("likes",9_007_199_254_740_992L))
        for (data in bad) {
            val ticket = prepare()!!
            assertNull(ticket.receive(data,""))
            assertNull(ticket.receive(affirmative(),""))
        }
        for (error in listOf("blocked","upgrade_required")) {
            val ticket = prepare()!!
            assertNull(ticket.receive(affirmative(),error))
            assertNull(ticket.receive(affirmative(),""))
        }
    }

    @Test fun replyIsRecheckedForLiveSourceExitAndCacheGenerationAndSameMedia() {
        open()
        fun complete() = prepare()!!.receive(affirmative(),"")!!
        assertFalse(store(complete(),page = Page()))
        assertFalse(store(complete(),revision = 8))
        assertFalse(store(complete(),generation = null))
        assertFalse(store(complete(),generation = 12))
        assertFalse(store(complete(),current = source.copy(
            photos = source.photos.map { it.copy(browse = "replaced") })))
        assertFalse(store(complete(),current = source.copy(visit = "fakepage:9")))
        assertTrue(store(complete()))
    }

    @Test fun closeAndReturnEvenWithRecycledFrameCannotAssociateLateCompletion() {
        open()
        val ticket = prepare()!!
        owner.clear()
        val other = source.copy(id = "other", visit = "fakepage:3")
        owner.showArchive(day,7,other)
        open() // Represents re-entry; even a recycled frame string does not restore the prior lease.
        assertFalse(store(ticket.receive(affirmative(),"")!!))
        assertTrue(store(prepare()!!.receive(affirmative(),"")!!))
    }

    @Test fun newerAcceptedResultCannotBeReplacedByLateOlderObservation() {
        open()
        val older = prepare()!!
        val newer = prepare()!!
        assertTrue(store(newer.receive(affirmative(),"")!!))
        assertFalse(store(older.receive(affirmative(),"")!!))
    }
}
