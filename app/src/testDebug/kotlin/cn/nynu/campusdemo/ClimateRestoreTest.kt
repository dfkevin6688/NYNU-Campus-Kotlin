package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.home.Climate

class ClimateRestoreTest {
    @Test
    fun validBoundaryRoundTrips() {
        val min = Climate(false, "dry", 16, "high", 7, 6, 0, false, 31, 0)
        val max = Climate(true, "auto", 30, "low", 11, 0, 1, true, 0, 2)
        assertEquals(min, Climate.restore(min.json()))
        assertEquals(max, Climate.restore(max.json()))
    }

    @Test
    fun invalidValuesFallbackAndClamp() {
        val c = Climate.restore("""{"power":false,"mode":"turbo","temp":99,"fan":"max","swingV":8,"swingH":9,"variant":2,"modelA":false,"options":99,"displayTemp":9}""")
        assertEquals(false, c.power)
        assertEquals("cool", c.mode)
        assertEquals(30, c.temp)
        assertEquals("auto", c.fan)
        assertEquals(1, c.swingV)
        assertEquals(0, c.swingH)
        assertEquals(1, c.variant)
        assertEquals(false, c.modelA)
        assertEquals(31, c.options)
        assertEquals(1, c.displayTemp)
    }

    @Test
    fun malformedAndLowBoundsRecover() {
        assertEquals(Climate(), Climate.restore("{"))
        assertEquals(Climate(), Climate.restore(""))
        val low = Climate.restore("""{"temp":15,"options":-1}""")
        assertEquals(16, low.temp)
        assertEquals(0, low.options)
    }
}
