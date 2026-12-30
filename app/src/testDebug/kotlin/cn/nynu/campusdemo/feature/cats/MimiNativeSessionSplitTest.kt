package cn.nynu.campusdemo.feature.cats

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.CatSummary
import cn.nynu.campusdemo.feature.cats.MimiCatalogueBasis
import cn.nynu.campusdemo.feature.cats.MimiDirectAlbum
import cn.nynu.campusdemo.feature.cats.MimiNativeMedia
import cn.nynu.campusdemo.feature.cats.MimiNativeOperation
import cn.nynu.campusdemo.feature.cats.MimiNativePanelTarget
import cn.nynu.campusdemo.feature.cats.MimiNativeReply
import cn.nynu.campusdemo.feature.cats.MimiNativeSession
import cn.nynu.campusdemo.feature.cats.MimiNativeSessionStore
import cn.nynu.campusdemo.feature.cats.MimiPanelCat
import cn.nynu.campusdemo.feature.cats.MimiPanelReceipt
import cn.nynu.campusdemo.feature.cats.MimiPublicSighting
import cn.nynu.campusdemo.feature.cats.MimiReceiptEffect
import cn.nynu.campusdemo.feature.cats.MimiSightingsArea
import cn.nynu.campusdemo.feature.cats.MimiSightingsProjection
import cn.nynu.campusdemo.feature.cats.MimiTapAction
import cn.nynu.campusdemo.feature.cats.MimiViewerFeature
import cn.nynu.campusdemo.feature.cats.MimiViewerLike
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.PublicAlbumSelection
import cn.nynu.campusdemo.feature.cats.mimiSessionListData
import cn.nynu.campusdemo.feature.cats.mimiSessionDetailPage
import cn.nynu.campusdemo.feature.cats.mimiPanelCat
import cn.nynu.campusdemo.feature.cats.mimiSessionWithSightings
import cn.nynu.campusdemo.feature.cats.mimiTapAction
import cn.nynu.campusdemo.feature.cats.mimiViewerFeatureTarget
import cn.nynu.campusdemo.feature.cats.mimiPanelTargetAllowed

private suspend fun await(message: String, condition: () -> Boolean) {
    try {
        withTimeout(5000) { while (!condition()) delay(2) }
    } catch (timeout: TimeoutCancellationException) {
        throw AssertionError("Timed out: $message", timeout)
    }
}

/**
 * Synthetic JVM regression for the split [MimiNativeSession]: fake storage, controllable
 * transport and replayable replies. No Android context, network, database or real account.
 */
class MimiNativeSessionSplitTest {
    private val host = "https://example.invalid/nynu"
    private val media = MimiNativeMedia(host)
    private val hash = "c".repeat(64)
    private val photoA = "a".repeat(32)
    private val photoB = "b".repeat(32)
    private val photoC = "c".repeat(32)
    private val photoStale = "d".repeat(32)

    private class FakeStore : MimiNativeSessionStore {
        private val lock = Any()
        private var notesValue = JSONObject().put("follows", JSONArray()).put("seen", JSONObject()).put("revision", "1")
        private val leases = mutableMapOf<String, String>()
        private val snapshots = mutableMapOf<String, JSONObject>()
        private var stale = false
        val cleared = AtomicInteger()
        val staleMarks = AtomicInteger()
        val savedAlbums = CopyOnWriteArrayList<MimiDirectAlbum>()
        val savedCatalogue = CopyOnWriteArrayList<JSONObject>()
        val recorded = CopyOnWriteArrayList<MimiPanelReceipt>()
        var activityValue: List<MimiPanelReceipt> = emptyList()
        var recordCalls = 0

