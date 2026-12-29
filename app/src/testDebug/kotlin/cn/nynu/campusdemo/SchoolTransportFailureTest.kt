package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.SchoolTransportFailure
import cn.nynu.campusdemo.feature.academic.schoolSyncMessage

class SchoolTransportFailureTest {
    @Test fun forbiddenUsesActualStageWithoutGuessingCredentialFailure() {
        val areas = mapOf("authserver.nynu.edu.cn" to "学校统一认证", "vpn.nynu.edu.cn" to "学校 VPN 入口",
            "ehall.nynu.edu.cn" to "学校门户", "nysyjw.nynu.edu.cn" to "教务系统")
        for ((host, label) in areas) {
            val message = schoolSyncMessage(false, null, false, SchoolTransportFailure(host, 403))
            assertTrue(message.startsWith(label))
            assertTrue(message.contains("HTTP 403"))
            assertTrue(message.contains("不能确认密码错误"))
            assertFalse(message.contains(host))
        }
    }

    @Test fun timeoutRateLimitAndOtherHttpStatusesHaveDifferentExplanations() {
        for ((code, detail) in listOf(401 to "当前会话", 429 to "过于频繁", 502 to "暂时异常", 404 to "加载失败")) {
            val result = SchoolTransportFailure(null, code).message()
            assertTrue(result.contains("HTTP $code") && result.contains(detail))
        }
        assertTrue(SchoolTransportFailure(null, timeout = true).message().contains("响应超时"))
        assertTrue(SchoolTransportFailure(null).message().contains("检查网络"))
    }

    @Test fun rawOriginAndErrorBodyAreNotEchoed() {
        val raw = "https://untrusted.invalid/page?sample=synthetic"
        val text = schoolSyncMessage(false, raw, false, SchoolTransportFailure(raw, 403))
        assertFalse(text.contains(raw))
        assertTrue(text.startsWith("学校页面"))
    }

    @Test fun manualVerificationIsNotReportedAsExpiredSession() {
        assertEquals("学校要求手动验证，请在「我的」登录后再试。",
            schoolSyncMessage(false, "官方登录页需要手动确认，已停止自动续登", true, null))
    }

    @Test fun explicitRejectionAndGoodDataAreStillDistinctFromTransportFailure() {
        val network = SchoolTransportFailure(null, 403)
        assertEquals("", schoolSyncMessage(true, "", false, network))
        assertEquals("校园账号或密码有误，请重新输入。", schoolSyncMessage(false, "校园账号或密码有误，请重新输入", true, network))
        assertEquals("教务页未能确认学号，请重新登录。", schoolSyncMessage(false, "无法核对", false, network))
        assertEquals("学校会话不可用，请重新登录。", schoolSyncMessage(false, "", true, network))
    }
}
