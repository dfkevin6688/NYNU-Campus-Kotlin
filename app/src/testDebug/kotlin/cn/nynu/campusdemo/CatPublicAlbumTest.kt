package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.CatBrowseUrl
import cn.nynu.campusdemo.feature.cats.NativePhotoGesture
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.PublicAlbumSelection
import cn.nynu.campusdemo.feature.cats.rebindPhoto
import cn.nynu.campusdemo.feature.cats.fullViewerAction
import cn.nynu.campusdemo.feature.cats.allowsCurrentDerivative
import cn.nynu.campusdemo.feature.cats.matchesPage
import cn.nynu.campusdemo.feature.cats.canRequestAnotherPage
import cn.nynu.campusdemo.feature.cats.readPublicAlbum
import cn.nynu.campusdemo.feature.cats.selectCurrentPhoto
import cn.nynu.campusdemo.feature.cats.selectCurrentCover
import cn.nynu.campusdemo.feature.cats.selectNativeCover
import cn.nynu.campusdemo.feature.cats.readBoundedBrowse
import cn.nynu.campusdemo.feature.cats.isCompletePublicWebp
import cn.nynu.campusdemo.feature.cats.canRequestPage

class CatPublicAlbumTest {
    private val album = "synthetic-album"
    private fun entry(id: String) = PublicAlbumPhoto(id, "thumb-$id", "browse-$id", "", "cat-ui-1")

    @Test fun viewerRebindsByPhotoAfterAppendAndReorder() {
        val visit = "synthetic:1"
        val selected = PublicAlbumSelection(album,"p2",visit)
        fun snapshot(vararg ids: String) = PublicAlbum(album,ids.map(::entry),AlbumPageInfo(true,false,false),visit)
        assertEquals(2,rebindPhoto(selected,snapshot("p3","p1","p2","p4")))
        assertNull(rebindPhoto(selected,snapshot("p1","p3")))
        assertNull(rebindPhoto(selected,snapshot("p2").copy(id = "different-album")))
        assertNull(rebindPhoto(selected,snapshot("p1","p2","p1")))
        assertNull(rebindPhoto(selected,snapshot("p1","p2").copy(visit = "synthetic:3")))
    }

    @Test fun freshGestureResolvesOnlyItsCurrentPhotoAndCurrentFallback() {
        val rows = listOf(entry("p1").copy(oldViewerAction = "cat-ui-2"),entry("p2"))
        val visit = "synthetic:1"
        val screen = PublicAlbum(album,rows,AlbumPageInfo(true,false,false),visit)
        val start = NativePhotoGesture(PublicAlbumSelection(album,"p1",visit),"thumb-p1","browse-p1")
        val settledAfterSwipe = NativePhotoGesture(PublicAlbumSelection(album,"p2",visit),"thumb-p2","browse-p2")
        assertEquals("cat-ui-2",screen.fullViewerAction(start))
        assertEquals("cat-ui-1",screen.fullViewerAction(settledAfterSwipe))
        val replaced = screen.copy(photos = listOf(rows[1].copy(oldViewerAction = "cat-ui-8"),rows[0]))
        assertEquals("cat-ui-8",replaced.fullViewerAction(settledAfterSwipe))
        assertNull(screen.fullViewerAction(settledAfterSwipe.copy(derivative = "different-photo")))
        assertNull(screen.fullViewerAction(settledAfterSwipe.copy(thumbnail = "stale-thumb")))
        assertNull(screen.copy(photos = listOf(entry("p2"),entry("duplicate"))).fullViewerAction(settledAfterSwipe))
        assertNull(screen.copy(photos = listOf(entry("p2").copy(oldViewerAction = ""))).fullViewerAction(settledAfterSwipe))
        assertNull(screen.copy(visit = "synthetic:3").fullViewerAction(settledAfterSwipe))
        assertFalse(screen.copy(visit = "synthetic:3").allowsCurrentDerivative(settledAfterSwipe.selection,"browse-p2"))
        assertFalse(screen.copy(visit = "synthetic:3").matchesPage(album,visit))
        assertTrue(screen.allowsCurrentDerivative(settledAfterSwipe.selection,"browse-p2"))
    }

    @Test fun viewerRequestsAnotherPageOnlyFromValidIdleTail() {
        val next = AlbumPageInfo(hasMore = true, busy = false, retryable = false)
        assertFalse(canRequestAnotherPage(0, 0, next))
        assertFalse(canRequestAnotherPage(-1, 2, next))
        assertFalse(canRequestAnotherPage(0, 2, next))
        assertTrue(canRequestAnotherPage(1, 2, next))
        assertFalse(canRequestAnotherPage(1, 2, next.copy(busy = true)))
        assertFalse(canRequestAnotherPage(1, 2, next.copy(hasMore = false)))
        assertTrue(canRequestAnotherPage(1, 2, next.copy(hasMore = false, retryable = true)))
    }

