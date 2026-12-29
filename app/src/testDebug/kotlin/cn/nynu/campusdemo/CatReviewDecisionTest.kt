package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catReviewDecision

class CatReviewDecisionTest {
    private fun input(
        kind: String,
        own: Boolean = false,
        mark: Boolean = false,
        loading: Boolean = false,
        advancing: Boolean = false,
        busy: Boolean = false,
        index: Int = 0,
        length: Int = 1,
        pending: Int = 0,
        reachedEnd: Boolean = true
    ) = JSONObject().apply {
        put("kind", kind)
        put("own", own)
        put("mark", mark)
        put("loading", loading)
        put("advancing", advancing)
        put("busy", busy)
        put("index", index)
        put("length", length)
        put("pending", pending)
        put("reachedEnd", reachedEnd)
    }

    private fun assertDecision(
        out: JSONObject,
        canVote: Boolean,
        heading: String,
        previous: Boolean,
        next: Boolean
    ) {
        assertEquals(canVote, out.getBoolean("canVote"))
        assertEquals(heading, out.getString("heading"))
        assertEquals(previous, out.getBoolean("previous"))
        assertEquals(next, out.getBoolean("next"))
    }

    @Test
    fun noteSinglePageRespectsReachedEnd() {
        val out = catReviewDecision(input(kind = "note", index = 0, length = 1, pending = 2, reachedEnd = true))
        assertDecision(out, true, "是否采用这段介绍？", false, false)
    }

    @Test
    fun photoMarkedOwnMiddle() {
        val out = catReviewDecision(input(kind = "photo", own = true, mark = true, index = 1, length = 3, pending = 2, reachedEnd = false))
        assertDecision(out, false, "标记的这只猫身份正确吗？", true, true)
    }

    @Test
    fun appealPendingBeyondLastPageAllowsNext() {
        val out = catReviewDecision(input(kind = "appeal", index = 0, length = 1, pending = 2, reachedEnd = false))
        assertDecision(out, true, "这条纠错成立吗？", false, true)
    }

    @Test
    fun unmarkedPhotoUnknownKindAndBlockedStates() {
        val photo = catReviewDecision(input(kind = "photo", mark = false, index = 0, length = 2, pending = 0, reachedEnd = false))
        assertDecision(photo, true, "照片里有这只猫吗？", false, true)

        val unknown = catReviewDecision(input(kind = "other", index = 0, length = 2, pending = 5, reachedEnd = false))
        assertDecision(unknown, false, "", false, false)

        val blocked = catReviewDecision(input(kind = "note", loading = true, index = 1, length = 3, pending = 9, reachedEnd = false))
        assertDecision(blocked, false, "是否采用这段介绍？", false, false)

        val invalidIndex = catReviewDecision(input(kind = "note", index = 2, length = 2, pending = 9, reachedEnd = false))
        assertDecision(invalidIndex, false, "是否采用这段介绍？", false, false)
    }
}