        override fun ensureNativeNotes(): Boolean = true
        override fun activity(): List<MimiPanelReceipt> = synchronized(lock) { activityValue }
        override fun record(receipt: MimiPanelReceipt): List<MimiPanelReceipt> = synchronized(lock) {
            recordCalls++
            recorded += receipt
            val next = when {
                MimiReceiptEffect.RevokeTicket in receipt.effects ->
                    activityValue.filterNot { receipt.ticket.isNotEmpty() && it.ticket == receipt.ticket }
                MimiReceiptEffect.UpsertRecord in receipt.effects -> (listOf(receipt) + activityValue.filterNot {
                    receipt.ticket.isNotEmpty() && it.ticket == receipt.ticket ||
                        receipt.photoId.isNotEmpty() && it.photoId == receipt.photoId
                }).take(50)
                else -> null
            }
            if (next != null) {
                activityValue = next
                next
            } else activityValue
        }
        override fun catalogueSlot(): JSONObject? = null
        override fun saveCatalogue(expected: String, body: JSONObject, receipt: MimiCatalogueBasis): Boolean {
            savedCatalogue += JSONObject(body.toString())
            return true
        }
        override fun notes(): JSONObject? = synchronized(lock) { JSONObject(notesValue.toString()) }
        override fun toggleFollowWithFreshNotes(id: String, displayedRevision: String, before: Boolean): Pair<JSONObject?, Boolean> {
            val next = synchronized(lock) {
                val revision = displayedRevision.toLongOrNull()?.plus(1) ?: 2
                JSONObject(notesValue.toString()).put("revision", revision.toString())
            }
            synchronized(lock) { notesValue = JSONObject(next.toString()) }
            return next to true
        }
        override fun seen(id: String, total: Long): JSONObject? = synchronized(lock) { JSONObject(notesValue.toString()) }
        override fun markAlbumPreviewsStale() { stale = true; staleMarks.incrementAndGet() }
        override fun clearAlbums(): Boolean = synchronized(lock) {
            cleared.incrementAndGet()
            snapshots.clear()
            leases.clear()
            stale = false
            true
        }
        override fun albumSlot(id: String): JSONObject? = synchronized(lock) {
            val slot = JSONObject().put("lease", leases[id] ?: "0:0")
            if (!stale) snapshots[id]?.let { slot.put("snapshot", JSONObject(it.toString())) }
            slot
        }
        override fun saveAlbum(frame: MimiDirectAlbum): String? = synchronized(lock) {
            val lease = frame.lease ?: return@synchronized null
            savedAlbums += frame
            val nextLease = if (lease.endsWith(":0")) lease.substringBefore(':') + ":1" else lease
            leases[frame.album.id] = nextLease
            snapshots[frame.album.id] = frame.storageJson()
            nextLease
        }
    }

    private class FakeTransport {
        class Call(
            val op: MimiNativeOperation,
            val payload: JSONObject,
            val current: () -> Boolean,
            private val deliver: (MimiNativeReply) -> Unit,
        ) {
            fun answer(reply: MimiNativeReply) { deliver(reply) }
            override fun toString(): String = "$op $payload"
        }

        private val lock = Any()
        private val pending = mutableListOf<Call>()
        private val history = mutableListOf<Call>()

        fun send(
            op: MimiNativeOperation,
            payload: JSONObject,
            current: () -> Boolean,
            answer: (MimiNativeReply) -> Unit,
        ): Boolean {
            val call = Call(op, JSONObject(payload.toString()), current, answer)
            synchronized(lock) { pending += call; history += call }
            return true
        }

        fun pendingCount(op: MimiNativeOperation): Int = synchronized(lock) { pending.count { it.op == op } }
        fun all(op: MimiNativeOperation): List<Call> = synchronized(lock) { history.filter { it.op == op } }

        suspend fun awaitCall(
            op: MimiNativeOperation,
            message: String = "call $op",
            predicate: (Call) -> Boolean = { true },
        ): Call {
            await(message) { synchronized(lock) { pending.any { it.op == op && predicate(it) } } }
            return synchronized(lock) {
                val index = pending.indexOfFirst { it.op == op && predicate(it) }
                check(index >= 0) { message }
                pending.removeAt(index)
            }
        }

        fun answer(call: Call, data: JSONObject) { call.answer(MimiNativeReply.Json(data)) }
        fun answer(call: Call, reply: MimiNativeReply) { call.answer(reply) }
    }

    private fun deviceReply(role: String = "user") = JSONObject()
        .put("status", "active").put("role", role).put("code", "SYNTH-CODE")

    private fun catalogueReply(vararg ids: String) = JSONObject().put("version", "1").put("cats", JSONArray().apply {
        ids.forEach { id ->
            put(JSONObject().put("cat_id", id).put("name", "Cat $id").put("status", "campus")
                .put("revision", "").put("photo_count", 2))
        }
    })

