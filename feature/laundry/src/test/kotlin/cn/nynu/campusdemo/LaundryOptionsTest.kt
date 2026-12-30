package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryOptions

class LaundryOptionsTest {
    private fun model(name: Any? = "M", basePrice: Any? = 100, promotionPrice: Any? = 0, time: Any? = 10, hide: Any? = false, isDefault: Any? = false) = JSONObject().apply {
        if (name != null) put("workModelName", name)
        put("basePrice", basePrice); put("promotionPrice", promotionPrice)
        put("time", time); put("hide", hide); put("isDefault", isDefault)
    }

    private fun input(vararg m: JSONObject) = JSONObject().put("models", JSONArray().apply { m.forEach { put(it) } })

    private fun rows(o: JSONObject) = o.getJSONArray("rows").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { it.getInt("index") to it.getLong("cents") } } }

    @Test fun firstVisibleDefault() {
        val o = laundryOptions(input(
            model(name="Hidden", hide=true),
            model(name="First", promotionPrice=150, basePrice=200, time=30),
            model(name="Second", promotionPrice=0, basePrice=300, time="45", isDefault="true"),
            model(name="Third", basePrice=100, isDefault="1")
        ))
        assertEquals(listOf(1 to 150L, 2 to 300L, 3 to 100L), rows(o))
        assertEquals(1, o.getInt("picked"))
    }

    @Test fun rejectsInvalidAmountsAndTimes() {
        val o = laundryOptions(input(
            model(name=""), model(name=null), model(name="HideNum", hide=1), model(name="HideStr", hide="true"),
            model(name="BadPriceFloat", promotionPrice=1.5), model(name="BadPriceNull", basePrice=JSONObject.NULL),
            model(name="BadPriceEmpty", basePrice=""), model(name="BadPriceNeg", basePrice=-5),
            model(name="BadTimeNull", time=JSONObject.NULL), model(name="BadTimeEmpty", time=""),
            model(name="BadTimeNaN", time="abc"), model(name="BadTimeNeg", time=-1),
            model(name="OK", basePrice=0, time=0, isDefault=true), model(name="Visible", hide=false, basePrice=50, time=5)
        ))
        assertEquals(listOf(12 to 0L, 13 to 50L), rows(o))
        assertEquals(0, o.getInt("picked"))
    }

    @Test fun prefersPositivePromotions() {
        val o = laundryOptions(input(
            model(name="P1", promotionPrice="200", basePrice="999"),
            model(name="P2", promotionPrice=0, basePrice=100),
            model(name="P3", promotionPrice=-5, basePrice=50, isDefault=1),
            model(name="P4", promotionPrice="", basePrice=70),
            model(name="P5", promotionPrice=JSONObject.NULL, basePrice=80, isDefault="1"),
            model(name="P6", promotionPrice=1.5, basePrice=90)
        ))
        assertEquals(listOf(0 to 200L, 1 to 100L, 2 to 50L, 3 to 70L, 4 to 80L), rows(o))
        assertEquals(2, o.getInt("picked"))
    }

    @Test fun doesNotPreselectWithoutDefault() {
        val o1 = laundryOptions(input(
            model(name="A", basePrice=10, time=5),
            model(name="B", basePrice=20, time=5),
            model(name="", basePrice=30, time=5)
        ))
        assertEquals(listOf(0 to 10L, 1 to 20L), rows(o1))
        assertEquals(-1, o1.getInt("picked"))

        val o2 = laundryOptions(input(model(name=""), model(name="Hidden", hide="1"), model(name="BadTime", time=-1)))
        assertEquals(emptyList<Pair<Int, Long>>(), rows(o2))
        assertEquals(-1, o2.getInt("picked"))
    }
}
