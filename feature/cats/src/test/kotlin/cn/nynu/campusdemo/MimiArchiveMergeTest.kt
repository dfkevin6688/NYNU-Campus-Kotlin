package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.ArchiveIdentity
import cn.nynu.campusdemo.feature.cats.ArchiveRow
import cn.nynu.campusdemo.feature.cats.ArchiveWirePhoto
import cn.nynu.campusdemo.feature.cats.MimiArchiveLimits
import cn.nynu.campusdemo.feature.cats.MimiArchiveMerge
import cn.nynu.campusdemo.feature.cats.ReadKind

/** Synthetic JVM tests for the extracted pure archive merge / normalization rules. */
class MimiArchiveMergeTest {
    private val media = "https://synthetic.example.invalid/media/"

    private fun row(
        id: String,
        likes: Long = 0,
        liked: Boolean? = false,
        unconfirmed: Boolean = false,
        thumb: String = "$media/view/$id.webp",
        browse: String = "$media/browse/$id.webp",
        caption: String = "caption $id",
    ) = ArchiveRow(id, thumb, browse, caption, likes, liked, unconfirmed)

    private fun wire(
        id: String,
        likes: Long = 1,
        liked: Boolean? = false,
        thumb: String = "$media/view/$id.webp",
        browse: String = "$media/browse/$id.webp",
        caption: String = "caption $id",
    ) = ArchiveWirePhoto(id, thumb, browse, caption, likes, liked, emptyList(), false)

    private fun merge(
        previous: List<ArchiveRow>,
        incoming: List<ArchiveRow>,
        kind: ReadKind = ReadKind.OPEN,
        append: Boolean = false,
        reset: Boolean = false,
        startTotal: Long? = previous.size.toLong(),
        startRevision: String? = "rev-1",
        hadNext: Boolean = false,
        currentNext: String? = null,
        serverTotal: Long = incoming.size.toLong(),
        serverRevision: String? = "rev-1",
        serverNext: String? = null,
    ) = MimiArchiveMerge.merge(
        previous, incoming, kind, append, reset, startTotal, startRevision,
        hadNext, currentNext, serverTotal, serverRevision, serverNext,
    )

    @Test fun deduplicatedKeepsFirstOccurrenceInstance() {
        val first = row("a", likes = 1)
        val second = row("a", likes = 9)
        val result = MimiArchiveMerge.deduplicated(listOf(first, row("b"), second, row("b")))
        assertEquals(listOf("a", "b"), result.map { it.id })
        assertSame(first, result[0])
    }

    @Test fun appendRowsRefreshesByLatestDuplicateAndAppendsNewIdsOnce() {
        val a = row("a")
        val b = row("b")
        val bFresh = row("b", likes = 5)
        val c1 = row("c", likes = 1)
        val c2 = row("c", likes = 2)
        val aFresh = row("a", likes = 7)
        val result = MimiArchiveMerge.appendRows(listOf(a, b), listOf(bFresh, c1, c2, aFresh))
        assertEquals(listOf("a", "b", "c"), result.map { it.id })
        assertSame(aFresh, result[0])
        assertSame(bFresh, result[1])
        assertSame(c1, result[2])
    }