    private fun photoRow(id: String, liked: Boolean = false, likes: Int = 2, caption: String = "caption") = JSONObject()
        .put("photo_id", id).put("thumb", "/nynu/media/view/$id.$hash.webp")
        .put("browse", "media/browse/$id.$hash.webp").put("caption", caption)
        .put("liked", liked).put("likes", likes).put("identities", JSONArray()).put("unknown_cats", false)

    private fun galleryReply(
        vararg rows: JSONObject,
        append: Boolean = false,
        revision: String = "3",
        total: Int = rows.size,
        next: String? = null,
    ) = JSONObject().put("photo_revision", revision).put("photos", JSONArray(rows.toList()))
        .put("note", "合成介绍").put("append", append).put("total", total)
        .put("next_cursor", next ?: JSONObject.NULL)

    private fun detailReply(version: String, area: String, date: String, sightingArea: String) =
        JSONObject().put("cat", JSONObject().put("sightings_version", version)
            .put("latest_photo_area", area)
            .put("latest_sighting", JSONObject().put("date", date).put("area", sightingArea)))

    private fun pageReply(
        cat: String,
        version: String,
        items: List<Pair<String, String>>,
        next: String? = null,
        reset: Boolean = false,
    ) = JSONObject().put("cat_id", cat).put("sightings_version", version).put("reset", reset)
        .put("items", JSONArray().apply { items.forEach { (date, area) -> put(JSONObject().put("date", date).put("area", area)) } })
        .put("next_cursor", next ?: JSONObject.NULL)

    private suspend fun startSession(
        scope: CoroutineScope,
        store: FakeStore,
        transport: FakeTransport,
        sightingsEnabled: Boolean = false,
        communityUploadAllowed: Boolean = true,
        role: String = "user",
        catalogueIds: List<String> = listOf("cat-a", "cat-b"),
        onIdempotency: (Boolean) -> Unit = {},
    ): MimiNativeSession {
        val session = MimiNativeSession(
            parentScope = scope,
            binding = "fixture-binding",
            storage = store,
            media = media,
            scopeCurrent = { true },
            communityUploadAllowed = communityUploadAllowed,
            readSeed = { "[]" },
            sightingsEnabled = sightingsEnabled,
            onPhotoUploadIdempotencyChanged = onIdempotency,
        ) { op, payload, current, answer -> transport.send(op, payload, current, answer) }
        session.start()
        val device = transport.awaitCall(MimiNativeOperation.Device, "device registration")
        transport.answer(device, deviceReply(role))
        val catalogue = transport.awaitCall(MimiNativeOperation.Catalogue, "initial catalogue")
        transport.answer(catalogue, catalogueReply(*catalogueIds.toTypedArray()))
        await("session ready") { session.actionsReady() && session.rows.map { it.id } == catalogueIds }
        return session
    }

