package cn.nynu.campusdemo.feature.hot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HOT-01：只有最新榜单请求要求代理重新验证，历史快照/历史目录/下架名单保持原缓存口径。 */
class HotRequestCachePolicyTest {
    @Test
    fun onlyLatestTopicsRequestsAddNoCacheHeaders() {
        assertTrue(isHotLatestPath("/v1/hot/topics"))
        assertTrue(isHotLatestPath("/v1/hot/topics?t=1"))
        assertFalse(isHotLatestPath("/v1/hot/topics?snapshot=12"))
        assertFalse(isHotLatestPath("/v1/hot/history?limit=20"))
        assertFalse(isHotLatestPath("/v1/hot/hidden"))

        val base = mapOf<String, String?>("X-Client" to "synthetic", "Accept" to null)
        val latest = hotRequestHeaders(base, "/v1/hot/topics")
        assertEquals("no-cache", latest["Cache-Control"])
        assertEquals("no-cache", latest["Pragma"])
        assertEquals("synthetic", latest["X-Client"])
        assertNull("null env headers are not turned into values", latest["Accept"])

        val snapshot = hotRequestHeaders(base, "/v1/hot/topics?snapshot=12")
        assertNull(snapshot["Cache-Control"])
        assertFalse(snapshot.containsKey("Pragma"))
        assertEquals("synthetic", snapshot["X-Client"])

        val history = hotRequestHeaders(base, "/v1/hot/history?limit=20")
        assertNull(history["Cache-Control"])
    }
}
