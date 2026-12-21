package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReadOnlyWebReplyTest {
    @Test fun libraryHandlerMayBeMissingButDormUsesItsOriginalDirectCall() {
        assertEquals(
            """window.libraryResult && window.libraryResult("local-1",null,"")""",
            ReadOnlyWebReply.librarySearch("local-1", null, null),
        )
        assertEquals(
            """window.powerResult("local-1",null,"")""",
            ReadOnlyWebReply.dormReading("local-1", null, ""),
        )
    }

    @Test fun idAndIssueRoundTripAsStringsAndThePayloadStaysAnObject() {
        val id = "合成索引\"一\\二"
        val issue = "合成消息\n下一行\""
        val data = JSONObject().put("n", 0).put("label", "合成")
        for (js in listOf(
            ReadOnlyWebReply.librarySearch(id, data, issue),
            ReadOnlyWebReply.dormReading(id, data, issue),
        )) {
            val decoded = JSONArray("[" + js.substringAfter('(').dropLast(1) + "]")
            assertEquals(3, decoded.length())
            assertEquals(id, decoded.getString(0))
            assertEquals(0, decoded.getJSONObject(1).getInt("n"))
            assertEquals("合成", decoded.getJSONObject(1).getString("label"))
            assertEquals(issue, decoded.getString(2))
        }
    }

    @Test fun emptyResultIsDifferentFromTheStringNamedNull() {
        val js = ReadOnlyWebReply.dormReading("read", null, "null")
        val args = JSONArray("[" + js.substringAfter('(').dropLast(1) + "]")
        assertTrue(args.isNull(1))
        assertEquals("null", args.getString(2))
    }

    @Test fun dormErrorEnvelopePreservesKeysAndOptionalValues() {
        val withText = ReadOnlyWebReply.dormIssue("busy", "合成繁忙")
        assertEquals("busy", withText.getString("code"))
        assertEquals("合成繁忙", withText.getString("error"))
        val empty = ReadOnlyWebReply.dormIssue("", null)
        assertEquals("", empty.getString("code"))
        assertFalse(empty.has("error"))
    }
}
