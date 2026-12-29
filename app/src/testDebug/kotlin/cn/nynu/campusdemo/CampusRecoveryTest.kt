package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.CampusRecovery
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.timetable.dispatchCampusRecovery

class CampusRecoveryTest {
    private fun dispatch(state: CampusState): Pair<Int, Int> {
        var logout = 0
        var restore = 0
        dispatchCampusRecovery(state, { logout++ }, { restore++ })
        return logout to restore
    }

    @Test fun sameMessageDifferentReasonDispatchesByRecoveryType() {
        val text = "退出未完成，请重试清理本机登录信息。"
        val logoutState = CampusState(LoginState.ReadFailure, message = text, recovery = CampusRecovery.RetryLogout)
        val restoreState = CampusState(LoginState.ReadFailure, message = text, recovery = CampusRecovery.RetryRestore)
        assertEquals(CampusRecovery.RetryLogout, logoutState.recoveryAction)
        assertEquals(CampusRecovery.RetryRestore, restoreState.recoveryAction)
        assertEquals("重试退出", logoutState.recoveryButtonLabel)
        assertEquals("重新读取", restoreState.recoveryButtonLabel)
        assertEquals(1 to 0, dispatch(logoutState))
        assertEquals(0 to 1, dispatch(restoreState))
    }

    @Test fun sameReasonDifferentMessagesEmptyAndNonChineseStayStable() {
        val messages = listOf("退出未完成", "未完成退出，请重试", "", "logout failed: retry cleanup")
        for (message in messages) {
            val state = CampusState(LoginState.ReadFailure, message = message, recovery = CampusRecovery.RetryLogout)
            assertEquals("message=$message", 1 to 0, dispatch(state))
            assertEquals("message=$message", "重试退出", state.recoveryButtonLabel)
        }
        for (message in messages) {
            val state = CampusState(LoginState.ReadFailure, message = message, recovery = CampusRecovery.RetryRestore)
            assertEquals("message=$message", 0 to 1, dispatch(state))
            assertEquals("message=$message", "重新读取", state.recoveryButtonLabel)
        }
    }

    @Test fun busyAndNonFailureStatesDoNotDispatchAndPendingMarkerNeverRestores() {
        val busy = CampusState(LoginState.ReadFailure, progress = "正在退出校园账号", recovery = CampusRecovery.RetryLogout)
        assertEquals(CampusRecovery.None, busy.recoveryAction)
        assertEquals(0 to 0, dispatch(busy))
        assertTrue(busy.recoveryButtonLabel.isEmpty())

        val coldPendingLogout = CampusState(
            LoginState.ReadFailure, message = "退出未完成，请重试清理本机登录信息。", recovery = CampusRecovery.RetryLogout,
        )
        // 待清理时普通恢复为 0 次：只派发 logout，不派发 restore。
        val (logout, restore) = dispatch(coldPendingLogout)
        assertEquals(1, logout)
        assertEquals(0, restore)

        val normalReadFailure = CampusState(LoginState.ReadFailure, message = "课表缓存读取失败，可重试或重新同步。", recovery = CampusRecovery.RetryRestore)
        assertEquals(0 to 1, dispatch(normalReadFailure))

        val signedIn = CampusState(LoginState.SignedIn, message = "退出未完成", recovery = CampusRecovery.RetryLogout)
        assertEquals(CampusRecovery.None, signedIn.recoveryAction)
        assertEquals(0 to 0, dispatch(signedIn))
    }
}
