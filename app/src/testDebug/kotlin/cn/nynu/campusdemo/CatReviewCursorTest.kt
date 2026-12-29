package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catReviewCursor

class CatReviewCursorTest {
    private fun input(index: Number, count: Int, pending: Int, direction: Int, ready: Boolean = true) =
        JSONObject().put("kind","photo").put("index",index).put("count",count).put("pending",pending)
            .put("direction",direction).put("ready",ready)

    @Test fun authorizedLocalIndexMovesOneStepInEitherDirection() {
        assertEquals(1,catReviewCursor(input(0,3,4,1)).getInt("index"))
        assertEquals(0,catReviewCursor(input(1,3,4,-1)).getInt("index"))
        assertEquals(0,catReviewCursor(input(0,3,4,-1)).length())
    }

    @Test fun nextReadOnlyAtKnownOpenTailAndNotAlreadyEnded() {
        val tail = input(2,3,4,1)
        assertTrue(catReviewCursor(tail).getBoolean("readNext"))
        assertFalse(catReviewCursor(tail.put("end",true)).has("readNext"))
        assertFalse(catReviewCursor(input(2,3,3,1)).has("readNext"))
    }

    @Test fun busyMalformedAndDifferentQueuesDoNotMove() {
        assertEquals(0,catReviewCursor(input(0,2,3,1,ready=false)).length())
        assertEquals(0,catReviewCursor(input(0.5,2,3,1)).length())
        assertEquals(0,catReviewCursor(input(0,2,3,2)).length())
        assertEquals(0,catReviewCursor(input(2,2,3,1)).length())
        assertEquals(0,catReviewCursor(input(0,2,3,1).put("kind","appeal")).length())
    }
}
