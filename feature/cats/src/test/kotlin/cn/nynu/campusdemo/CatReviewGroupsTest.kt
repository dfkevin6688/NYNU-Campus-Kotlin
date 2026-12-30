package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catReviewGroups

class CatReviewGroupsTest {

    @Test
    fun validGroupsTrimDeduplicateNamesAndKeepFixedOrder() {
        val input = JSONObject().put(
            "groups",
            JSONObject()
                .put("note", group(0, JSONArray().put(" 介绍 ").put("介绍").put(" 新 ")))
                .put("appeal", group(3, JSONArray().put("纠错").put(" 纠错 ").put("").put("信息")))
                .put("photo", group(2, JSONArray().put(" 咪咪 ").put("咪咪").put("").put("   ").put("花花")))
        )

        val output = catReviewGroups(input)

        assertTrue(output.getBoolean("valid"))
        assertEquals(5, output.getInt("total"))
        val rows = output.getJSONArray("rows")
        assertEquals(3, rows.length())
        assertRow(rows.getJSONObject(0), "photo", "照片认猫", 2, "咪咪、花花")
        assertRow(rows.getJSONObject(1), "note", "介绍修改", 0, "介绍、新")
        assertRow(rows.getJSONObject(2), "appeal", "信息纠错", 3, "纠错、信息")
    }

    @Test
    fun missingGroupReturnsInvalidEmptyResult() {
        val input = JSONObject().put(
            "groups",
            JSONObject()
                .put("photo", group(1, JSONArray().put("咪咪")))
                .put("appeal", group(0, JSONArray()))
        )

        assertInvalid(input)
    }

    @Test
    fun invalidCountOrNonArrayNamesReturnsInvalidEmptyResult() {
        assertInvalid(singlePhotoInput(-1, JSONArray().put("咪咪")))
        assertInvalid(singlePhotoInput("1", JSONArray().put("咪咪")))
        assertInvalid(singlePhotoInput(1, "not-an-array"))
    }

    @Test
    fun totalBoundaryAndOverflowAreHandled() {
        val exactMax = allGroups(
            group(Int.MAX_VALUE, JSONArray()),
            group(0, JSONArray()),
            group(0, JSONArray())
        )
        val exactOutput = catReviewGroups(exactMax)
        assertTrue(exactOutput.getBoolean("valid"))
        assertEquals(Int.MAX_VALUE, exactOutput.getInt("total"))
        assertEquals(3, exactOutput.getJSONArray("rows").length())

        val overflow = allGroups(
            group(Int.MAX_VALUE, JSONArray()),
            group(1, JSONArray()),
            group(0, JSONArray())
        )
        assertInvalid(overflow)
    }

    private fun group(count: Any, names: Any): JSONObject =
        JSONObject().put("count", count).put("names", names)

    private fun allGroups(photo: JSONObject, note: JSONObject, appeal: JSONObject): JSONObject =
        JSONObject().put(
            "groups",
            JSONObject()
                .put("photo", photo)
                .put("note", note)
                .put("appeal", appeal)
        )

    private fun singlePhotoInput(count: Any, names: Any): JSONObject =
        allGroups(group(count, names), group(0, JSONArray()), group(0, JSONArray()))

    private fun assertInvalid(input: JSONObject) {
        val output = catReviewGroups(input)
        assertFalse(output.getBoolean("valid"))
        assertEquals(0, output.getInt("total"))
        assertEquals(0, output.getJSONArray("rows").length())
    }

    private fun assertRow(row: JSONObject, kind: String, title: String, count: Int, names: String) {
        assertEquals(kind, row.getString("kind"))
        assertEquals(title, row.getString("title"))
        assertEquals(count, row.getInt("count"))
        assertEquals(names, row.getString("names"))
    }
}