    @Test fun rapidCatSwitchAndLateGalleryRepliesCannotOverwriteCurrentAlbum() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport)
        try {
            session.openAlbum("cat-a")
            val first = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery") {
                it.payload.optString("cat_id") == "cat-a"
            }
            assertTrue(first.current())
            session.openAlbum("cat-b")
            val second = transport.awaitCall(MimiNativeOperation.Gallery, "cat-b gallery") {
                it.payload.optString("cat_id") == "cat-b"
            }
            assertFalse(first.current())
            assertTrue(second.current())

            // Out-of-order: old A reply arrives first, B then becomes current; a duplicate A reply
            // is replayed after B is committed and must stay ignored.
            transport.answer(first, galleryReply(photoRow(photoA), total = 1))
            transport.answer(second, galleryReply(photoRow(photoB, likes = 5), total = 1))
            await("cat-b album") { session.album?.id == "cat-b" && session.album?.info?.busy == false }
            assertEquals(listOf(photoB), session.album!!.photos.map { it.id })
            transport.answer(first, galleryReply(photoRow(photoStale), total = 1))
            delay(20)
            assertEquals("cat-b", session.album?.id)
            assertEquals(listOf(photoB), session.album?.photos?.map { it.id })
            assertEquals(5, session.album?.photos?.single()?.likes)
            assertTrue(store.savedAlbums.none { it.album.id == "cat-a" })
            assertTrue(store.savedAlbums.any { it.album.id == "cat-b" })
        } finally {
            session.close()
        }
    }

    @Test fun clearedCacheAndClosedSessionIgnoreLateGalleryReplies() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val idempotency = mutableListOf<Boolean>()
        val session = startSession(this, store, transport, onIdempotency = { idempotency += it })
        try {
            session.openAlbum("cat-a")
            val pending = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery before clear")
            session.openPanel(MimiNativePanelTarget.More)
            assertEquals(MimiNativePanelTarget.More, session.panel)
            session.clearCache()
            await("cache cleared") { session.notice.contains("相册缓存已清除") }
            assertEquals(1, store.cleared.get())
            assertNull(session.panel)
            assertNull(session.album)
            transport.answer(pending, galleryReply(photoRow(photoA), total = 1))
            delay(20)
            assertNull(session.album)
            assertEquals(true, session.data?.optBoolean("list"))
            assertFalse(session.data!!.has("catPage"))
            assertTrue(store.staleMarks.get() >= 1)

            // After the cache clear the same cat reloads with a fresh call and lease.
            session.openAlbum("cat-a")
            val fresh = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery after clear") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(fresh, galleryReply(photoRow(photoA), total = 1))
            await("album after clear") { session.album?.id == "cat-a" && session.album?.info?.busy == false }
            assertEquals(listOf(photoA), session.album?.photos?.map { it.id })

            // Closing the page retires a pending request and clears the idempotency capability.
            session.openAlbum("cat-b")
            val closing = transport.awaitCall(MimiNativeOperation.Gallery, "cat-b gallery before close") {
                it.payload.optString("cat_id") == "cat-b"
            }
            val dataBeforeClose = session.data?.toString()
            val albumBeforeClose = session.album
            session.close()
            assertFalse(session.isActive())
            assertEquals(false, idempotency.lastOrNull())
            transport.answer(closing, galleryReply(photoRow(photoB), total = 1))
            delay(20)
            assertFalse(session.isActive())
            assertEquals(albumBeforeClose, session.album)
            assertEquals(dataBeforeClose, session.data?.toString())
        } finally {
            session.close()
        }
    }

    @Test fun outOfOrderSightingRepliesAfterCatSwitchKeepOnlyCurrentCat() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport, sightingsEnabled = true)
        try {
            session.openAlbum("cat-a")
            val galleryA = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery") {
                it.payload.optString("cat_id") == "cat-a"
            }
            val detailA = transport.awaitCall(MimiNativeOperation.Detail, "cat-a detail") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(galleryA, galleryReply(photoRow(photoA), total = 1))
            transport.answer(detailA, detailReply("v1", "east", "2026-12-24", "west"))
            val pageA1 = transport.awaitCall(MimiNativeOperation.Sightings, "cat-a first sightings page") {
                it.payload.optString("cat_id") == "cat-a" && !it.payload.has("cursor")
            }
            assertEquals(20, pageA1.payload.getInt("limit"))
            assertEquals("v1", pageA1.payload.getString("sightings_version"))
            assertFalse(pageA1.payload.has("cursor"))
            session.requestSightingsPage()
            delay(20)
            assertEquals(1, transport.all(MimiNativeOperation.Sightings).size)
            transport.answer(pageA1, pageReply("cat-a", "v1",
                listOf("2026-12-24" to "east", "2026-12-23" to "central"), "v1:20:cat-a"))
            await("cat-a sightings first page") { session.sightings.size == 2 && !session.sightingsLoading }
            assertEquals("v1:20:cat-a", session.sightingsNextCursor)

            session.requestSightingsPage()
            val pageA2 = transport.awaitCall(MimiNativeOperation.Sightings, "cat-a second sightings page") {
                it.payload.optString("cursor") == "v1:20:cat-a"
            }
            session.openAlbum("cat-b")
            val galleryB = transport.awaitCall(MimiNativeOperation.Gallery, "cat-b gallery") {
                it.payload.optString("cat_id") == "cat-b"
            }
            val detailB = transport.awaitCall(MimiNativeOperation.Detail, "cat-b detail") {
                it.payload.optString("cat_id") == "cat-b"
            }
            // Stale second page of the previous cat arrives after the switch.
            transport.answer(pageA2, pageReply("cat-a", "v1", listOf("2026-12-22" to "west")))
            delay(20)
            assertTrue(session.sightings.isEmpty())
            val switchedPage = session.data!!.getJSONObject("catPage")
            assertEquals("cat-b", switchedPage.getString("album"))
            assertFalse(switchedPage.getBoolean("sightings_available"))
            assertTrue(switchedPage.getBoolean("sightings_detail_loading"))

            transport.answer(galleryB, galleryReply(photoRow(photoB), total = 1))
            transport.answer(detailB, detailReply("v2", "central", "2026-12-25", "central"))
            val pageB1 = transport.awaitCall(MimiNativeOperation.Sightings, "cat-b first sightings page") {
                it.payload.optString("cat_id") == "cat-b" && !it.payload.has("cursor")
            }
            assertEquals("v2", pageB1.payload.getString("sightings_version"))
            val bReply = pageReply("cat-b", "v2", listOf("2026-12-25" to "central"), "v2:20:cat-b")
            transport.answer(pageB1, bReply)
            await("cat-b sightings") { session.sightings.size == 1 && !session.sightingsLoading }
            // Duplicate delivery of the same confirmed reply must not duplicate or replace rows.
            transport.answer(pageB1, bReply)
            delay(20)
            assertEquals(1, session.sightings.size)
            assertEquals("2026-12-25", session.sightings.single().date.toString())
            assertEquals(MimiSightingsArea.Central, session.sightings.single().area)
            await("cat-b album ready") { session.album?.id == "cat-b" && session.album?.info?.busy == false }
            val catPage = session.data!!.getJSONObject("catPage")
            assertEquals("cat-b", catPage.getString("album"))
            assertEquals(1, catPage.getJSONArray("sightings").length())
            assertEquals("central", catPage.opt("latest_photo_area"))
            assertEquals("2026-12-25", catPage.getJSONObject("latest_sighting").getString("date"))
            assertEquals(listOf(photoB), session.album?.photos?.map { it.id })
        } finally {
            session.close()
        }
    }

    @Test fun staleDetailFromPreviousCatCannotStartSightingsOnCurrentCat() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport, sightingsEnabled = true)
        try {
            session.openAlbum("cat-a")
            val detailA = transport.awaitCall(MimiNativeOperation.Detail, "cat-a detail") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery") {
                it.payload.optString("cat_id") == "cat-a"
            }
            session.openAlbum("cat-b")
            val detailB = transport.awaitCall(MimiNativeOperation.Detail, "cat-b detail") {
                it.payload.optString("cat_id") == "cat-b"
            }
            val galleryB = transport.awaitCall(MimiNativeOperation.Gallery, "cat-b gallery") {
                it.payload.optString("cat_id") == "cat-b"
            }
            transport.answer(detailA, detailReply("va", "east", "2026-12-20", "east"))
            delay(20)
            assertTrue(transport.all(MimiNativeOperation.Sightings).isEmpty())
            assertEquals(0, transport.pendingCount(MimiNativeOperation.Sightings))
            assertTrue(session.sightings.isEmpty())
            assertEquals("cat-b", session.data!!.getJSONObject("catPage").getString("album"))

            transport.answer(galleryB, galleryReply(photoRow(photoB), total = 1))
            transport.answer(detailB, detailReply("vb", "west", "2026-12-26", "west"))
            val pageB = transport.awaitCall(MimiNativeOperation.Sightings, "cat-b page") {
                it.payload.optString("cat_id") == "cat-b"
            }
            assertEquals("vb", pageB.payload.getString("sightings_version"))
            transport.answer(pageB, pageReply("cat-b", "vb", listOf("2026-12-26" to "west")))
            await("cat-b sightings after stale detail") { session.sightings.size == 1 && !session.sightingsLoading }
            assertEquals(MimiSightingsArea.West, session.sightings.single().area)
        } finally {
            session.close()
        }
    }

    @Test fun likeAndSightingsStayConsistentWhenRepliesArriveOutOfOrder() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport, sightingsEnabled = true)
        try {
            session.openAlbum("cat-a")
            val gallery = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery") {
                it.payload.optString("cat_id") == "cat-a"
            }
            val detail = transport.awaitCall(MimiNativeOperation.Detail, "cat-a detail") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(gallery, galleryReply(photoRow(photoA, liked = false, likes = 2), total = 1))
            transport.answer(detail, detailReply("v1", "east", "2026-12-24", "east"))
            await("album loaded for like") { session.album?.id == "cat-a" && session.album?.info?.busy == false }
            val page1 = transport.awaitCall(MimiNativeOperation.Sightings, "cat-a page 1") {
                it.payload.optString("cat_id") == "cat-a" && !it.payload.has("cursor")
            }
            transport.answer(page1, pageReply("cat-a", "v1", listOf("2026-12-24" to "east"), "v1:20:cat-a"))
            await("sightings page 1") { session.sightings.size == 1 && !session.sightingsLoading }

            val visit = session.album!!.visit!!
            val selection = PublicAlbumSelection("cat-a", photoA, visit)
            val likeResult = async { session.setLiked(selection, before = false, desired = true) }
            val likeCall = transport.awaitCall(MimiNativeOperation.Like, "like photo")
            session.requestSightingsPage()
            val page2 = transport.awaitCall(MimiNativeOperation.Sightings, "cat-a page 2") {
                it.payload.optString("cursor") == "v1:20:cat-a"
            }
            val page2Reply = pageReply("cat-a", "v1", listOf("2026-12-22" to "west"))
            transport.answer(page2, page2Reply)
            await("sightings page 2 while like is in flight") { session.sightings.size == 2 && !session.sightingsLoading }
            assertEquals(listOf(photoA), session.album?.photos?.map { it.id })
            assertFalse(session.album!!.photos.single().liked!!)

            transport.answer(likeCall, JSONObject().put("photo_id", photoA).put("liked", true).put("likes", 3))
            val liked = withTimeout(5000) { likeResult.await() }
            assertEquals(MimiViewerLike(true, 3), liked)
            assertEquals(true, session.album!!.photos.single().liked)
            assertEquals(3, session.album!!.photos.single().likes)
            // The duplicate page reply still cannot duplicate the sighting history.
            transport.answer(page2, page2Reply)
            delay(20)
            assertEquals(2, session.sightings.size)
            val catPage = session.data!!.getJSONObject("catPage")
            assertEquals(2, catPage.getJSONArray("sightings").length())
            assertEquals("east", catPage.opt("latest_photo_area"))
            assertEquals(listOf(photoA), session.album!!.photos.map { it.id })
            assertEquals(true, store.savedAlbums.last().album.photos.single().liked)
            assertEquals(3, store.savedAlbums.last().album.photos.single().likes)
        } finally {
            session.close()
        }
    }

    @Test fun duplicateReceiptIsDeduplicatedAndRetiresInflightGallery() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport)
        try {
            session.openAlbum("cat-a")
            val initial = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a initial gallery") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(initial, galleryReply(photoRow(photoA), total = 1))
            await("cat-a initial album") { session.album?.id == "cat-a" && session.album?.info?.busy == false }

            session.refresh()
            val staleRead = transport.awaitCall(MimiNativeOperation.Gallery, "refresh gallery before receipt") {
                it.payload.optString("cat_id") == "cat-a"
            }
            val receipt = MimiPanelReceipt(
                "Cat cat-a", "照片投稿", "合成确认", ticket = "ABCDEF0123456789",
                catId = "cat-a", photoId = photoA, publicChanged = true,
                effects = setOf(MimiReceiptEffect.ArchiveMutation, MimiReceiptEffect.UpsertRecord),
            )
            session.panelReceipt(receipt)
            session.panelReceipt(receipt)
            repeat(2) {
                val catalogue = transport.awaitCall(MimiNativeOperation.Catalogue, "catalogue after receipt")
                transport.answer(catalogue, catalogueReply("cat-a", "cat-b"))
            }
            transport.answer(staleRead, galleryReply(photoRow(photoStale), total = 1))
            val freshRead = transport.awaitCall(MimiNativeOperation.Gallery, "gallery after receipt") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(freshRead, galleryReply(photoRow(photoA), total = 1))
            await("album after receipt") { session.album?.id == "cat-a" && session.album?.info?.busy == false }
            await("activity written once") { session.activity.size == 1 }
            transport.answer(staleRead, galleryReply(photoRow(photoStale), total = 1))
            delay(20)
            assertEquals(1, session.activity.size)
            assertEquals("ABCDEF0123456789", session.activity.single().ticket)
            assertEquals(2, store.recordCalls)
            assertEquals(1, store.cleared.get())
            assertEquals(listOf(photoA), session.album!!.photos.map { it.id })
            assertTrue(store.savedAlbums.none { it.album.photos.any { row -> row.id == photoStale } })
        } finally {
            session.close()
        }
    }

    @Test fun panelActionsRouteByPermissionAndRetirePendingRequestsOnClose() = runBlocking {
        val store = FakeStore()
        val transport = FakeTransport()
        val session = startSession(this, store, transport, communityUploadAllowed = false)
        try {
            val cat = session.panelCats.single { it.id == "cat-a" }
            session.openPanel(MimiNativePanelTarget.AdminMenu(cat))
            assertNull(session.panel)
            session.openPanel(MimiNativePanelTarget.Upload(cat))
            assertNull(session.panel)
            session.tap("ranking")
            assertEquals(MimiNativePanelTarget.Ranking, session.panel)
            assertTrue(session.back())
            assertNull(session.panel)

            session.openAlbum("cat-a")
            val gallery = transport.awaitCall(MimiNativeOperation.Gallery, "cat-a gallery for tap") {
                it.payload.optString("cat_id") == "cat-a"
            }
            transport.answer(gallery, galleryReply(photoRow(photoA), total = 1))
            await("album for tap") { session.album?.id == "cat-a" && session.album?.info?.busy == false }
            val visit = session.album!!.visit!!
            session.tap("native-upload|$visit")
            assertEquals("上传照片需先登录校园账号", session.notice)
            assertEquals("上传照片需先登录校园账号", session.data!!.getJSONObject("catPage").getString("foot"))

            session.openPanel(MimiNativePanelTarget.More)
            assertEquals(MimiNativePanelTarget.More, session.panel)
            val request = session.panelRequest(MimiNativePanelTarget.More)
            var retired: Result<JSONObject>? = null
            val pendingJob = launch { retired = runCatching { request.execute("device", JSONObject()) } }
            val pendingDevice = transport.awaitCall(MimiNativeOperation.Device, "panel device request")
            session.closePanel()
            assertNull(session.panel)
            transport.answer(pendingDevice, deviceReply())
            await("retired panel request") { retired != null }
            assertTrue(retired!!.exceptionOrNull() is CancellationException)
            pendingJob.join()

            session.openPanel(MimiNativePanelTarget.More)
            val valid = session.panelRequest(MimiNativePanelTarget.More)
            val validResult = async { valid.execute("device", JSONObject()) }
            val device = transport.awaitCall(MimiNativeOperation.Device, "valid panel device request")
            transport.answer(device, deviceReply())
            assertEquals("SYNTH-CODE", withTimeout(5000) { validResult.await() }.getString("code"))
            val bad = runCatching { session.panelRequest(MimiNativePanelTarget.More).execute("unknown", JSONObject()) }
            assertEquals("此操作暂不可用", bad.exceptionOrNull()?.message)
        } finally {
            session.close()
        }
    }

    @Test fun extractedProjectionAndActionHelpersKeepExistingFieldNames() {
        val summary = CatSummary(
            id = "cat-a", name = "猫甲", aliases = "阿甲", status = "adopted", label = "",
            photoKey = "https://example.invalid/cover.webp|photo", followed = true, added = 2,
            count = 7, nickname = "小甲", photoCount = 7,
        )
        val list = mimiSessionListData(listOf(summary))
        assertEquals(true, list.getBoolean("list"))
        val item = list.getJSONArray("items").getJSONObject(0)
        assertEquals("cat-a", item.getString("id"))
        assertEquals("小甲", item.getString("shortAlias"))
        assertEquals(7, item.getInt("count"))
        assertEquals("https://example.invalid/cover.webp|photo", item.getString("photoKey"))

        val page = mimiSessionDetailPage(
            row = summary,
            visit = "visit:1",
            body = "介绍",
            photoTotal = 7,
            isAdmin = true,
            followsBusy = true,
            actionsEnabled = true,
            followFeedback = "已加入我的关注",
            foot = "页脚",
        )
        assertEquals("detail", page.getString("kind"))
        assertEquals("已领养 · 7 张照片", page.getString("text"))
        assertEquals("阿甲", mimiPanelCat(summary, "描述").aliases)
        val controls = page.getJSONArray("controls")
        assertTrue((0 until controls.length()).any { controls.getJSONObject(it).getString("action") == "native-admin|visit:1" })
        val follow = page.getJSONObject("follow")
        assertEquals("cat-local-follow-native-true|visit:1", follow.getString("action"))
        assertEquals("取消关注", follow.getString("text"))
        assertTrue(page.getBoolean("before"))
        assertTrue(page.getBoolean("busy"))
        assertTrue(page.getBoolean("enabled"))
        assertEquals("已加入我的关注", page.getString("feedback"))
        assertEquals("页脚", page.getString("foot"))

        val wired = mimiSessionWithSightings(page, MimiSightingsProjection(
            available = true, detailLoading = false, detailFailed = false,
            latestPhotoArea = MimiSightingsArea.West, latestSighting = MimiPublicSighting(java.time.LocalDate.parse("2026-12-24"), MimiSightingsArea.East),
            sightings = listOf(MimiPublicSighting(java.time.LocalDate.parse("2026-12-23"), MimiSightingsArea.Central)),
            loading = false, pageFailed = true, hasMore = true,
        ))
        assertEquals("west", wired.getString("latest_photo_area"))
        assertEquals("2026-12-24", wired.getJSONObject("latest_sighting").getString("date"))
        assertEquals(1, wired.getJSONArray("sightings").length())
        assertEquals(true, wired.getBoolean("sightings_has_more"))
        assertEquals(true, wired.getBoolean("sightings_page_failed"))

        val cat = MimiPanelCat("cat-a", "猫甲", "campus")
        fun tapAction(rendered: String, visit: String?) = mimiTapAction(rendered, visit) { cat }
        assertEquals(MimiNativePanelTarget.Ranking, (tapAction("ranking", null) as MimiTapAction.Open).target)
        assertEquals(MimiNativePanelTarget.Vote(cat), (tapAction("native-vote|visit:1", "visit:1") as MimiTapAction.Open).target)
        assertNull(tapAction("native-vote|visit:2", "visit:1"))
        assertEquals(cat, (tapAction("native-upload|visit:1", "visit:1") as MimiTapAction.Upload).cat)
        assertEquals("cat-local-follow-native-false",
            (tapAction("cat-local-follow-native-false|visit:1", "visit:1") as MimiTapAction.Follow).action)
        assertNull(mimiTapAction("native-vote|visit:1", "visit:1") { null })

        val selection = PublicAlbumSelection("cat-a", photoA, "visit:1")
        val photo = PublicAlbumPhoto(photoA, "thumb|", "browse", "caption", "")
        val identities = JSONArray().put(JSONObject().put("cat_id", "cat-a")).put(JSONObject())
        assertEquals(MimiNativePanelTarget.Tag(photoA, setOf("cat-a", "")),
            mimiViewerFeatureTarget(MimiViewerFeature.Tag, selection, cat, photo, false, identities))
        assertEquals(MimiNativePanelTarget.Appeal(cat, photoA),
            mimiViewerFeatureTarget(MimiViewerFeature.Appeal, selection, cat, photo, false, null))
        assertNull(mimiViewerFeatureTarget(MimiViewerFeature.Admin, selection, cat, photo, false, null))
        assertEquals(MimiNativePanelTarget.AdminPhoto(photoA, "cat-a", "thumb"),
            mimiViewerFeatureTarget(MimiViewerFeature.Admin, selection, cat, photo, true, null))

        assertFalse(mimiPanelTargetAllowed(MimiNativePanelTarget.AdminMenu(cat), isAdmin = false, communityUploadAllowed = true))
        assertTrue(mimiPanelTargetAllowed(MimiNativePanelTarget.AdminMenu(cat), isAdmin = true, communityUploadAllowed = true))
        assertFalse(mimiPanelTargetAllowed(MimiNativePanelTarget.Upload(cat), isAdmin = false, communityUploadAllowed = false))
        assertFalse(mimiPanelTargetAllowed(MimiNativePanelTarget.Upload(cat, direct = true), isAdmin = false, communityUploadAllowed = true))
        assertTrue(mimiPanelTargetAllowed(MimiNativePanelTarget.Upload(cat), isAdmin = false, communityUploadAllowed = true))
        assertTrue(mimiPanelTargetAllowed(MimiNativePanelTarget.More, isAdmin = false, communityUploadAllowed = false))
    }
}