    @Test fun acceptsOnlyAlreadyPublicBrowseFormatFromConfiguredOrigin() {
        val base = "https://assets.example.invalid/app"
        val gate = CatBrowseUrl(base)
        assertEquals("$base/media/browse/id.1.webp", gate.publicUrl("$base/media/browse/id.1.webp"))
        for (other in listOf("$base/media/view/id.webp", "$base/media/original/id.webp",
            "$base/media/browse/id.jpg", "$base/media/browse/id.webp?x=1", "$base/media/browse/id.webp#x",
            "https://unrelated.example.invalid/app/media/browse/id.webp", "http://assets.example.invalid/app/media/browse/id.webp",
            "https://assets.example.invalid/media/browse/id.webp", "$base/media/browse/sub/id.webp",
            "https://person@assets.example.invalid/app/media/browse/id.webp",
            "$base/media/browse/" + "x".repeat(1100) + ".webp")) assertNull(other, gate.publicUrl(other))
    }

    private fun photo(id: String, allowed: Boolean = true) = JSONObject().put("photoId", id)
        .put("key", "thumb").put("browse", "browse").put("caption", "public")
        .put("button", if (allowed) JSONObject().put("action", "cat-ui-12") else JSONObject.NULL)

    private fun page(vararg rows: JSONObject) = JSONObject().put("kind", "detail").put("album", album)
        .put("photos", JSONArray(rows.toList())).put("galleryBusy", false).put("hasMore", true)

    private val base = "https://synthetic.example.invalid/campus"
    private val browsePolicy = CatBrowseUrl(base)
    private fun derivative(name: String) = "$base/media/browse/$name.webp"
    private fun read(page: JSONObject) = readPublicAlbum(page, browsePolicy)

    @Test fun albumAllowsAnAlreadyListedPublicDerivativeWithoutOldButtonButKeepsValidFallback() {
        val ready = read(page(photo("new", false).put("browse", derivative("new")),
            photo("existing").put("browse", derivative("existing")), photo("unsupported", false)))!!
        assertEquals(listOf("new", "existing"), ready.photos.map { it.id })
        assertEquals("", ready.photos.first().oldViewerAction)
        assertEquals("cat-ui-12", ready.photos.last().oldViewerAction)
        assertEquals(PublicAlbumSelection(album,"new"), ready.selectCurrentPhoto(album,"new","thumb"))
        assertNull(ready.selectCurrentPhoto(album,"new","stale thumb"))
        assertNull(ready.selectCurrentPhoto("other", "new","thumb"))
        assertNull(ready.selectCurrentPhoto(album,"unknown","thumb"))
    }

    @Test fun rejectsNonDetailDuplicatesAndPrivateOrMalformedRoutesWithoutBreakingExistingFallback() {
        val bad = listOf("$base/media/original/private.webp", "$base/media/browse/id.webp?x=1", "z".repeat(1200))
        for (raw in bad) {
            val result = read(page(photo("no-native", false).put("browse", raw),photo("old").put("browse", raw)))!!
            assertEquals(listOf("old"), result.photos.map { it.id })
            assertEquals("", result.photos.single().browse)
            assertEquals("cat-ui-12", result.photos.single().oldViewerAction)
        }
        assertNull(read(page(photo("duplicate"), photo("duplicate", false).put("browse", derivative("x")))))
        assertNull(read(page(photo("p1")).put("kind", "review")))
        val noThumb = read(page(photo("no-thumbnail", false).put("browse", derivative("new")).put("key", "")))!!
        assertTrue(noThumb.photos.isEmpty())
    }

    @Test fun coverAndDerivativeAreBoundToTheSameCurrentAlbumPhoto() {
        val first = photo("p1", false).put("key","thumb-1|").put("browse", derivative("one"))
        val second = photo("p2").put("key","thumb-2|").put("browse", derivative("two"))
        val snapshot = page(first,second)
        val ready = read(snapshot)!!
        val current = PublicAlbumSelection(album,"p1")
        assertEquals(current, ready.selectCurrentCover(album,"thumb-1|fallback",snapshot.getJSONArray("photos")))
        assertNull(ready.selectCurrentCover("other","thumb-1|fallback",snapshot.getJSONArray("photos")))
        assertNull(ready.selectCurrentCover(album,"thumb-1|fallback",JSONArray(listOf(second))))
        val ambiguous = photo("duplicate-cover").put("key", "thumb-1")
        assertNull(read(page(first,ambiguous))!!.selectCurrentCover(album,"thumb-1",JSONArray(listOf(first,ambiguous))))
        assertTrue(ready.allowsCurrentDerivative(current,derivative("one")))
        assertFalse(ready.allowsCurrentDerivative(current,derivative("two")))
        assertFalse(ready.allowsCurrentDerivative(PublicAlbumSelection("other","p1"),derivative("one")))
        assertFalse(read(page(second))!!.allowsCurrentDerivative(current,derivative("one")))
    }

