package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catGalleryMerge

class CatGalleryMergeTest {

    @Test
    fun appendReturnsAllNewValidIncomingIndexesAndUpdatesCursor() {
        val previous = JSONArray().put("old-1").put("old-2")
        val incoming = JSONArray()
            .put(JSONObject.NULL)
            .put("   ")
            .put("old-1")
            .put("new-1")
            .put("new-2").put("new-1")

        val output = catGalleryMerge(
            input(previous, incoming, append = true, sameFirst = true, hasNext = true, hadNext = true)
        )

        assertTrue(output.getBoolean("keep"))
        assertIndexes(intArrayOf(3, 4), output.getJSONArray("indexes"))
        assertTrue(output.getBoolean("updateCursor"))
    }

    @Test
    fun sameFirstWithNextKeepsAndReturnsEmptyIndexesWithoutCursorUpdate() {
        val previous = JSONArray().put("p")
        val incoming = JSONArray().put("p").put("new")

        val output = catGalleryMerge(
            input(previous, incoming, append = false, sameFirst = true, hasNext = true, hadNext = true)
        )

        assertTrue(output.getBoolean("keep"))
        assertIndexes(intArrayOf(), output.getJSONArray("indexes"))
        assertFalse(output.getBoolean("updateCursor"))
    }

    @Test
    fun nonKeepReturnsAllValidIncomingIndexesSkippingInvalidValues() {
        val previous = JSONArray().put("p")
        val incoming = JSONArray()
            .put(JSONObject.NULL)
            .put(" ")
            .put(123)
            .put("valid-1")
            .put("valid-2").put("valid-1")

        val output = catGalleryMerge(
            input(previous, incoming, append = false, sameFirst = false, hasNext = false, hadNext = true)
        )

        assertFalse(output.getBoolean("keep"))
        assertIndexes(intArrayOf(3, 4), output.getJSONArray("indexes"))
        assertTrue(output.getBoolean("updateCursor"))
    }

    @Test
    fun keepStillUpdatesCursorWhenHadNextIsFalse() {
        val previous = JSONArray().put("p")
        val incoming = JSONArray().put("p").put("q")

        val output = catGalleryMerge(
            input(previous, incoming, append = false, sameFirst = true, hasNext = true, hadNext = false)
        )

        assertTrue(output.getBoolean("keep"))
        assertIndexes(intArrayOf(), output.getJSONArray("indexes"))
        assertTrue(output.getBoolean("updateCursor"))
    }

    private fun input(
        previous: JSONArray,
        incoming: JSONArray,
        append: Boolean,
        sameFirst: Boolean,
        hasNext: Boolean,
        hadNext: Boolean
    ): JSONObject = JSONObject().apply {
        put("previous", previous)
        put("incoming", incoming)
        put("append", append)
        put("sameFirst", sameFirst)
        put("hasNext", hasNext)
        put("hadNext", hadNext)
    }

    private fun assertIndexes(expected: IntArray, actual: JSONArray) {
        assertEquals(expected.size, actual.length())
        for (i in expected.indices) {
            assertEquals(expected[i], actual.getInt(i))
        }
    }
}
