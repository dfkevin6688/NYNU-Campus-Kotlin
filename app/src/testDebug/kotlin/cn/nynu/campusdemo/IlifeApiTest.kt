package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Pure regressions for the migrated IlifeApi wire helpers; no network or account data is used. */
class IlifeApiTest {
    @Test fun md5MatchesKnownDigests() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", IlifeApi.md5("abc"))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", IlifeApi.md5(""))
    }

    @Test fun loginSignKeepsTheExistingWireFormula() {
        // md5("authCode=123456&un=13800000000" + SALT); synthetic numbers only.
        assertEquals("f1b398f7d99e586bbb5a3186e4eeb1b3", IlifeApi.loginSign("13800000000", "123456"))
    }

    @Test fun captchaUrlKeepsTheExistingShape() {
        assertEquals("https://i.ilife798.com/api/v1/captcha/?s=0.123&r=1700000000000",
            IlifeApi.captchaUrl("0.123", 1_700_000_000_000L))
    }

    @Test fun signatureFailureOnlyMatchesSignatureMessages() {
        assertTrue(IlifeApi.isSignatureFailure(JSONObject().put("msg", "验签失败")))
        assertTrue(IlifeApi.isSignatureFailure(JSONObject().put("msg", "签名错误")))
        assertFalse(IlifeApi.isSignatureFailure(JSONObject().put("msg", "操作太频繁")))
        assertFalse(IlifeApi.isSignatureFailure(JSONObject().put("code", -98)))
        assertFalse(IlifeApi.isSignatureFailure(null))
    }

    @Test fun gatewayIsTheKotlinApiWithThreeScoreCandidates() {
        val gateway: IlifeGateway = IlifeApi
        assertSame(IlifeApi, gateway)
        assertEquals(3, IlifePointsFlow.CANDIDATE_COUNT)
        assertEquals("https://i.ilife798.com/api/v1", IlifeApi.BASE)
    }
}
