package cn.nynu.campusdemo.feature.water

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaterDidTest {
    @Test fun extractsDidFromTerminalQr() {
        assertEquals("861089059523416", waterDidFrom("https://i.hnkzy.com/q/1/861089059523416"))
        assertEquals("861089059523416", waterDidFrom("  https://i.hnkzy.com/q/2/861089059523416\n"))
    }

    @Test fun acceptsBareNumericCode() {
        assertEquals("861089059523416", waterDidFrom("861089059523416"))
    }

    @Test fun rejectsOtherMachineQrAndBlank() {
        assertNull(waterDidFrom("http://app.littleswan.com/u_download.html?type=Ujing&uuid=0000000000000A0007604202108260005334"))
        assertNull(waterDidFrom(""))
        assertNull(waterDidFrom("12345"))
    }
}