    @Test fun cachedTailRequiresSameRevisionCursorAndExactPrefix() {
        val a = row("a")
        val b = row("b")
        val c = row("c")
        val freshA = row("a", likes = 4)
        val tail = MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(freshA), "rev-1", "rev-1", "next-1")
        assertEquals(listOf("a", "b", "c"), tail?.map { it.id })
        assertSame(freshA, tail!![0])
        assertSame(b, tail[1])

        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(freshA), null, null, "next-1"))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(freshA), "rev-1", "rev-2", "next-1"))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(freshA), "rev-1", "rev-1", null))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a), listOf(freshA), "rev-1", "rev-1", "next-1"))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(row("a", thumb = "changed")), "rev-1", "rev-1", "next-1"))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(row("a", browse = "changed")), "rev-1", "rev-1", "next-1"))
        assertNull(MimiArchiveMerge.cachedTail(listOf(a, b, c), listOf(row("z")), "rev-1", "rev-1", "next-1"))
    }

    @Test fun openFirstPageSameRevisionKeepsTailButRefreshAndResetNeverDo() {
        val a = row("a")
        val b = row("b")
        val preview = listOf(a, b)
        val freshA = row("a", likes = 4)
        val incoming = listOf(freshA)
        val kept = merge(preview, incoming, kind = ReadKind.OPEN, serverTotal = 2, serverNext = "next-1")
        assertNotNull(kept)
        assertEquals(listOf("a", "b"), kept!!.photos.map { it.id })
        assertSame(freshA, kept.photos[0])
        assertEquals("next-1", kept.nextCursor)

        val refreshed = merge(preview, incoming, kind = ReadKind.REFRESH, serverTotal = 2, serverNext = "next-1")
        assertEquals(listOf("a"), refreshed!!.photos.map { it.id })
        assertEquals("next-1", refreshed.nextCursor)

        val reset = merge(preview, incoming, kind = ReadKind.OPEN, reset = true, serverTotal = 2, serverNext = "next-1")
        assertEquals(listOf("a"), reset!!.photos.map { it.id })
        assertSame(freshA, reset.photos[0])
    }

    @Test fun appendPrefixRefreshesExistingAndAppendsNewOnce() {
        val a = row("a")
        val b = row("b")
        val freshB = row("b", likes = 8)
        val c = row("c")
        val result = merge(
            listOf(a, b), listOf(freshB, c, row("c", likes = 9)), append = true,
            hadNext = false, currentNext = "old-next", serverNext = "new-next",
        )
        assertEquals(listOf("a", "b", "c"), result!!.photos.map { it.id })
        assertSame(a, result.photos[0])
        assertSame(freshB, result.photos[1])
        assertSame(c, result.photos[2])
        assertEquals("new-next", result.nextCursor)
    }

    @Test fun sameFirstPageKeepsRowsAndOldCursorOnlyWhenNoNextWasMissing() {
        val a = row("a")
        val b = row("b")
        val same = merge(
            listOf(a, b), listOf(a, b), kind = ReadKind.OPEN, startTotal = 2, serverTotal = 2,
            startRevision = "rev-1", serverRevision = "rev-1", hadNext = true, currentNext = "old",
            serverNext = "new",
        )
        assertEquals(listOf("a", "b"), same!!.photos.map { it.id })
        assertSame(a, same.photos[0])
        assertEquals("old", same.nextCursor)

        val hadNoNext = merge(
            listOf(a, b), listOf(a, b), kind = ReadKind.OPEN, startTotal = 2, serverTotal = 2,
            startRevision = "rev-1", serverRevision = "rev-1", hadNext = false, currentNext = null,
            serverNext = "new",
        )
        assertSame(a, hadNoNext!!.photos[0])
        assertEquals("new", hadNoNext.nextCursor)

        val ended = merge(
            listOf(a, b), listOf(a, b), kind = ReadKind.OPEN, startTotal = 2, serverTotal = 2,
            startRevision = "rev-1", serverRevision = "rev-1", hadNext = true, currentNext = "old",
            serverNext = null,
        )
        assertEquals(listOf("a", "b"), ended!!.photos.map { it.id })
        assertNull(ended.nextCursor)
        assertFalse(MimiArchiveMerge.isSameFirstPage(listOf(a, b), listOf(a, row("b", likes = 3)),
            ReadKind.OPEN, false, 2, "rev-1", 2, "rev-1"))
        assertFalse(MimiArchiveMerge.isSameFirstPage(listOf(a, b), listOf(a, b),
            ReadKind.REFRESH, false, 2, "rev-1", 2, "rev-1"))
    }

    @Test fun continuationNonAppendReplacesUnlessSameFirstPage() {
        val a = row("a")
        val b = row("b")
        val replaced = merge(
            listOf(a, b), listOf(row("c"), row("d")), kind = ReadKind.CONTINUATION,
            startTotal = 2, serverTotal = 2, startRevision = "rev-1", serverRevision = "rev-1",
            hadNext = true, currentNext = "old", serverNext = null,
        )
        assertEquals(listOf("c", "d"), replaced!!.photos.map { it.id })
        assertNull(replaced.nextCursor)

        val same = merge(
            listOf(a, b), listOf(a, b), kind = ReadKind.CONTINUATION,
            startTotal = 2, serverTotal = 2, startRevision = "rev-1", serverRevision = "rev-1",
            hadNext = true, currentNext = "old", serverNext = "next-2",
        )
        assertSame(a, same!!.photos[0])
        assertEquals("old", same.nextCursor)
    }

    @Test fun tooManyPhotosReturnsNull() {
        val huge = List(MimiArchiveLimits.MAX_PHOTOS + 1) { row("p$it") }
        assertNull(merge(emptyList(), huge, reset = true, serverTotal = huge.size.toLong()))
        assertNotNull(merge(emptyList(), huge.take(MimiArchiveLimits.MAX_PHOTOS), reset = true,
            serverTotal = MimiArchiveLimits.MAX_PHOTOS.toLong()))
    }

    // ---- normalize --------------------------------------------------------------------------

    @Test fun normalizeKeepsUnchangedInstanceAndAppliesWireLikes() {
        val existing = row("a", likes = 2, liked = false)
        val unchanged = MimiArchiveMerge.normalize(wire("a", likes = 2, liked = false), existing, 5L, null)
        assertSame(existing, unchanged.row)
        assertNull(unchanged.keptLocalLike)

        val updated = MimiArchiveMerge.normalize(wire("a", likes = 9, liked = true), existing, 5L, null)
        assertEquals(9L, updated.row.likes)
        assertEquals(true, updated.row.liked)
        assertFalse(updated.row.likeUnconfirmed)
        assertNull(updated.keptLocalLike)

        val unknown = MimiArchiveMerge.normalize(wire("a", liked = null), existing, 5L, null)
        assertNull(unknown.row.liked)
        assertTrue(unknown.row.likeUnconfirmed)
    }

    @Test fun normalizeKeepsLaterLocalLikeOnlyForSameMedia() {
        val existing = row("a", likes = 12, liked = true)
        val late = MimiArchiveMerge.normalize(wire("a", likes = 1, liked = false, caption = "fresh"), existing, 5L, 8L)
        assertEquals("fresh", late.row.caption)
        assertEquals(12L, late.row.likes)
        assertEquals(true, late.row.liked)
        assertFalse(late.row.likeUnconfirmed)
        assertEquals(8L, late.keptLocalLike)

        val startedAfter = MimiArchiveMerge.normalize(wire("a", likes = 1, liked = false), existing, 8L, 8L)
        assertEquals(1L, startedAfter.row.likes)
        assertEquals(false, startedAfter.row.liked)
        assertNull(startedAfter.keptLocalLike)

        val otherThumb = MimiArchiveMerge.normalize(wire("a", likes = 1, liked = false, thumb = "other"), existing, 5L, 8L)
        assertEquals(1L, otherThumb.row.likes)
        assertNull(otherThumb.keptLocalLike)
        val otherBrowse = MimiArchiveMerge.normalize(wire("a", likes = 1, liked = false, browse = "other"), existing, 5L, 8L)
        assertEquals(1L, otherBrowse.row.likes)
        assertNull(otherBrowse.keptLocalLike)
    }

    @Test fun normalizeAdoptsFreshFieldsWhenKeptLikeRowChanges() {
        val existing = row("a", likes = 12, liked = true)
        val freshWire = ArchiveWirePhoto("a", "$media/view/a.webp", "$media/browse/a.webp", "new caption",
            1, false, listOf(ArchiveIdentity("cat-1", "团子")), true)
        val late = MimiArchiveMerge.normalize(freshWire, existing, 5L, 8L)
        assertEquals("new caption", late.row.caption)
        assertEquals(true, late.row.unknownCats)
        assertEquals(listOf(ArchiveIdentity("cat-1", "团子")), late.row.identities)
        assertEquals(12L, late.row.likes)
        assertEquals(8L, late.keptLocalLike)
    }
}
