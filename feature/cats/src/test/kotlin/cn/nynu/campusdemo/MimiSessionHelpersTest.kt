package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.MimiActionTokens
import cn.nynu.campusdemo.feature.cats.MimiDirectAlbum
import cn.nynu.campusdemo.feature.cats.MimiFollowRules
import cn.nynu.campusdemo.feature.cats.MimiPreviewCache
import cn.nynu.campusdemo.feature.cats.PublicAlbum
import cn.nynu.campusdemo.feature.cats.decideViewerLike

/** Synthetic JVM tests for the extracted Mimi session/viewer helper rules. */
class MimiSessionHelpersTest {
    private fun preview(id: String) = MimiDirectAlbum(
        album = PublicAlbum(
            id, emptyList(), AlbumPageInfo(hasMore = false, busy = false, retryable = false), "visit:1", true,
        ),
        note = "",
        next = null,
        live = true,
        lease = null,
        cards = emptyMap(),
    )

    @Test fun previewCacheEvictsOldestAndTakeRefreshesRecency() {
        val cache = MimiPreviewCache(capacity = 2)
        cache.put("a", preview("a"))
        cache.put("b", preview("b"))
        cache.put("c", preview("c"))
        assertEquals(2, cache.size)
        assertNull(cache.take("a"))
        assertNotNull(cache.take("b"))
        assertNotNull(cache.take("c"))

        val lru = MimiPreviewCache(capacity = 2)
        lru.put("a", preview("a"))
        lru.put("b", preview("b"))
        assertNotNull(lru.take("a"))
        lru.put("c", preview("c"))
        assertNull(lru.take("b"))
        assertNotNull(lru.take("a"))
        assertNotNull(lru.take("c"))

        val duplicate = MimiPreviewCache(capacity = 2)
        duplicate.put("a", preview("a"))
        duplicate.put("b", preview("b"))
        duplicate.put("a", preview("a"))
        duplicate.put("c", preview("c"))
        assertNull(duplicate.take("a"))
        lru.clear()
        assertEquals(0, lru.size)
    }

    @Test fun actionTokensRequireMatchingVisitSuffix() {
        assertEquals("native-vote", MimiActionTokens.resolve("native-vote|visit:1", "visit:1"))
        assertEquals("cat-local-follow-native-true",
            MimiActionTokens.resolve("cat-local-follow-native-true|visit:1", "visit:1"))
        assertNull(MimiActionTokens.resolve("native-vote|visit:2", "visit:1"))
        assertNull(MimiActionTokens.resolve("cat-local-follow-native-true", "visit:1"))
        assertEquals("ranking", MimiActionTokens.resolve("ranking", "visit:1"))
        // List-page entries have no detail visit: they must stay clickable on the directory screen.
        for (route in listOf("ranking", "review", "mine", "more")) {
            assertEquals(route, MimiActionTokens.resolve(route, null))
        }
        assertNull(MimiActionTokens.resolve("native-vote", null))
        assertNull(MimiActionTokens.resolve("native-vote|visit:1", null))
        assertNull(MimiActionTokens.resolve("cat-local-follow-native-true", null))
        assertEquals("cat-local-follow-native-false", MimiActionTokens.followAction(false))
        assertTrue(MimiFollowRules.accepts("cat-local-follow-native-true", true))
        assertTrue(!MimiFollowRules.accepts("cat-local-follow-native-false", true))
        assertEquals("没能保存关注，请重试", MimiFollowRules.feedback(true, saved = false))
        assertEquals("已取消关注", MimiFollowRules.feedback(before = true, saved = true))
        assertEquals("已加入我的关注", MimiFollowRules.feedback(before = false, saved = true))
    }

    @Test fun viewerLikeDecisionSeparatesAnimationFromServerWrite() {
        assertNull(decideViewerLike(null, true, true, true, false, false))
        assertNull(decideViewerLike(false, true, false, true, false, false))
        assertNull(decideViewerLike(false, true, true, false, false, false))
        assertNull(decideViewerLike(false, true, true, true, true, false))

        val start = decideViewerLike(false, true, true, true, false, false)!!
        assertTrue(start.animateBurst)
        assertTrue(start.startRequest)

        val alreadyLiked = decideViewerLike(true, true, true, true, false, false)!!
        assertTrue(alreadyLiked.animateBurst)
        assertTrue(!alreadyLiked.startRequest)

        val busy = decideViewerLike(false, true, true, true, false, true)!!
        assertTrue(busy.animateBurst)
        assertTrue(!busy.startRequest)

        val unlike = decideViewerLike(true, false, true, true, false, false)!!
        assertTrue(!unlike.animateBurst)
        assertTrue(unlike.startRequest)
    }
}
