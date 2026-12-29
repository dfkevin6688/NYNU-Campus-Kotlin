package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterBillDetail
import cn.nynu.campusdemo.feature.home.utilityProjection

class WaterBillViewTest {
    private fun rows(input: JSONObject): Map<String, String> {
        val items = waterBillDetail(input)!!.getJSONArray("rows")
        return (0 until items.length()).associate { index ->
            items.getJSONObject(index).let { it.getString("label") to it.getString("value") }
        }
    }

    @Test fun confirmedDetailKeepsZeroDiscountAndReferenceWithoutNumberInvention() {
        val bill = JSONObject().put("time", 1_735_689_600L).put("location", "旧位置").put("payment", 35)
        val input = JSONObject().put("bill", bill).put("liters", 0)
            .put("detail", JSONObject().put("payment", 0).put("discount", 0)
                .put("deviceName", "新位置").put("brand", "品牌").put("model", "X").put("reference", "fixture-ref"))
        val actual = rows(input)
        assertEquals("2025/1/1 08:00:00", actual["时间"])
        assertEquals("新位置", actual["设备"])
        assertEquals("品牌 X", actual["型号"])
        assertEquals("0.00 L", actual["本次接水量"])
        assertEquals("¥0.00", actual["原价"])
        assertEquals("¥0.00", actual["实付"])
        assertEquals("fixture-ref", actual["支付单号"])
        assertEquals(actual, rows(input.put("bill", bill.put("time", 1_735_689_600_000L))))
    }

    @Test fun partialOrInconsistentValuesNeverFillInUnconfirmedAmount() {
        val input = JSONObject().put("bill", JSONObject().put("location", "A点")
            .put("payment", 100).put("time", 9_000_000_000_000_000L)).put("liters", "NaN")
            .put("detail", JSONObject().put("payment", 1.005).put("discount", -2).put("reference", " "))
        val actual = rows(input)
        assertEquals("时间未提供", actual["时间"])
        assertEquals("A点", actual["设备"])
        assertEquals("本机未记录", actual["本次接水量"])
        assertEquals("未提供", actual["原价"])
        assertEquals("未提供", actual["优惠"])
        assertEquals("¥1.00", actual["实付"])
        assertNull(actual["支付单号"])
    }

    @Test fun failureShowsOnlyCachedFieldsAndAcceptsKnownLegitimateAggregate() {
        val bill = JSONObject().put("payment", "2.60")
            .put("scoreDiscount", JSONArray().put("1.30").put("bad").put(0).put(-2))
        val failed = JSONObject().put("bill", bill).put("failed", true)
        val actual = rows(failed)
        assertEquals("¥2.60", actual["账单实付"])
        assertEquals("¥1.30", actual["积分抵扣"])
        assertEquals("¥3.90", actual["原价"])
        assertEquals("未能读取详情，显示已有账单记录。", waterBillDetail(failed)!!.getString("note"))
        assertNull(actual["支付单号"])
        bill.put("scoreDiscount", JSONArray().put(JSONObject()).put("bad"))
        assertEquals("未提供", rows(failed)["积分抵扣"])
        assertEquals("明细暂未提供", rows(failed)["原价"])
    }

    @Test fun routesNewOperationThroughWaterOnlyAndRejectsMissingObject() {
        val data = JSONObject().put("bill", JSONObject())
        assertEquals("未提供", utilityProjection("water","billDetail",data)!!
            .getJSONArray("rows").getJSONObject(5).getString("value"))
        assertNull(utilityProjection("ujing","billDetail",data))
        assertNull(utilityProjection("water","billDetail",JSONObject().put("bill", "")))
    }
}
