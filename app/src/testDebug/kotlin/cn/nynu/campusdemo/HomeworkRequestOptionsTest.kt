package cn.nynu.campusdemo

import java.time.LocalDate
import java.util.Locale
import java.util.function.UnaryOperator
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeworkRequestOptionsTest {
    private val normalize = UnaryOperator<String> { it.uppercase(Locale.ROOT) }

    @Test fun validDecodeRetainsOriginalNamesAndDeduplicatesSelectedIds() {
        val raw = """{"catalog":true,"full":true,"start":"2030-03-04","names":["Al"," Al "],"selected":["01:02","1:2:3","01:02"]}"""
        val got = HomeworkRequestOptions.parse(raw, normalize)
        assertTrue(got.catalog && got.full)
        assertEquals(setOf("01:02", "1:2:3"), got.selected)
        assertEquals(HomeworkRequestOptions.ScopeSeed(LocalDate.parse("2030-03-04"), listOf("Al", " Al ")), got.scope)
    }

    @Test fun anInvalidIdDiscardsOnlyTheUnfinishedSelectionAndStopsScopeParsing() {
        for (id in listOf("1:2:","１:1","1:1\n","1".repeat(21)+":2","1:2:3:4")) {
            val raw = JSONObject().put("catalog",true).put("full",true)
                .put("selected",JSONArray(listOf("1:2",id)))
                .put("start","2030-03-04").put("names",JSONArray(listOf("kept only in a valid scope")))
            val got = HomeworkRequestOptions.parse(raw.toString(),normalize)
            assertTrue(got.catalog && got.full)
            assertNull(got.selected)
            assertNull(got.scope)
        }
    }

    @Test fun emptyCollectionsAreDistinctFromAbsentOrOversizedSelections() {
        val empty = JSONObject().put("selected",JSONArray())
            .put("names",JSONArray()).put("start","2030-03-04")
        val parsedEmpty = HomeworkRequestOptions.parse(empty.toString(),normalize)
        assertEquals(emptySet<String>(),parsedEmpty.selected)
        assertEquals(emptyList<String>(),parsedEmpty.scope!!.names)
        assertNull(HomeworkRequestOptions.parse("{}",normalize).selected)
        for (count in listOf(512,513)) {
            val body = JSONObject(empty.toString()).put("selected",JSONArray(List(count){"1:2"}))
            val selection = HomeworkRequestOptions.parse(body.toString(),normalize)
            assertEquals(if (count == 512) setOf("1:2") else null,selection.selected)
            assertNotNull(selection.scope)
        }
    }

    @Test fun laterBadLabelOrDateDoesNotEraseAlreadyAcceptedManualIds() {
        for (fields in listOf(
            """{"start":"2030-02-30","names":["x"]}""",
            """{"start":"2030-03-04","names":[42]}""",
            """{"start":"","names":["x"]}""",
            JSONObject().put("start","2030-03-04").put("names",JSONArray(List(257){"x"})).toString()
        )) {
            val raw = JSONObject(fields).put("selected",JSONArray(listOf("1:2"))).put("full",true)
            val got = HomeworkRequestOptions.parse(raw.toString(),normalize)
            assertTrue(got.full)
            assertEquals(setOf("1:2"),got.selected)
            assertNull(got.scope)
        }
    }

    @Test fun inputLimitsPreserveTheExistingEarlyBoundaries() {
        val small = """{"catalog":true}"""
        assertTrue(HomeworkRequestOptions.parse(small.padEnd(48_000), normalize).catalog)
        assertFalse(HomeworkRequestOptions.parse(small.padEnd(48_001), normalize).catalog)
        val parsed = HomeworkRequestOptions.parse(JSONObject().put("selected",JSONArray(listOf("1:2", "1:2"))).toString(),normalize)
        assertEquals(setOf("1:2"), parsed.selected)
    }
}
