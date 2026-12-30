package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.MimiAdminActionObservation
import cn.nynu.campusdemo.feature.cats.MimiOldViewerPaging
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto

class MimiAdminActionObservationTest {
    private class Page
    private val day = Page()
    private val replacement = Page()
    private val albumId = "fixture-album"
    private val visit = "docscope:1"
    private val viewer = MimiOldViewerPaging.Visit(albumId, visit, "docscope:2")
    private val photos = listOf(
        PublicAlbumPhoto("first", "t1", "b1", "", "cat-ui-1"),
        PublicAlbumPhoto("swiped", "t2", "b2", "", "cat-ui-2"),
    )
    private val owner = MimiAdminActionObservation<Page>()

    private fun album(photos: List<PublicAlbumPhoto> = this.photos, id: String = albumId,
                      visit: String? = this.visit): PublicAlbum =
        PublicAlbum(id, photos, AlbumPageInfo(hasMore = false, busy = false, retryable = false), visit)

    private fun target(source: Page = day, revision: Long = 7, generation: Long = 11,
                       album: PublicAlbum = album(), viewer: MimiOldViewerPaging.Visit = this.viewer) =
        MimiAdminActionObservation.Target(source, revision, generation, album, viewer)

    private fun deleteBody(photoId: String = "swiped", catId: String? = null): String {
        val body = JSONObject().put("token", "synthetic-device-binding").put("photo_id", photoId)
        if (catId != null) body.put("cat_id", catId)
        return body.toString()
    }

    private fun prepare(body: String = deleteBody(), target: MimiAdminActionObservation.Target<Page>? = target(),
                        operation: String = "catDelete") =
        owner.prepare(operation, body, target)

    private fun detachBody(photoId: String = "swiped", catId: String = albumId) = deleteBody(photoId, catId)

    private fun confirmed(request: MimiAdminActionObservation.Request<Page>, data: JSONObject) =
        request.receive(data, "")

    @Test fun wholeDeleteBindsTheRequestedSwipedPhotoNotTheOpenedPhoto() {
        val request = prepare()!!
        assertEquals(MimiAdminActionObservation.Kind.DELETE_PHOTO, request.kind)
        assertEquals("swiped", request.photoId)
        val event = request.receive(JSONObject().put("deleted", true), "")!!
        assertEquals(MimiAdminActionObservation.Kind.DELETE_PHOTO, event.kind)
        assertEquals("swiped", event.photoId)
        assertEquals(day, event.source)
        assertEquals(7L, event.revision)
        assertEquals(11L, event.generation)
        assertEquals(albumId, event.album)
        assertEquals(visit, event.visit)
        assertEquals("docscope:2", event.viewer)
        assertTrue(owner.confirm(event, target()))
        assertFalse(owner.confirm(event, target()))
    }

    @Test fun deletedAndRemovedFollowJavascriptTruthinessNotStrictBooleans() {
        for (value in listOf<Any>(true, 1, 1L, 0.5, "ok", JSONObject().put("x", 1))) {
            val local = MimiAdminActionObservation<Page>()
            val request = local.prepare("catDelete", deleteBody(), target())!!
            val event = request.receive(JSONObject().put("deleted", value), "")
            assertNotNull("truthy deleted=$value", event)
            assertTrue(local.confirm(event!!, target()))
        }
        for (value in listOf<Any>(false, 0, 0.0, "", JSONObject.NULL)) {
            val local = MimiAdminActionObservation<Page>()
            val request = local.prepare("catDelete", deleteBody(), target())!!
            assertNull("falsy deleted=$value", request.receive(JSONObject().put("deleted", value), ""))
        }
        val local = MimiAdminActionObservation<Page>()
        val request = local.prepare("catDelete", detachBody(), target())!!
        val detach = request.receive(JSONObject().put("removed", "yes"), "")
        assertNotNull(detach)
        assertTrue(local.confirm(detach!!, target()))
    }

