package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.LibraryLoanContract

class LibraryLoanContractTest {
    private fun page(vararg rows: JSONObject, total: Any = rows.size, size: Any = rows.size) =
        JSONObject().put("rows", JSONArray(rows.toList())).put("size", size).put("total",total)
    private fun snapshot(current: JSONObject = page(), history: JSONObject = page()) =
        JSONObject().put("current", current).put("history", history)
    private fun loan(title: Any = "Synthetic") =
        JSONObject().put("title", title).put("loanId", "fake").put("normReturnDate", "2026-12-30")
    private fun decode(value: JSONObject) = LibraryLoanContract.read(value.toString())

    @Test fun knownEmptyIsDifferentFromAbsentOrNullData() {
        val empty = decode(snapshot())
        assertFalse(empty.has("error"))
        assertEquals(0, empty.getJSONArray("current").length())
        assertEquals(0, empty.getJSONArray("history").length())
        assertEquals("response", LibraryLoanContract.read("{}").getString("error"))
        assertEquals("response", decode(snapshot().put("history", JSONObject.NULL)).getString("error"))
    }

    @Test fun preservesTitlePriorityAndCountsWithoutLeakingOtherFields() {
        val list = page(JSONObject().put("title","").put("bookTitle","\uFEFF "+ "字".repeat(250))
            .put("titleName","not selected").put("loanId","  ").put("private","unneeded"), total = "4")
        val older = page(JSONObject().put("titleName", "Old").put("returnDate"," 2026-12-22 "), total = 0)
        val decoded = decode(snapshot(list, older).put("extra", "unneeded"))
        assertFalse(decoded.has("extra"))
        val first = decoded.getJSONArray("current").getJSONObject(0)
        assertFalse(first.has("private"))
        assertFalse(first.getBoolean("renewable"))
        assertEquals("字".repeat(240), first.getString("title"))
        assertEquals(4, decoded.getInt("currentTotal"))
        assertEquals(1, decoded.getInt("historyTotal"))
        assertEquals("2026-12-22", decoded.getJSONArray("history").getJSONObject(0).getString("returnedDate"))
    }

    @Test fun rejectsMalformedRowsRatherThanShowingSuccessfulEmptyData() {
        for (list in listOf(page(loan(), size = 0), page(loan(), total = 0.5), page(loan(" ")),
            page(loan(true).put("bookTitle", "not allowed to fall through")), page(loan(), total = -1),
            page(*Array(21) { loan() }))) {
            assertEquals("response", decode(snapshot(list)).getString("error"))
        }
        val partial = decode(snapshot(page(*Array(20) { loan() }, size = 23, total = 0)))
        assertEquals(23, partial.getInt("currentTotal"))
        assertEquals(20, partial.getJSONArray("current").length())
    }

    @Test fun explicitLoginErrorWinsEvenIfArraysExistAndOtherPayloadIsNotRetained() {
        val data = decode(snapshot().put("error", "login"))
        assertEquals("""{"error":"login"}""", data.toString())
        assertEquals("""{"error":"response"}""", LibraryLoanContract.read("""{"error":"details"}""").toString())
        assertEquals("response", LibraryLoanContract.read(" ".repeat(96_001)).getString("error"))
    }
}
