package cn.nynu.campusdemo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.CatalogueAccess

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueHoldingsPagingTest {
    private fun ok(data: Any) = JSONObject().put("success", true).put("errCode", 200).put("data", data)

    private fun book(count: Int?) = JSONObject().put("recordId", 42).put("title", "Fixture")
        .put("duxiuImageUrl", "https://example.test/cover").apply {
            if (count != null) put("physicalCount", count)
        }

    private fun items(rows: JSONArray, count: Int? = null) = ok(JSONObject().put("list", rows).apply {
        if (count != null) put("totalCount", count)
    })

    @Test fun nullLaterPageKeepsLoadedCopiesAndRetriesSamePage() = runTest {
        val first = JSONObject().put("locationName", "A").put("processType", "在架")
        val second = JSONObject().put("locationName", "A").put("processType", "借出")
        val pages = mutableListOf<Int>()
        val controller = CatalogueAccess.Guest.controller(this, { null }, {}) { op, body ->
            assertEquals("items", op)
            pages += body.getInt("page")
            when (pages.size) {
                1 -> items(JSONArray().put(first), 2)
                2 -> ok(JSONObject.NULL)
                else -> items(JSONArray().put(second), 2)
            }
        }
        controller.open(book(0))
        runCurrent()
        assertEquals(1, controller.state.value.groups.single().available)
        controller.copies()
        runCurrent()
        assertTrue(controller.state.value.copiesError)
        assertEquals(1, controller.state.value.holdings!!.rows.size)
        assertEquals(1, controller.state.value.groups.single().available)
        assertTrue(controller.state.value.confirmedStock.isEmpty())
        controller.copies()
        runCurrent()
        assertEquals(listOf(1, 2, 2), pages)
        assertFalse(controller.state.value.copiesError)
        assertEquals(1, controller.state.value.groups.single().loaned)
    }
}
