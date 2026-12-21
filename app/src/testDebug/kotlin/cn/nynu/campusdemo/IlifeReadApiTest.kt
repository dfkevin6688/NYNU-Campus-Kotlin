package cn.nynu.campusdemo

import java.io.IOException
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeReadApiTest {
    private data class Call(val path: String, val query: List<Pair<String, String>>?, val session: String)

    @Test fun readOperationsPreserveQueryOrderBlankInputsAndNullMap() {
        val calls = mutableListOf<Call>()
        val response = JSONObject().put("code", "denied-fixture")
        val client = IlifeReadApi { path, query, session ->
            calls += Call(path, query?.toList(), session)
            response
        }
        assertSame(response, client.deviceStatus(" synthetic identifier ", "sample-session"))
        assertSame(response, client.bills("sample-session"))
        assertSame(response, client.bills("sample-session", -2))
        assertSame(response, client.deviceHome("", "sample-session"))
        assertSame(response, client.billFull(" synthetic bill ", "sample-session"))
        assertSame(response, client.scoreLedger("sample-session"))
        assertSame(response, client.scoreBalance("sample-session"))
        assertEquals(listOf(
            listOf("did" to " synthetic identifier "),
            listOf("page" to "1", "size" to "3"),
            listOf("page" to "-2", "size" to "3"),
            listOf("did" to ""),
            listOf("id" to " synthetic bill "),
            listOf("page" to "0", "size" to "50", "hasCount" to "1", "src" to ""),
            null,
        ), calls.map { it.query })
        assertEquals(6, calls.map { it.path }.toSet().size)
        assertTrue(calls.all { it.session == "sample-session" })
    }

    @Test fun readErrorsArePropagatedWithoutRetryOrReinterpretingDenial() {
        var count = 0
        val failure = IOException("synthetic read failure")
        val client = IlifeReadApi { _, _, _ -> count++; throw failure }
        val thrown = assertThrows(IOException::class.java) { client.billFull("synthetic", "sample-session") }
        assertSame(failure, thrown)
        assertEquals(1, count)
    }

    @Test fun dailySpendUsesSameFirstPageResultAndDoesNotCycleOnEmptyResponse() {
        val pages = mutableListOf<String?>()
        val day = LocalDate.of(2030, 2, 1)
        val client = IlifeReadApi { _, query, _ ->
            pages += query?.get("page")
            JSONObject().put("code", 0).put("data", JSONArray())
        }
        val baseline = LegacyWaterDaily.calculate(day, java.time.ZoneId.of("Asia/Shanghai")) {
            JSONObject().put("code", 0).put("data", JSONArray())
        }
        val first = client.bills("sample-session")
        val result = client.spendOn("sample-session", day, first)
        assertEquals(baseline.toString(), result.toString())
        assertEquals(listOf("1"), pages)
    }
}
