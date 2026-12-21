package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class IlifeJsonEnvelopeTest {
    @Test fun validEnvelopePreservesTheValuesAndDoesNotTreatDenialAsSuccess() {
        val reply = IlifeJsonEnvelope.decode("""{"code":7,"data":{"name":"synthetic"}}""")
        assertEquals(7, reply.getInt("code"))
        assertEquals("synthetic", reply.getJSONObject("data").getString("name"))
    }

    @Test fun wrongJsonShapeOrMalformedTextIsNotAValidEmptyEnvelope() {
        for (body in listOf("", "[1]", "{invalid")) {
            assertThrows(JSONException::class.java) { IlifeJsonEnvelope.decode(body) }
        }
    }

    @Test fun limitRemainsInclusiveAndCountsJavaCharactersNotEncodedBytes() {
        val prefix = "{\"k\":\""
        val suffix = "\"}"
        val value = "中".repeat(200_000 - prefix.length - suffix.length)
        val exact = prefix + value + suffix
        assertEquals(200_000, exact.length)
        assertTrue(exact.toByteArray(Charsets.UTF_8).size > 200_000)
        assertEquals(value, IlifeJsonEnvelope.decode(exact).getString("k"))
        val thrown = assertThrows(IOException::class.java) { IlifeJsonEnvelope.decode(prefix + value + "中" + suffix) }
        assertEquals("too large", thrown.message)
    }

    @Test fun bodySizeFailurePrecedesJsonValidation() {
        val thrown = assertThrows(IOException::class.java) { IlifeJsonEnvelope.decode("x".repeat(200_001)) }
        assertEquals("too large", thrown.message)
    }
}
