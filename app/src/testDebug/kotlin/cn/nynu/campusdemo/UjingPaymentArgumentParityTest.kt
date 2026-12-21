package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UjingPaymentArgumentParityTest {
    private fun ok(data: JSONObject) = JSONObject().put("code", 0).put("data", data)
    private fun channel(name: String, branch: String? = "fixture") =
        JSONObject().put("channel", name).put("branchType", branch ?: JSONObject.NULL)
    private fun methods(vararg choices: JSONObject) =
        ok(JSONObject().put("channels", JSONArray(choices.toList())))

    @Test fun deniedMethodOrExpiredSessionNeverWalksOtherChannels() {
        val denied = JSONObject().put("code", 403)
        assertSame(denied, UjingResponseBoundary.paymentArguments(denied, "example") {
            error("failed list must not initiate lookup")
        })
        val calls = mutableListOf<String>()
        val expired = JSONObject().put("code", 401)
        val result = UjingResponseBoundary.paymentArguments(
            methods(channel("alipay"), channel("alipayF2F")), "example"
        ) {
            calls += it.getValue("channel")
            expired
        }
        assertSame(expired, result)
        assertEquals(listOf("alipay"), calls)
    }

    @Test fun supportedReadyChannelWinsWithoutTryingUnknownChoices() {
        val options = methods(channel("other"), channel("alipay", null), channel("alipay"), channel("alipayF2F"))
        val calls = mutableListOf<String>()
        val result = UjingResponseBoundary.paymentArguments(options, "example") { input ->
            val name = input.getValue("channel")
            calls += name
            assertEquals("example", input["orderId"])
            if (name == "alipay") ok(JSONObject().put("payInfo", JSONObject().put("orderInfo", "fixture")))
            else ok(JSONObject().put("skipPay", true))
        }
        assertEquals(listOf("alipay", "alipayF2F"), calls)
        assertEquals("alipayF2F", result.getJSONObject("data").getString("channel"))
    }

    @Test fun existingFirstOrderInfoFallbackAndNoChannelErrorArePreserved() {
        val result = UjingResponseBoundary.paymentArguments(
            methods(channel("alipayF2F"), channel("alipay")), "example"
        ) { input -> ok(JSONObject().put("orderInfo", "fixture-" + input["channel"])) }
        assertEquals("alipayF2F", result.getJSONObject("data").getString("channel"))
        assertTrue(result.getJSONObject("data").getBoolean("hasOrderInfo"))
        val noChannel = UjingResponseBoundary.paymentArguments(methods(channel("other")), "example") {
            error("unsupported fixture channel")
        }
        assertEquals(-998, noChannel.getInt("code"))
    }
}
