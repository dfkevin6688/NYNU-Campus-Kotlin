package cn.nynu.campusdemo.feature.learning

import cn.nynu.campusdemo.HomeworkRequestOptions
import java.time.LocalDate
import java.time.ZoneId
import java.util.function.UnaryOperator
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * 原生登录/管理页的纯展示、入口与端口映射测试（合成数据；不依赖 Android/Compose/网络/真实账号）。
 * 覆盖：
 *  - 7 个状态 → 新原生文案/按钮/开关可用性（LearningAccountUiModel）；
 *  - 任务页入口 `login`/`manage`/`account`；
 *  - `LearningVault.status()` 位图 → LearningCredentials；
 *  - native 学习缓存 ↔ LearningSession / 登录成功缓存变换；
 *  - 登录 catalog scope（只取目录、不读作业）；
 *  - 官方 `AccountSync` 结果 → LearningAuthOutcome（成功/失败/取消/超时/空结果）。
 */
class LearningAccountUiModelTest {
    private val syncedAt = 1_700_000_000_000L

    @Test
    fun presentationCoversEveryStatusWithNativeCopyAndActionFlags() {
        val signedOut = learningAccountPresentation(LearningAccountState())
        assertEquals("未登录学习通", signedOut.statusTitle)
        assertEquals("使用手机号和学习通密码登录，登录后同步本期待办。", signedOut.statusDetail)
        assertEquals("登录学习通", signedOut.formTitle)
        assertEquals("登录", signedOut.submitLabel)
        assertTrue(signedOut.showForm)
        assertFalse(signedOut.showConnectedAction)
        assertFalse(signedOut.canForgetPassword)
        assertFalse(signedOut.canClearCredentials)
        assertFalse(signedOut.autoRenewSwitchEnabled)
        assertTrue(signedOut.rememberSwitchEnabled)
        assertEquals("未开启；登录成功后不会保存密码，并会清除本机旧密码。", signedOut.rememberDetail)
        assertEquals("需要先保存密码才能开启。", signedOut.autoRenewDetail)

        val saved = learningAccountPresentation(LearningAccountState(credentials = LearningCredentials(saved = true)))
        assertEquals("已保存学习通密码", saved.statusTitle)
        assertTrue(saved.canForgetPassword)
        assertTrue(saved.canClearCredentials)
        assertTrue(saved.autoRenewSwitchEnabled)
        assertEquals("已在本机加密保存密码，自动续登未开启。", saved.rememberDetail)
        assertEquals("已关闭；会话失效后需手动重新登录。", saved.autoRenewDetail)

        val connected = learningAccountPresentation(
            LearningAccountState(
                credentials = LearningCredentials(saved = true, autoRenew = true),
                session = LearningSession(connected = true, lastSyncedAt = syncedAt),
            ),
        )
        assertEquals("已连接学习通", connected.statusTitle)
        assertEquals("上次同步：11月15日 06:13", connected.statusDetail)
        assertTrue(connected.showConnectedAction)
        assertTrue(connected.showForm)
        assertEquals("重新登录学习通", connected.formTitle)
        assertEquals("重新登录", connected.submitLabel)
        assertEquals("已在本机加密保存密码，自动续登已开启。", connected.rememberDetail)
        assertTrue(connected.autoRenewDetail.contains("自动续登"))
        assertEquals("11月15日 06:13", learningAccountTime(syncedAt, ZoneId.of("Asia/Shanghai")))
        assertNull(learningAccountTime(0))
        assertNull(learningAccountTime(null))

        val reauth = learningAccountPresentation(
            LearningAccountState(
                credentials = LearningCredentials(saved = true),
                session = LearningSession(connected = true, reauthRequired = true, lastSyncedAt = syncedAt),
            ),
        )
        assertEquals("学习通会话已失效", reauth.statusTitle)
        assertTrue(reauth.statusDetail.contains("11月15日 06:13"))
        assertEquals("重新登录学习通", reauth.formTitle)
        assertTrue(reauth.showForm)

        val authorizing = learningAccountPresentation(
            LearningAccountState(
                phase = LearningAuthPhase.Authorizing,
                session = LearningSession(connected = true, lastSyncedAt = syncedAt),
            ),
        )
        assertEquals("正在登录学习通…", authorizing.statusTitle)
        assertFalse("进行中隐藏表单", authorizing.showForm)
        assertFalse(authorizing.rememberSwitchEnabled)
        assertFalse(authorizing.autoRenewSwitchEnabled)
        assertFalse(authorizing.canForgetPassword)
        assertFalse(authorizing.canClearCredentials)

        val verifying = learningAccountPresentation(LearningAccountState(phase = LearningAuthPhase.Verifying))
        assertEquals("等待完成学习通验证", verifying.statusTitle)
        assertEquals("请在官方验证页面完成验证码或安全验证。", verifying.statusDetail)
        assertFalse(verifying.showForm)

        val failed = learningAccountPresentation(LearningAccountState(error = "密码错误，请重试"))
        assertEquals("登录未完成", failed.statusTitle)
        assertEquals("密码错误，请重试", failed.statusDetail)
        assertTrue("失败后保留表单可重试", failed.showForm)
        assertEquals("登录学习通", failed.formTitle)

        // 只有「记住」待保存标记（未保存密码）：可清除，但不能忘记密码/开自动续登
        val rememberPending = learningAccountPresentation(
            LearningAccountState(credentials = LearningCredentials(remember = true)),
        )
        assertTrue(rememberPending.canClearCredentials)
        assertFalse(rememberPending.canForgetPassword)
        assertFalse(rememberPending.autoRenewSwitchEnabled)
        assertEquals("已开启，下次密码登录成功后加密保存。", rememberPending.rememberDetail)
    }

