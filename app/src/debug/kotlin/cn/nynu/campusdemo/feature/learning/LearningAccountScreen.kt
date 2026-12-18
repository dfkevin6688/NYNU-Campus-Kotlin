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
)

private enum class LearningAccountConfirm { ForgetPassword, ClearCredentials }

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
) {
    val presentation = learningAccountPresentation(state)
    val validation = state.form.validate()
    var confirm by remember { mutableStateOf<LearningAccountConfirm?>(null) }
    val focus = LocalFocusManager.current

    var relogin by remember(state.status) { mutableStateOf(false) }
    val formVisible = presentation.showForm && (!presentation.showConnectedAction || relogin)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            CampusServiceBar("学习通账号", actions.back)
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).imePadding()
                    .verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusCard(state, presentation, progress, feedback, actions, relogin) {
                    if (relogin) {
                        focus.clearFocus()
                        actions.editPassword("")
                    }
                    relogin = !relogin
                }
                if (formVisible) LoginFormCard(state, presentation, validation, actions, focus)
                if (!state.busy && (!formVisible || state.credentials.settingsRemember || state.credentials.autoRenew)) {
                    CredentialSettingsCard(state, presentation, actions, formVisible) { forget ->
                        confirm = if (forget) LearningAccountConfirm.ForgetPassword else LearningAccountConfirm.ClearCredentials
                    }
                }
            }
        }
    }

    confirm?.let { pending ->
        val forget = pending == LearningAccountConfirm.ForgetPassword
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (forget) "忘记已保存密码？" else "清除本机凭据？") },
            text = {
                Text(
                    if (forget) {
                        "将清除本机保存的学习通密码并关闭自动续登，保留“记住密码”偏好；下次登录成功后才会重新保存。"
                    } else {
                        "将删除本机保存的学习通密码、自动续登与“记住密码”偏好；已登录的学习通会话不受影响。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        if (forget) actions.forgetPassword() else actions.clearCredentials()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(if (forget) "忘记密码" else "清除凭据") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun StatusCard(
    state: LearningAccountState,
    presentation: LearningAccountPresentation,
    progress: String,
    feedback: String?,
    actions: LearningAccountScreenActions,
    relogin: Boolean,
    toggleLogin: () -> Unit,
) {
    Glass {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(presentation.statusTitle, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                Text(presentation.statusDetail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (presentation.showConnectedAction) {
                FilledTonalButton(onClick = toggleLogin, enabled = !state.busy,
                    contentPadding = PaddingValues(horizontal = 14.dp)) {
                    Text(if (relogin) "取消" else "重新登录")
                }
            }
        }
        if (state.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (progress.isNotBlank()) {
                Text(
                    progress,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.verifying) {
            OutlinedButton(
                onClick = actions.cancelVerification,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("取消验证") }
        }
        if (state.status == LearningAccountStatus.Error && state.error != null) {
            TextButton(onClick = actions.dismissError, modifier = Modifier.heightIn(min = 48.dp)) { Text("知道了") }
        }
        if (feedback != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    feedback,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = actions.dismissFeedback, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("知道了")
                }
            }
        }
        if (state.notice != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    state.notice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = actions.dismissNotice, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("知道了")
                }
            }
        }

    }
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
private fun CredentialSettingsCard(
    state: LearningAccountState,
    presentation: LearningAccountPresentation,
    actions: LearningAccountScreenActions,
    compact: Boolean,
    onConfirm: (forget: Boolean) -> Unit,
) {
    var manage by remember(compact) { mutableStateOf(false) }
    Glass {
        if (compact) {
            TextButton(onClick = { manage = !manage }, modifier = Modifier.fillMaxWidth()) {
                Text(if (manage) "收起账号设置" else "管理已保存的账号")
            }
            if (!manage) return@Glass
        }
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
            detail = if (state.credentials.autoRenew) "登录过期后自动续登，验证需手动完成" else presentation.autoRenewDetail,
            checked = state.credentials.autoRenew,
            enabled = presentation.autoRenewSwitchEnabled,
            role = Role.Switch,
            onCheckedChange = actions.setAutoRenew,
        )
        if (!compact && (presentation.canForgetPassword || presentation.canClearCredentials)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(.08f))
            TextButton(onClick = { manage = !manage }, modifier = Modifier.fillMaxWidth()) {
                Text(if (manage) "收起密码管理" else "管理本机密码")
            }
        }
        if (manage && presentation.canForgetPassword) {
            OutlinedButton(onClick = { onConfirm(true) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("忘记已保存密码")
            }
        }
        if (manage && presentation.canClearCredentials) {
            TextButton(onClick = { onConfirm(false) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("清除本机凭据")
            }
        }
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
