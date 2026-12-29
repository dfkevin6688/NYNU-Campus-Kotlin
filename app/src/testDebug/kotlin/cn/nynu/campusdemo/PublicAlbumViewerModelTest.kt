package cn.nynu.campusdemo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.PublicAlbumPhoto
import cn.nynu.campusdemo.feature.cats.clampViewerScale
import cn.nynu.campusdemo.feature.cats.clampPanOffset
import cn.nynu.campusdemo.feature.cats.doubleTapZoomTarget
import cn.nynu.campusdemo.feature.cats.doubleTapPanOffset
import cn.nynu.campusdemo.feature.cats.formatViewerPageIndicator
import cn.nynu.campusdemo.feature.cats.shouldAutoRequestNextPage
import cn.nynu.campusdemo.feature.cats.adjacentPrefetchIndices
import cn.nynu.campusdemo.feature.cats.shouldSwipeDownToClose
import cn.nynu.campusdemo.feature.cats.formatZoomBadge

class PublicAlbumViewerModelTest {
    private fun photo(id: String) = PublicAlbumPhoto(id, "thumb-$id", "browse-$id", "", "cat-ui-1")
    private fun album(
        ids: List<String> = listOf("p1", "p2", "p3"),
        hasMore: Boolean = true,
        busy: Boolean = false,
        retryable: Boolean = false,
        total: Long? = null,
    ) = PublicAlbum(
        id = "cat-001",
        photos = ids.map(::photo),
        info = AlbumPageInfo(hasMore = hasMore, busy = busy, retryable = retryable),
        visit = "synthetic:1",
        total = total,
    )

    @Test fun clampViewerScaleBoundsAndHandlesNonFiniteValues() {
        assertEquals(1f, clampViewerScale(0.2f), 0.0001f)
        assertEquals(1f, clampViewerScale(1f), 0.0001f)
        assertEquals(2.5f, clampViewerScale(2.5f), 0.0001f)
        assertEquals(4f, clampViewerScale(6.8f), 0.0001f)
        assertEquals(1f, clampViewerScale(Float.NaN), 0.0001f)
        assertEquals(1f, clampViewerScale(Float.POSITIVE_INFINITY), 0.0001f)
    }

    @Test fun clampPanOffsetRespectsZoomAndViewportSize() {
        val viewport = IntSize(400, 800)
        assertEquals(Offset.Zero, clampPanOffset(Offset(100f, 100f), 1f, viewport))
        assertEquals(Offset.Zero, clampPanOffset(Offset(100f, 100f), 2f, IntSize.Zero))
        assertEquals(Offset.Zero, clampPanOffset(Offset(Float.NaN, 50f), 2f, viewport))

        // At 2x in 400x800, max pan is (200, 400).
        assertEquals(Offset(200f, -400f), clampPanOffset(Offset(350f, -520f), 2f, viewport))
        assertEquals(Offset(-120f, 180f), clampPanOffset(Offset(-120f, 180f), 2f, viewport))
    }

    @Test fun doubleTapZoomTogglesAndFocusesAroundTapPoint() {
        assertEquals(2.5f, doubleTapZoomTarget(1f), 0.0001f)
        assertEquals(1f, doubleTapZoomTarget(2.5f), 0.0001f)
        assertEquals(1f, doubleTapZoomTarget(1.2f), 0.0001f)

        val viewport = IntSize(400, 800)
        assertEquals(Offset.Zero, doubleTapPanOffset(Offset(300f, 600f), viewport, 2.5f, 1f))
        // Tapping right/bottom of center shifts image toward top-left, clamped to max bounds.
        val zoomed = doubleTapPanOffset(Offset(350f, 700f), viewport, 1f, 2.5f)
        assertTrue(zoomed.x < 0f && zoomed.y < 0f)
        assertEquals(clampPanOffset(zoomed, 2.5f, viewport), zoomed)
    }

    @Test fun formatViewerPageIndicatorUsesTotalWhenKnownAndFallsBackWhenNullOrSmaller() {
        assertEquals("1 / 29", formatViewerPageIndicator(0, 6, 29L))
        assertEquals("6 / 29", formatViewerPageIndicator(5, 6, 29L))
        assertEquals("2 / 6 已加载", formatViewerPageIndicator(1, 6, null))
        assertEquals("2 / 6 已加载", formatViewerPageIndicator(1, 6, 4L))
        assertEquals("0 / 0 已加载", formatViewerPageIndicator(0, 0, 10L))
    }

    @Test fun shouldAutoRequestNextPageOnlyOnIdleTailWithoutRetryError() {
        val tailAlbum = album()
        assertTrue(shouldAutoRequestNextPage(false, true, tailAlbum, "p3"))
        assertFalse(shouldAutoRequestNextPage(true, true, tailAlbum, "p3"))
        assertFalse(shouldAutoRequestNextPage(false, false, tailAlbum, "p3"))
        assertFalse(shouldAutoRequestNextPage(false, true, tailAlbum, "p2"))
        assertFalse(shouldAutoRequestNextPage(false, true, album(busy = true), "p3"))
        assertFalse(shouldAutoRequestNextPage(false, true, album(hasMore = false), "p3"))
        assertFalse(shouldAutoRequestNextPage(false, true, album(hasMore = false, retryable = true), "p3"))
    }

    @Test fun adjacentPrefetchIndicesCoversValidNeighborsOnly() {
        assertEquals(listOf(1), adjacentPrefetchIndices(0, 4))
        assertEquals(listOf(0, 2), adjacentPrefetchIndices(1, 4))
        assertEquals(listOf(2), adjacentPrefetchIndices(3, 4))
        assertEquals(emptyList<Int>(), adjacentPrefetchIndices(0, 1))
        assertEquals(emptyList<Int>(), adjacentPrefetchIndices(-1, 3))
        assertEquals(emptyList<Int>(), adjacentPrefetchIndices(0, 0))
    }

    @Test fun swipeDownDismissRequiresVerticalDominanceOverThreshold() {
        assertTrue(shouldSwipeDownToClose(12f, 150f, 100f))
        assertFalse(shouldSwipeDownToClose(12f, 90f, 100f))
        assertFalse(shouldSwipeDownToClose(100f, 150f, 100f))
        assertFalse(shouldSwipeDownToClose(0f, -150f, 100f))
    }

    @Test fun formatZoomBadgeClampsScale() {
        assertEquals("1.0×", formatZoomBadge(0.5f))
        assertEquals("2.5×", formatZoomBadge(2.5f))
        assertEquals("4.0×", formatZoomBadge(9f))
    }
}