    @Test
    fun entryCommandsAndAliasCoverNativeAccountPage() {
        for (command in listOf("login", "manage", "account")) {
            assertTrue("expected entry for $command", isLearningAccountCommand(command))
        }
        for (command in listOf(null, "", "sync", "full", "scope", "automatic", "choose:[]", "task-0", "LOGIN")) {
            assertFalse("unexpected entry for $command", isLearningAccountCommand(command))
        }
    }

    @Test
    fun vaultStatusBitsMapToCredentialFacts() {
        val off = learningCredentialsFromStatus(0)
        assertEquals(LearningCredentials(saved = false, remember = false, autoRenew = false), off)
        assertFalse(off.settingsRemember)
        assertFalse(off.canAutoRenew)

        val pending = learningCredentialsFromStatus(4)
        assertEquals(LearningCredentials(saved = false, remember = true, autoRenew = false), pending)
        assertTrue(pending.settingsRemember)
        assertFalse(pending.canAutoRenew)

        val savedNoRenew = learningCredentialsFromStatus(5)
        assertEquals(LearningCredentials(saved = true, remember = true, autoRenew = false), savedNoRenew)
        assertTrue(savedNoRenew.settingsRemember)
        assertTrue(savedNoRenew.canAutoRenew)

        val savedRenew = learningCredentialsFromStatus(7)
        assertEquals(LearningCredentials(saved = true, remember = true, autoRenew = true), savedRenew)
        assertTrue(savedRenew.canAutoRenew)

        // 不可达原始位按 LocalVault 语义归一化：已保存必有记住；自动续登只在已保存时有效。
        assertEquals(LearningCredentials(saved = true, remember = true, autoRenew = false), learningCredentialsFromStatus(1))
        assertEquals(LearningCredentials(saved = false, remember = false, autoRenew = false), learningCredentialsFromStatus(2))
        assertEquals(LearningCredentials(saved = true, remember = true, autoRenew = true), learningCredentialsFromStatus(3))
    }

    @Test
    fun nativeCacheFactsAndLoginSuccessTransformMirrorLearningCache() {
        assertEquals(LearningSession(), learningAccountSession(null))
        assertEquals(
            LearningSession(connected = true, reauthRequired = false, lastSyncedAt = null),
            learningAccountSession(JSONObject().put("connected", true)),
        )
        val cache = JSONObject()
            .put("scope", "s")
            .put("connected", true)
            .put("authRequired", true)
            .put(
                "homework",
                JSONObject().put("synced", syncedAt.toDouble()).put("items", JSONArray().put(JSONObject().put("title", "x"))),
            )
        assertEquals(
            LearningSession(connected = true, reauthRequired = true, lastSyncedAt = syncedAt),
            learningAccountSession(cache),
        )
        // 非法/空 synced 忽略
        assertEquals(
            LearningSession(connected = true),
            learningAccountSession(JSONObject().put("connected", true).put("homework", JSONObject().put("synced", 0))),
        )
        assertEquals(
            LearningSession(connected = true),
            learningAccountSession(JSONObject().put("connected", true).put("homework", JSONObject().put("synced", "x"))),
        )

        // 登录成功：仅当前 scope 的 connected/authRequired 更新；旧待办/pick 保留（等下次同步覆盖）。
        val updated = learningAccountConnectedState(cache, "s")
        assertTrue(updated.getBoolean("connected"))
        assertFalse(updated.getBoolean("authRequired"))
        assertEquals("s", updated.getString("scope"))
        assertEquals(syncedAt, updated.getJSONObject("homework").optLong("synced"))
        assertEquals(1, updated.getJSONObject("homework").getJSONArray("items").length())

        // 不同 scope 的旧缓存不迁移；空缓存也可标记已连接。
        val otherScope = learningAccountConnectedState(cache, "other")
        assertTrue(otherScope.getBoolean("connected"))
        assertFalse(otherScope.getBoolean("authRequired"))
        assertEquals("other", otherScope.getString("scope"))
        assertFalse(otherScope.has("homework"))
        assertTrue(learningAccountConnectedState(null, "s").getBoolean("connected"))
    }

