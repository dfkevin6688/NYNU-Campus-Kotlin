package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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

    @Test fun gatewayIsTheKotlinApi() {
        val gateway: IlifeGateway = IlifeApi
        assertSame(IlifeApi, gateway)
        assertEquals("https://i.ilife798.com/api/v1", IlifeApi.BASE)
    }
}
