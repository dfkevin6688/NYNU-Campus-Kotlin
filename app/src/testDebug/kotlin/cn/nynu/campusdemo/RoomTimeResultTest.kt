package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.parseAnswer

class RoomTimeResultTest {
    private fun raw(vararg rows: Pair<String,String>, empty: Boolean = false) = JSONObject()
        .put("roomCells",JSONArray(rows.map { JSONArray(listOf(it.first,it.second)) })).put("explicitEmpty",empty)

    @Test fun foldsDuplicateLabelsAndStableNumericOrderingWithoutFakeCapacity() {
        val response = parseAnswer(raw("区甲　区甲101" to "60","同容量" to "120","区甲101" to "120",
            "未知教室" to "未提供","溢出示例" to "999999999999999999999999999999",
            "区乙" to "20"),"time")
        assertEquals(listOf("区甲101" to "120","同容量" to "120","区乙" to "20","未知教室" to "",
            "溢出示例" to ""),response.free)
        assertFalse(response.more)
    }

    @Test fun explicitEmptyIsNotInferredFromAnEmptyOrCorruptTable() {
        assertTrue(parseAnswer(raw(empty=true),"time").free.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { parseAnswer(raw(),"time") }
        assertThrows(IllegalArgumentException::class.java) { parseAnswer(raw(" " to "15"),"time") }
        val malformed = JSONObject().put("explicitEmpty",true).put("roomCells",JSONArray().put(JSONArray().put(17).put("10")))
        assertThrows(IllegalArgumentException::class.java) { parseAnswer(malformed,"time") }
        assertThrows(IllegalArgumentException::class.java) { parseAnswer(raw(empty=true).put("explicitEmpty","true"),"time") }
    }

    @Test fun capsUniqueRowsAfterRanking() {
        val input = (0..1000).map { "Room-$it" to "$it" }.toTypedArray()
        val answer = parseAnswer(raw(*input),"time")
        assertTrue(answer.more)
        assertEquals(1000,answer.free.size)
        assertEquals("Room-1000",answer.free.first().first)
        assertEquals("Room-1",answer.free.last().first)
    }
}