    @Test fun completeNativeTilesPreserveOrderBadgeAccessibleButtonAndUniqueCover() {
        val first = photo("first",false).put("key","cover-1|").put("browse",derivative("first"))
            .put("text","新增")
        val next = photo("next").put("key","cover-2").put("browse",derivative("next")).put("text","♥ 2")
        next.getJSONObject("button").put("text","第 2 张")
        val snapshot = read(page(first,next).put("visit","synthetic:1"))!!
        assertEquals(listOf("first","next"),snapshot.tiles()!!.map { it.id })
        assertEquals(listOf("新增","♥ 2"),snapshot.tiles()!!.map { it.tileBadge })
        assertEquals(listOf("","第 2 张"),snapshot.tiles()!!.map { it.tileLabel })
        assertEquals(PublicAlbumSelection(album,"first","synthetic:1"),snapshot.selectNativeCover("cover-1|alt"))
        assertNull(snapshot.selectNativeCover("missing"))
        assertNull(read(page(first,next.put("key","cover-1")))!!.selectNativeCover("cover-1"))
    }

    @Test fun incompleteFramesKeepExistingCompatibilityTilesAndNeverSilentlyOmitRows() {
        val display = photo("first").put("browse",derivative("first"))
        assertNull(read(page(display,photo("malformed",false)))!!.tiles())
        assertNull(read(page(display,photo("changed").put("key","x".repeat(1201))))!!.tiles())
        assertNull(read(page(display,photo("label").put("text","x".repeat(161))))!!.tiles())
        val unknownAction = photo("odd").put("browse",derivative("odd"))
        unknownAction.getJSONObject("button").put("action","unknown")
        assertNull(read(page(display,unknownAction))!!.tiles())
        assertEquals(emptyList<PublicAlbumPhoto>(),read(page())!!.tiles())
    }

    @Test fun byteStreamRejectsOversizeAndRetainsExactLimit() = runTest {
        assertArrayEquals(byteArrayOf(1,2,3), readBoundedBrowse(ByteArrayInputStream(byteArrayOf(1,2,3)), 3))
        assertNull(readBoundedBrowse(ByteArrayInputStream(byteArrayOf(1,2,3,4)), 3))
        assertNull(readBoundedBrowse(ByteArrayInputStream(byteArrayOf()), 4))
        val zero = object : InputStream() {
            private var delivered = false
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = if (delivered) -1 else 0
            override fun read(): Int {
                if (delivered) return -1
                delivered = true
                return 7
            }
        }
        assertArrayEquals(byteArrayOf(7), readBoundedBrowse(zero, 8))
    }

    @Test fun completedWebpHeaderMustAgreeWithEntireByteCount() {
        val s = byteArrayOf(82,73,70,70,5,0,0,0,87,69,66,80,0)
        assertTrue(isCompletePublicWebp(s))
        assertFalse(isCompletePublicWebp(s.copyOf(12)))
        assertFalse(isCompletePublicWebp(s.copyOf(14)))
        assertFalse(isCompletePublicWebp(byteArrayOf(1,2,3)))
    }

    @Test fun visibleVisitBindsSelectionAndOldViewerProofToTheSameArchiveEntry() {
        val owned = read(page(photo("p1").put("key","thumb-1|").put("browse",derivative("one")))
            .put("visit","synthetic:7"))!!
        assertEquals("synthetic:7", owned.visit)
        assertTrue(owned.matchesPage(album,"synthetic:7"))
        assertFalse(owned.matchesPage(album,"synthetic:8"))
        assertFalse(owned.matchesPage("other","synthetic:7"))
        val selection = owned.selectCurrentPhoto(album,"p1","thumb-1|")!!
        assertEquals("synthetic:7", selection.visit)
        assertTrue(owned.allowsCurrentDerivative(selection,derivative("one")))
        assertFalse(owned.allowsCurrentDerivative(selection,""))
        val gesture = NativePhotoGesture(selection,"thumb-1|",derivative("one"))
        assertEquals("cat-ui-12", owned.fullViewerAction(gesture))
        assertNull(owned.copy(visit="synthetic:8").fullViewerAction(gesture))

        for (bad in listOf("", "entry", "entry:0", "entry:1x", "Entry:1", "abcde:1",
            "entry:12345678901234567", "a b c d e:1")) {
            val none = read(page(photo("p1")).put("visit",bad))!!
            assertNull(bad, none.visit)
            assertFalse(none.matchesPage(album,"synthetic:7"))
        }
        for (good in listOf("abcdef:1", "entry1:42")) {
            assertEquals(good, read(page(photo("p1")).put("visit",good))!!.visit)
        }
    }

