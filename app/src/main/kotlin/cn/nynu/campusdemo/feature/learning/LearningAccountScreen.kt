package cn.nynu.campusdemo.feature.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glass
import cn.nynu.campusdemo.CampusServiceBar

/** 登录/管理页向宿主发出的回调（全部由 `LearningAccountMachine` 动作驱动）。 */
internal data class LearningAccountScreenActions(
    val back: () -> Unit,
    val editPhone: (String) -> Unit,
    val editPassword: (String) -> Unit,
    val setFormRemember: (Boolean) -> Unit,
    val submit: () -> Unit,
    val cancelVerification: () -> Unit,
    val setRemember: (Boolean) -> Unit,
    val setAutoRenew: (Boolean) -> Unit,
    val forgetPassword: () -> Unit,
    val clearCredentials: () -> Unit,
    val dismissError: () -> Unit,
    val dismissNotice: () -> Unit,
    val dismissFeedback: () -> Unit,
    val refreshStatus: () -> Unit,
)

/**
 * 学习通原生登录/管理页（Compose）。状态来自 [LearningAccountState]；本页只做展示与回调，
 * 不直接访问网络/WebView/凭据库。官方登录、验证码/安全验证与取消由宿主挂载的官方 `AccountSync` 面板完成；
 * 验证面板可见时宿主会隐藏本页覆盖层，让官方 WebView 接管。
 *
 * 触控区：返回/取消/次要按钮 ≥48dp，主按钮 ≥52dp，开关行 ≥56dp；密码输入默认掩码且不在日志/状态摘要中出现。
 * 文案是新的原生文案，不沿用旧 `account-flow.js` 页面。
 */
@Composable
internal fun LearningAccountScreen(
    state: LearningAccountState,
    progress: String,
    feedback: String?,
    actions: LearningAccountScreenActions,
    checking: Boolean = false,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            CampusServiceBar("学习通账号", actions.back)
            LearningAccountBody(state, progress, feedback, actions,
                Modifier.fillMaxWidth().weight(1f).imePadding()
                    .verticalScroll(rememberScrollState()).padding(bottom = 24.dp), checking)
        }
    }
}

/**
 * 登录/管理页的实际内容（状态卡 + 登录表单 + 凭据设置），独立账号窗口与「我的 → 学习通账号」底部菜单共用。
 * 调用方负责外层容器与滚动（窗口里整页可滚；底部菜单由 `ProfileSheet` 的滚动列承载）。
 */
@Composable
internal fun LearningAccountBody(
    state: LearningAccountState,
    progress: String,
    feedback: String?,
    actions: LearningAccountScreenActions,
    modifier: Modifier = Modifier,
    checking: Boolean = false,
) {
    val presentation = learningAccountPresentation(state)
    val validation = state.form.validate()
    val focus = LocalFocusManager.current

    var relogin by remember(state.status) { mutableStateOf(false) }
    val formVisible = presentation.showForm && (!presentation.showConnectedAction || relogin)
    val settingsVisible = !state.busy && (!formVisible || state.credentials.settingsRemember || state.credentials.autoRenew)
    val color = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 账号状态与凭据开关：沿用「学校统一认证」底部菜单的版式——纯文本标题/说明 + 状态胶囊、
        // 细分隔线、标题+说明+Switch 的开关行、FilledTonalButton，而不是一张张大圆角 Glass 卡片。
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(presentation.statusTitle, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium)
                    Text(presentation.statusDetail, color = color.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
                Surface(shape = RoundedCornerShape(50), color = color.primary.copy(alpha = .09f)) {
                    Text(learningAccountStatusChip(state.status),
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        color = color.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
            if (state.busy || checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (progress.isNotBlank()) Text(progress, style = MaterialTheme.typography.bodySmall,
                    color = color.onSurfaceVariant)
            }
            if (state.verifying) {
                OutlinedButton(onClick = actions.cancelVerification,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("取消验证") }
            }
            if (feedback != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(feedback, style = MaterialTheme.typography.bodyMedium, color = color.error,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.dismissFeedback, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("知道了")
                    }
                }
            }
            val stateError = state.error
            if (state.status == LearningAccountStatus.Error && stateError != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stateError, style = MaterialTheme.typography.bodyMedium, color = color.error,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.dismissError, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("知道了")
                    }
                }
            }
            val stateNotice = state.notice
            if (stateNotice != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stateNotice, style = MaterialTheme.typography.bodyMedium, color = color.primary,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = actions.dismissNotice, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("知道了")
                    }
                }
            }
            if (settingsVisible || (!formVisible && !state.busy)) {
                HorizontalDivider(color = color.onSurface.copy(alpha = .08f))
            }
            if (settingsVisible) {
                ToggleRow(
                    title = "记住密码",
                    detail = if (state.credentials.saved) "密码已在本机加密保存" else presentation.rememberDetail,
                    checked = state.rememberChecked,
                    enabled = presentation.rememberSwitchEnabled,
                    role = Role.Switch,
                    onCheckedChange = actions.setRemember,
                )
                ToggleRow(
                    title = "自动续登",
                    detail = if (state.credentials.autoRenew) "登录过期后自动续登，验证需手动完成"
                    else presentation.autoRenewDetail,
                    checked = state.credentials.autoRenew,
                    enabled = presentation.autoRenewSwitchEnabled,
                    role = Role.Switch,
                    onCheckedChange = actions.setAutoRenew,
                )
            }
            // 与「学校统一认证」已登录面板一致：重新登录（左，FilledTonalButton）+ 刷新登录状态（右，Button）。
            if (!formVisible && !state.busy) {
                val enabled = !checking
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (presentation.showConnectedAction) {
                        FilledTonalButton(onClick = {
                            focus.clearFocus()
                            actions.editPassword("")
                            relogin = true
                        }, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                            enabled = enabled, contentPadding = PaddingValues(10.dp)) {
                            Text("重新登录")
                        }
                    }
                    Button(onClick = actions.refreshStatus,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp), enabled = enabled,
                        contentPadding = PaddingValues(10.dp)) {
                        Text("刷新登录状态")
                    }
                }
            }
        }
        if (formVisible) {
            LoginFormCard(state, presentation, validation, actions, focus)
            if (presentation.showConnectedAction) {
                TextButton(onClick = {
                    focus.clearFocus()
                    actions.editPassword("")
                    relogin = false
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.busy) {
                    Text("取消重新登录")
                }
            }
        }
    }
}