    @Test fun detachRequiresRemovedTruthyAndCatIdEqualToTheCurrentAlbum() {
        val request = prepare(detachBody())!!
        assertEquals(MimiAdminActionObservation.Kind.DETACH_FROM_ALBUM, request.kind)
        assertEquals("swiped", request.photoId)
        val event = request.receive(JSONObject().put("removed", true), "")!!
        assertEquals(MimiAdminActionObservation.Kind.DETACH_FROM_ALBUM, event.kind)
        assertTrue(owner.confirm(event, target()))

        val wrongField = MimiAdminActionObservation<Page>()
        val wrongFieldTicket = wrongField.prepare("catDelete", detachBody(), target())!!
        assertNull("detach must not accept deleted", wrongFieldTicket.receive(JSONObject().put("deleted", true), ""))
        val wrongField2 = MimiAdminActionObservation<Page>()
        val wrongFieldTicket2 = wrongField2.prepare("catDelete", deleteBody(), target())!!
        assertNull("whole delete must not accept removed", wrongFieldTicket2.receive(JSONObject().put("removed", true), ""))
        assertNull(prepare(detachBody(catId = "other-album")))
        assertNull(prepare("""{"token":"synthetic-device-binding","photo_id":"swiped","cat_id":2}"""))
        assertNull(prepare("""{"token":"synthetic-device-binding","photo_id":"swiped","cat_id":null}"""))
        assertNull(prepare("""{"token":"synthetic-device-binding","photo_id":"swiped","cat_id":""}"""))
    }

    @Test fun nonWhitelistedOperationsAndForgedBodiesAreNeverObserved() {
        for (operation in listOf("catLike", "catAdmin", "catNote", "catGallery", "catDelete ", "CATDELETE", "")) {
            assertNull(operation, prepare(operation = operation))
        }
        val badBodies = listOf(
            "", "malformed", "[]", "{}", "\"text\"",
            """{"photo_id":2}""", """{"photo_id":null}""", """{"photo_id":""}""", """{"photo_id":".."}""",
            """{"photo_id":"a/b"}""", """{"photo_id":"missing"}""",
            """{"photo_id":"swiped","cat_id":"other-album"}""",
            """{"photo_id":"swiped","pad":"${"x".repeat(4_100)}"}""",
        )
        for (body in badBodies) assertNull(body.take(60), prepare(body))
        assertNull(prepare(target = null))

        assertNull("album without visit", prepare(target = target(album = album(visit = null))))
        assertNull("viewer for another album", prepare(target = target(
            viewer = MimiOldViewerPaging.Visit("other-album", visit, "docscope:2"))))
        assertNull("viewer with another visit", prepare(target = target(
            viewer = MimiOldViewerPaging.Visit(albumId, "docscope:9", "docscope:2"))))
        assertNull("malformed viewer id", prepare(target = target(
            viewer = MimiOldViewerPaging.Visit(albumId, visit, "short:1"))))
        assertNull("album without target photo", prepare(
            target = target(album = album(photos = listOf(photos.first())))))
        assertNull("duplicate photo ids", prepare(
            target = target(album = album(photos = photos + photos.last()))))
        assertNull("other album with same viewer", prepare(target = target(album = album(id = "other"))))
        val huge = List(4_097) { PublicAlbumPhoto("p$it", "t$it", "b$it", "", "") }
        assertNull("oversized album", prepare(target = target(album = album(photos = huge))))

        assertNotNull("invalid offers must not consume the observer", prepare())
    }

    @Test fun errorOrUnconfirmedReplyConsumesTheOnlyObservation() {
        for (error in listOf("blocked", "upgrade_required", "服务暂不可用，请稍后重试")) {
            val local = MimiAdminActionObservation<Page>()
            val ticket = local.prepare("catDelete", deleteBody(), target())!!
            assertNull(ticket.receive(JSONObject().put("deleted", true), error))
            assertNull(ticket.receive(JSONObject().put("deleted", true), ""))
        }
        val badReplies = listOf(
            null, JSONObject(), JSONObject().put("deleted", false), JSONObject().put("deleted", 0),
            JSONObject().put("deleted", ""), JSONObject().put("deleted", JSONObject.NULL),
            JSONObject().put("removed", true), JSONObject().put("ok", true),
        )
        for (data in badReplies) {
            val local = MimiAdminActionObservation<Page>()
            val ticket = local.prepare("catDelete", deleteBody(), target())!!
            assertNull("bad reply=$data", ticket.receive(data, ""))
            assertNull("second reply must stay consumed", ticket.receive(JSONObject().put("deleted", true), ""))
            // A hand-built confirmation for the same fields is not an issued observation.
            val forged = MimiAdminActionObservation.Confirmed(ticket.serial,
                MimiAdminActionObservation.Kind.DELETE_PHOTO, day, 7, 11, albumId, visit,
                "docscope:2", "swiped", ticket)
            assertFalse("no issued confirmation", local.confirm(forged, target()))
        }
    }

