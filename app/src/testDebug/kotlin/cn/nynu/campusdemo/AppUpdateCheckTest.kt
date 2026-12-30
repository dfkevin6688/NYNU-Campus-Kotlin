package cn.nynu.campusdemo

import cn.nynu.campusdemo.update.updateCheckResult

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckTest {
    @Test
    fun unpublishedManifestIsNotReportedAsUpToDate() {
        val missing = updateCheckResult(JSONObject().put("published", false), null)
        assertFalse(missing.available)
        assertEquals("暂未提供版本信息", missing.message)

        val nullData = updateCheckResult(null, null)
        assertFalse(nullData.available)
        assertEquals("检查失败，可重试", nullData.message)
    }

    @Test
    fun sameVersionHigherVersionTimeoutAndRequiredAreDistinguished() {
        val latest = updateCheckResult(JSONObject().put("available", false), null)
        assertFalse(latest.available)
        assertEquals("当前已是最新版本", latest.message)

        val newer = updateCheckResult(
            JSONObject().put("available", true).put("versionName", "0.2.5"), null,
        )
        assertTrue(newer.available)
        assertEquals("0.2.5", newer.targetVersion)
        assertEquals("发现新版本 0.2.5", newer.message)

        val required = updateCheckResult(
            JSONObject().put("available", true).put("versionName", "0.2.6").put("required", true), null,
        )
        assertTrue(required.available)
        assertEquals("发现新版本 0.2.6（建议更新）", required.message)

        val timeout = updateCheckResult(null, "请求超时")
        assertFalse(timeout.available)
        assertTrue(timeout.message.startsWith("检查失败，可重试"))
        assertTrue(timeout.message.contains("请求超时"))

        val old = updateCheckResult(null, "upgrade_required")
        assertEquals("当前版本过低，请重新安装最新版", old.message)
    }
}