/** 状态胶囊文案（与「学校统一认证」面板的状态胶囊同款）。 */
private fun learningAccountStatusChip(status: LearningAccountStatus): String = when (status) {
    LearningAccountStatus.Connected -> "已登录"
    LearningAccountStatus.ReauthRequired -> "需验证"
    LearningAccountStatus.Authorizing -> "登录中"
    LearningAccountStatus.AwaitingVerification -> "待验证"
    LearningAccountStatus.Error -> "未完成"
    LearningAccountStatus.SavedCredentials, LearningAccountStatus.SignedOut -> "未登录"
}

@Composable
private fun LoginFormCard(
    state: LearningAccountState,
    presentation: LearningAccountPresentation,
    validation: LearningFormValidation,
    actions: LearningAccountScreenActions,
    focus: FocusManager,
) {
    val busy = state.busy
    val submit = {
        if (!busy) {
            focus.clearFocus()
            actions.submit()
        }
    }
    Glass {
        Text(
            presentation.formTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        OutlinedTextField(
            value = state.form.phone,
            onValueChange = actions.editPhone,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("手机号") },
            singleLine = true,
            enabled = !busy,
            isError = validation.phoneError != null && state.form.phone.isNotEmpty(),
            supportingText = {
                val issue = validation.phoneError
                Text(
                    if (issue != null && state.form.phone.isNotEmpty()) issue else "学习通绑定的手机号",
                )
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
            shape = RoundedCornerShape(16.dp),
        )
        OutlinedTextField(
            value = state.form.password,
            onValueChange = actions.editPassword,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("密码") },
            singleLine = true,
            enabled = !busy,
            isError = validation.passwordError != null && state.form.password.isNotEmpty(),
            supportingText = {
                val issue = validation.passwordError
                Text(
                    if (issue != null && state.form.password.isNotEmpty()) {
                        issue
                    } else {
                        "密码仅提交给学习通官方。"
                    },
                )
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            shape = RoundedCornerShape(16.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = state.form.remember,
                enabled = !busy,
                role = Role.Checkbox,
                onValueChange = actions.setFormRemember,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = state.form.remember, onCheckedChange = null, enabled = !busy)
            Spacer(Modifier.width(10.dp))
            Text("在本机加密记住密码", style = MaterialTheme.typography.bodyMedium)
        }
        Button(
            onClick = submit,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            enabled = !busy,
        ) { Text(presentation.submitLabel) }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    role: Role,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(
            value = checked,
            enabled = enabled,
            role = role,
            onValueChange = onCheckedChange,
        ).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