    @Test
    fun loginOptionsSelectCatalogOnlyReadForAccountPage() {
        val raw = learningAccountLoginOptions(LocalDate.of(2026, 9, 7))
        val parsed = HomeworkRequestOptions.parse(raw, UnaryOperator { it })
        assertTrue("登录页只取课程目录/确认登录，不读作业", parsed.catalog)
        assertFalse(parsed.full)
        assertNull(parsed.selected)
        assertEquals(LocalDate.of(2026, 9, 7), parsed.scope?.start)
        assertTrue(parsed.scope!!.names.isEmpty())
    }

    @Test
    fun officialAccountSyncResultsMapToModuleOutcomes() {
        val data = JSONObject().put("remembered", true).put("synced", syncedAt)
        assertEquals(
            LearningAuthOutcome.Success(remembered = true, syncedAt = syncedAt),
            learningAccountOutcome(data, "", false),
        )
        // remembered 缺省/非布尔或 synced 无效时按空处理
        assertEquals(
            LearningAuthOutcome.Success(remembered = null, syncedAt = syncedAt),
            learningAccountOutcome(JSONObject().put("synced", syncedAt), "", false),
        )
        assertEquals(
            LearningAuthOutcome.Success(remembered = null, syncedAt = null),
            learningAccountOutcome(JSONObject().put("remembered", "yes").put("synced", 0), "", false),
        )
        // catalog 成功结果通常只有 courseCatalog/remembered
        assertEquals(
            LearningAuthOutcome.Success(remembered = true, syncedAt = null),
            learningAccountOutcome(JSONObject().put("remembered", true).put("courseCatalog", JSONArray()), null, false),
        )

        // 失败：官方 auth → 需要重新登录；非 auth → 普通失败；issue 优先于 data。
        assertEquals(
            LearningAuthOutcome.Failed("密码错误", reauthRequired = true),
            learningAccountOutcome(null, "密码错误", true),
        )
        assertEquals(
            LearningAuthOutcome.Failed("网络连接失败，请重试", reauthRequired = false),
            learningAccountOutcome(null, "网络连接失败，请重试", false),
        )
        assertEquals(
            LearningAuthOutcome.Failed("密码错误", reauthRequired = true),
            learningAccountOutcome(data, " 密码错误 ", true),
        )

        // 取消/超时单独归类，不置 reauth（即便官方 auth=true）。
        assertEquals(
            LearningAuthOutcome.Cancelled("已取消学习通验证"),
            learningAccountOutcome(null, "已取消学习通验证", true),
        )
        assertEquals(
            LearningAuthOutcome.TimedOut("学习通验证超时，请重新登录"),
            learningAccountOutcome(null, "学习通验证超时，请重新登录", true),
        )
        assertEquals(
            LearningAuthOutcome.TimedOut("读取超过响应时间，请重试"),
            learningAccountOutcome(null, "读取超过响应时间，请重试", false),
        )
        assertEquals(
            LearningAuthOutcome.TimedOut("学习通同步已达总时限，停在：读取课程"),
            learningAccountOutcome(null, "学习通同步已达总时限，停在：读取课程", false),
        )

        // data 为空且无 issue：失败；不把 auth 吞掉。
        assertEquals(
            LearningAuthOutcome.Failed("学习通未返回登录结果，请重试", reauthRequired = false),
            learningAccountOutcome(null, null, false),
        )
        assertEquals(
            LearningAuthOutcome.Failed("学习通未返回登录结果，请重试", reauthRequired = true),
            learningAccountOutcome(null, "   ", true),
        )
    }
}
