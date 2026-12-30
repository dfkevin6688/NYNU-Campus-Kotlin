package cn.nynu.campusdemo

import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class AcademicResultEnvelopeTest {
    @Test fun onlyLiteralJsNullMeansTheWholeReadIsStillPending() {
        assertNull(AcademicResultEnvelope.parse("null"))
        for (raw in arrayOf(null, " null ", "[1]", """{"result":"""))
            assertThrows(JSONException::class.java) { AcademicResultEnvelope.parse(raw) }
    }

    @Test fun aPresentEnvelopeSurvivesWhenTheResultItselfIsNotReady() {
        for (result in listOf("", ",\"result\":null", ",\"result\":[]", ",\"result\":42", ",\"result\":\"bad\"")) {
            val parsed = AcademicResultEnvelope.parse("""{"kind":"synthetic"$result}""")!!
            assertEquals("synthetic", parsed.document.getString("kind"))
            assertNull(parsed.result())
        }
    }

    @Test fun actualResultContainerAndErrorFieldsAreNotCoercedOrCopied() {
        val parsed = AcademicResultEnvelope.parse(
            """{"result":{"courses":[],"error":"fixture","code":"sample","extra":true}}"""
        )!!
        val payload = parsed.result()!!
        assertSame(parsed.document.getJSONObject("result"), payload)
        assertEquals(0, payload.getJSONArray("courses").length())
        assertEquals("fixture", payload.getString("error"))
        assertEquals("sample", payload.getString("code"))
        assertTrue(payload.getBoolean("extra"))
    }

    @Test fun expectedFieldPrecedenceMatchesTheNativeAndLegacyReaders() {
        val expected = AcademicResultEnvelope::expectedField
        assertEquals("classroom", expected(true, true, true))
        assertEquals("curriculum", expected(false, true, true))
        assertEquals("grades", expected(false, false, true))
        assertEquals("courses", expected(false, false, false))
    }
}
