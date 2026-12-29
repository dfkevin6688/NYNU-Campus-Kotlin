package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterHomeSummary
import cn.nynu.campusdemo.feature.home.utilityProjection

class WaterHomeSummaryTest {
    private fun previews(input: JSONObject) = waterHomeSummary(input).getJSONArray("rows")
    private fun text(input: JSONObject, index: Int) = previews(input).getJSONObject(index).getString("detail")

    @Test fun unknownEmptyAndMalformedBatchesRemainDifferent() {
        assertEquals("尚未读取",text(JSONObject(),0))
        assertEquals("暂无记录",text(JSONObject().put("bills",JSONArray()),0))
        assertEquals("账单格式异常，请刷新",text(JSONObject().put("bills",JSONArray().put(false)),0))
        assertEquals("暂无收藏",text(JSONObject(),1))
    }

    @Test fun onlyCurrentVisiblePreviewsAndStableAccountSafeDisplay() {
        val bills = JSONArray()
            .put(JSONObject().put("id","secret-1").put("payment",0).put("scoreDiscount",JSONArray().put(2))
                .put("msg","水控/直饮机设备(A点)").put("time",1_735_689_600L))
            .put(JSONObject().put("payment",JSONObject.NULL).put("time",-1))
            .put(JSONObject().put("payment",50).put("msg","水控/直饮机设备(too far)"))
        val input = JSONObject().put("bills",bills)
        assertEquals("纯积分 · 1/1 08:00 · A点\n未提供 · 饮水消费",text(input,0))
        assertFalse(previews(input).toString().contains("secret-1"))
        assertEquals("water-recent-list",previews(input).getJSONObject(0).getString("action"))
    }

    @Test fun currentFavoriteShownFirstWithoutLeakingItsOpaqueKey() {
        val devices = JSONObject()
            .put("000001",JSONObject().put("favorite",true).put("label","甲"))
            .put("000002",JSONObject().put("favorite",true).put("label","乙"))
        val input = JSONObject().put("devices",devices).put("current","000002")
        assertEquals("乙 · 当前设备\n甲", text(input,1))
        assertFalse(previews(input).toString().contains("000002"))
        assertNull(utilityProjection("ujing","homeSummary",input))
    }
}
