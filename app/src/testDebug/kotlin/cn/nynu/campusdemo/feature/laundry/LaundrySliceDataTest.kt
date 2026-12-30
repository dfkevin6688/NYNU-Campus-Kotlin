package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaundrySliceDataTest {
    @Test fun upstreamRepliesReuseExistingSuccessAndErrorMapping() {
        val ok = LaundryReadReplies.from(JSONObject().put("code", 0).put("data", JSONObject().put("storeList", JSONArray())))
        assertTrue(ok is LaundryReadReply.Ok)
        assertEquals(0, (ok as LaundryReadReply.Ok).data.getJSONArray("storeList").length())
        assertTrue(LaundryReadReplies.from(JSONObject().put("code", 200).put("data", JSONObject()).put("data", JSONObject())) is LaundryReadReply.Ok)
        assertTrue(LaundryReadReplies.from(JSONObject().put("code", 0)) is LaundryReadReply.Ok)
        assertEquals(LaundryReadReply.Unauthorized, LaundryReadReplies.from(JSONObject().put("code", 401)))
        val stopped = LaundryReadReplies.from(JSONObject().put("code", 2005).put("msg", "fixture"))
        assertTrue(stopped is LaundryReadReply.Unavailable)
        assertTrue((stopped as LaundryReadReply.Unavailable).reason.contains("22:30"))
        val stoppedByMessage = LaundryReadReplies.from(JSONObject().put("code", -1).put("msg", "设备已停用"))
        assertTrue(stoppedByMessage is LaundryReadReply.Unavailable)
        assertTrue((stoppedByMessage as LaundryReadReply.Unavailable).reason.contains("已停用"))
        val rate = LaundryReadReplies.from(JSONObject().put("code", 429).put("msg", "fixture"))
        assertEquals(LaundryReadReply.Failed("请求太频繁，请稍后重试"), rate)
        assertEquals(LaundryReadReply.Failed("U净返回了无法读取的结果"), LaundryReadReplies.from(JSONObject().put("code", -999)))
        assertTrue(LaundryReadReplies.from(null) is LaundryReadReply.Failed)
        val supplied = LaundryReadReplies.from(JSONObject().put("code", 1002).put("msg", "合成参数错误"))
        assertEquals(LaundryReadReply.Failed("请求参数不对"), supplied)
    }
}
