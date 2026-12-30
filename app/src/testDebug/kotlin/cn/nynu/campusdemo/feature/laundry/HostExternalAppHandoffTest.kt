package cn.nynu.campusdemo.feature.laundry

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.HostExternalAppHandoff

class HostExternalAppHandoffTest {
    @Test fun earlierIssuePreventsTargetApprovalLaunchAndReturn() {
        val issue = HostExternalAppHandoff.finish<String>("original", true, { error("no target") },
            { error("no return") }, { error("no task") }, { error("no fallback") },
            { error("no launch") }, { error("no opened state") })
        assertEquals("original", issue)
    }

    @Test fun rejectedTargetKeepsOriginalIssueAndSuppressesReturn() {
        val issue = HostExternalAppHandoff.finish<String>("", true,
            { HostExternalAppHandoff.Target(null, "original denial") }, { error("denied") },
            { error("no task") }, { error("no fallback") }, { error("no launch") }, { error("no opened state") })
        assertEquals("original denial", issue)
    }

    @Test fun approvedTargetIsPassedByIdentityAndOpenedIsReportedAfterStart() {
        val target = Any()
        val events = mutableListOf<String>()
        val issue = HostExternalAppHandoff.finish("", true,
            { events += "approved"; HostExternalAppHandoff.Target(target, "") },
            { events += "check return"; false }, { error("no task") }, { error("no fallback") },
            { assertSame(target, it); events += "launch" }, { events += "opened" })
        assertEquals("", issue)
        assertEquals(listOf("approved", "launch", "opened", "check return"), events)
    }

    @Test fun ordinaryLaunchFailureIsReportedAndUnrelatedFailureStillPropagates() {
        val target = Any()
        fun tryLaunching(launch: () -> Unit) = HostExternalAppHandoff.finish("", true,
            { HostExternalAppHandoff.Target(target, "") }, { error("failed launch") },
            { error("no task") }, { error("no fallback") }, { launch() }, { error("not opened") })
        assertEquals("无法打开支付宝，请查看原订单后重试", tryLaunching { throw SecurityException("synthetic") })
        val unrelated = IllegalStateException("synthetic")
        assertSame(unrelated, assertThrows(IllegalStateException::class.java) { tryLaunching { throw unrelated } })
    }

    @Test fun returnUsesExistingTaskThenTheApprovedPlatformFallbackAndReportsMissingApp() {
        val events = mutableListOf<String>()
        fun go(exists: Boolean, fallback: String?) = HostExternalAppHandoff.finish<String>("", false,
            { error("no external link") }, { true }, { events += "task"; exists },
            { events += "fallback"; fallback }, { events += "launch:$it" }, { events += "opened" })
        assertEquals("", go(true, "unused"))
        assertEquals(listOf("task", "opened"), events)
        events.clear()
        assertEquals("", go(false, "synthetic"))
        assertEquals(listOf("task", "fallback", "launch:synthetic", "opened"), events)
        events.clear()
        assertEquals("这台设备未安装支付宝", go(false, null))
        assertEquals(listOf("task", "fallback"), events)
    }

    @Test fun fallbackPlatformExceptionDoesNotReportOpened() {
        val issue = HostExternalAppHandoff.finish<String>("", false, { error("no link") },
            { true }, { false }, { "synthetic" }, { throw IllegalStateException() }, { error("not opened") })
        assertEquals("无法切回支付宝", issue)
    }
}