    @Test fun coverSelectionRequiresBoundedUniqueVisibleRowsAndCurrentPhoto() {
        val first = photo("p1", false).put("key","thumb-1|").put("browse", derivative("one"))
        val snapshot = page(first)
        val visible = snapshot.getJSONArray("photos")
        val ready = read(snapshot)!!
        val selection = PublicAlbumSelection(album,"p1")
        assertEquals(selection, ready.selectCurrentCover(album,"thumb-1|fallback",visible))
        val extra = photo("p2").put("key","thumb-2|")
        val mixed = JSONArray().put(extra).put(first)
        assertEquals(selection, ready.selectCurrentCover(album,"thumb-1",mixed))
        assertNull(ready.selectCurrentCover(album,"thumb-1",null))
        assertNull(ready.selectCurrentCover(album,"thumb-1",JSONArray()))
        assertNull(ready.selectCurrentCover(album,"",visible))
        val tooMany = JSONArray()
        repeat(4097) { tooMany.put(first) }
        assertNull(ready.selectCurrentCover(album,"thumb-1",tooMany))
        assertNull(ready.selectCurrentCover("other","thumb-1",visible))
    }

    @Test fun albumPageRequestsOnlyFromItsOwnIdleTail() {
        val info = AlbumPageInfo(hasMore = true, busy = false, retryable = false)
        val ready = PublicAlbum(album, listOf(entry("p1"), entry("p2")), info, "synthetic:1")
        assertTrue(ready.canRequestPage())
        assertTrue(ready.canRequestPage("p2"))
        assertFalse(ready.canRequestPage("p1"))
        assertFalse(ready.canRequestPage("absent"))
        assertFalse(ready.copy(info = info.copy(busy = true)).canRequestPage())
        assertFalse(ready.copy(info = info.copy(busy = true)).canRequestPage("p2"))
        assertFalse(ready.copy(info = info.copy(hasMore = false)).canRequestPage())
        assertFalse(ready.copy(info = info.copy(hasMore = false)).canRequestPage("p2"))
        assertTrue(ready.copy(info = info.copy(hasMore = false, retryable = true)).canRequestPage("p2"))
        val empty = PublicAlbum(album, emptyList(), info, "synthetic:1")
        assertFalse(empty.canRequestPage("old"))
        assertTrue(empty.canRequestPage())
    }

    @Test fun nativeAlbumKeepsOnlyExistingViewerActionsAndSafePhotoIds() {
        val base = "https://synthetic.example.invalid/campus"
        val ready = read(page(JSONObject().put("photoId","p1").put("key","thumb-1|local")
            .put("browse", derivative("one"))
            .put("button", JSONObject().put("action","cat-delete-1"))).put("visit","synthetic:1"))!!
        val kept = ready.photos.single()
        assertEquals("", kept.oldViewerAction)
        val selection = PublicAlbumSelection(album,"p1","synthetic:1")
        assertTrue(ready.allowsCurrentDerivative(selection, derivative("one")))
        assertNull(ready.fullViewerAction(NativePhotoGesture(selection,"thumb-1|local",derivative("one"))))

        val oldOnly = JSONObject().put("photoId","p2").put("key","thumb-2|local")
            .put("button", JSONObject().put("action","cat-ui-8"))
        val fallback = read(page(oldOnly))!!
        assertEquals("cat-ui-8", fallback.photos.single().oldViewerAction)
        assertEquals("", fallback.photos.single().browse)
        val duplicate = JSONObject(oldOnly.toString()).put("photoId","p3")
        val ambiguous = read(page(oldOnly, duplicate).put("visit","synthetic:1"))!!
        assertNull(ambiguous.fullViewerAction(NativePhotoGesture(
            PublicAlbumSelection(album,"p2","synthetic:1"),"thumb-2|local","")))

        val filtered = read(page(photo("p1"), photo("../escape"), photo("a/b"),
            photo(""), photo("x".repeat(97)), photo("..")))!!
        assertEquals(listOf("p1"), filtered.photos.map { it.id })
        assertNull(filtered.selectCurrentPhoto(album,"../escape","thumb"))
    }

    @Test fun oversizedPhotoListIsRejectedInsteadOfTruncated() {
        val huge = JSONArray()
        repeat(4097) { huge.put(JSONObject().put("photoId","p$it")) }
        val raw = JSONObject().put("kind","detail").put("album",album).put("photos",huge)
            .put("visit","synthetic:1")
        assertNull(readPublicAlbum(raw, browsePolicy))
    }
}