    @Test fun confirmationRequiresUnchangedSourceRevisionGenerationViewerAlbumVisitAndMedia() {
        fun event(local: MimiAdminActionObservation<Page> = owner): MimiAdminActionObservation.Confirmed<Page> {
            val ticket = local.prepare("catDelete", deleteBody(), target())!!
            return ticket.receive(JSONObject().put("deleted", true), "")!!
        }
        val replacementMedia = photos.map { if (it.id == "swiped") it.copy(thumbnail = "t2b") else it }
        val replacementDerivative = photos.map { if (it.id == "swiped") it.copy(browse = "b2b") else it }
        val cases = listOf(
            null,
            target(source = replacement),
            target(revision = 8),
            target(generation = 12),
            target(album = album(id = "other")),
            target(album = album(visit = "docscope:9")),
            target(viewer = MimiOldViewerPaging.Visit(albumId, visit, "docscope:3")),
            target(viewer = MimiOldViewerPaging.Visit(albumId, "docscope:9", "docscope:2")),
            target(album = album(photos = listOf(photos.first()))),
            target(album = album(photos = replacementMedia)),
            target(album = album(photos = replacementDerivative)),
            target(album = album(photos = photos + photos.last())),
        )
        for (current in cases) {
            val local = MimiAdminActionObservation<Page>()
            val confirmed = event(local)
            assertFalse("current=$current", local.confirm(confirmed, current))
            assertTrue("one bad check must not consume the ticket", local.confirm(confirmed, target()))
            assertFalse("already confirmed", local.confirm(confirmed, target()))
        }
    }

    @Test fun lateOrSupersededObservationsCannotConfirmOrReplaceANewerOne() {
        val first = prepare(deleteBody("first"))!!
        val firstEvent = first.receive(JSONObject().put("deleted", true), "")!!
        val second = prepare(deleteBody("swiped"))!!
        assertTrue(second.serial > first.serial)
        assertFalse("older in-flight result is superseded", owner.confirm(firstEvent, target()))
        val secondEvent = second.receive(JSONObject().put("deleted", true), "")!!
        assertTrue(owner.confirm(secondEvent, target()))
        assertFalse("older confirmed result cannot be replayed", owner.confirm(firstEvent, target()))
        assertFalse("newer result cannot be replayed", owner.confirm(secondEvent, target()))

        val retired = prepare(deleteBody("first"))!!
        owner.retire()
        val retiredEvent = retired.receive(JSONObject().put("deleted", true), "")!!
        assertFalse("retired ticket cannot confirm", owner.confirm(retiredEvent, target()))
        val next = prepare(detachBody())!!
        val nextEvent = next.receive(JSONObject().put("removed", true), "")!!
        assertTrue(owner.confirm(nextEvent, target()))
    }

    @Test fun observerKeepsNoPrivateCopyAndNeverMutatesCallerInputs() {
        val album = album()
        val beforePhotos = album.photos.map { it.copy() }
        val albumBefore = album.copy()
        val body = JSONObject(deleteBody())
        val bodyBefore = body.toString()
        val ticket = owner.prepare("catDelete", bodyBefore, target(album = album))!!
        val reply = JSONObject().put("deleted", true).put("note", "synthetic")
        val replyBefore = reply.toString()
        val event = ticket.receive(reply, "")!!
        assertTrue(owner.confirm(event, target(album = albumBefore)))
        assertEquals(bodyBefore, body.toString())
        assertEquals(replyBefore, reply.toString())
        assertEquals(beforePhotos, album.photos)
        assertEquals(albumBefore, album)
        assertFalse("confirmed event must not carry the credential body", event.toString().contains("synthetic-device-binding"))

        val independent = MimiAdminActionObservation<Page>()
        val localTicket = independent.prepare("catDelete", deleteBody(), target())!!
        val localEvent = localTicket.receive(JSONObject().put("deleted", true), "")!!
        owner.retire()
        assertTrue("retiring another owner must not affect this one", independent.confirm(localEvent, target()))
        assertFalse("owners do not share pending tickets", owner.confirm(localEvent, target()))
    }
}
