package cn.nynu.campusdemo.feature.profile

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.IlifePrefsStore
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.ServiceKind
import cn.nynu.campusdemo.openService

/** 「我的 → 其他服务账号」里可管理账号的服务。 */
internal enum class OtherServiceAccount { Ujing, Water }

/**
 * 其他服务账号的底部管理菜单：沿用「学校统一认证 / 学习通账号」版式（状态标题 + 说明 + 状态胶囊、
 * 细分隔线、左右两个按钮），只管理本机保存的该服务登录状态，不直接进入服务页面（登录时才跳转）。
 */
@Composable
internal fun OtherServiceAccountSheet(account: OtherServiceAccount, dismiss: () -> Unit) {
    when (account) {
        OtherServiceAccount.Ujing -> UjingAccountSheet(dismiss)
        OtherServiceAccount.Water -> WaterAccountSheet(dismiss)
    }
}

internal fun servicePhoneMask(raw: String): String {
    val value = raw.trim()
    return when {
        Regex("^1\\d{10}$").matches(value) -> value.take(3) + "****" + value.takeLast(4)
        value.length > 4 -> value.take(2) + "****" + value.takeLast(2)
        value.isNotEmpty() -> "****"
        else -> ""
    }
}

@Composable
private fun AccountHeader(title: String, detail: String, chip: String) {
    val color = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = color.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Surface(shape = RoundedCornerShape(50), color = color.primary.copy(alpha = .09f)) {
            Text(chip, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                color = color.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun AccountSheetColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content)
}

@Composable
private fun AccountMessage(text: String, failed: Boolean) {
    if (text.isBlank()) return
    Text(text, style = MaterialTheme.typography.bodyMedium,
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

@Composable
private fun SignOutDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
        },
    )
}

// ---------------------------------------------------------------- U净洗衣机

@Composable
private fun UjingAccountSheet(dismiss: () -> Unit) {
    val context = LocalContext.current
    val backend = remember(context) { UjingVaultSessionBackend(context.applicationContext) }
    var revision by remember { mutableIntStateOf(0) }
    val session = remember(revision) { runCatching { backend.session() }.getOrNull() }
    val signedIn = session?.signedIn == true
    val phone = servicePhoneMask(session?.phone.orEmpty())
    var message by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<UjingConfirm?>(null) }
    val scope = rememberCoroutineScope()
    val openService = {
        dismiss()
        context.openService(ServiceKind.LAUNDRY)
    }
    fun signOutThen(then: () -> Unit) {
        if (working) return
        working = true
        message = ""
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { backend.signOut() }.getOrDefault(false) }
            working = false
            if (ok) {
                revision++
                failed = false
                message = "已退出 U净账号"
                then()
            } else {
                failed = true
                message = "退出登录失败，请重试"
            }
        }
    }
    ProfileSheet("U净洗衣机账号", dismiss) {
        AccountSheetColumn {
            AccountHeader(
                title = if (signedIn) "已登录 U净洗衣机" else "未登录 U净洗衣机",
                detail = when {
                    signedIn && phone.isNotEmpty() -> "账号 $phone，登录状态加密保存在本机"
                    signedIn -> "登录状态加密保存在本机"
                    else -> "登录后可在服务页查看洗衣机、收藏与下单"
                },
                chip = if (signedIn) "已登录" else "未登录",
            )
            AccountMessage(message, failed)
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
            if (signedIn) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = { confirm = UjingConfirm.Relogin },
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                        enabled = !working, contentPadding = PaddingValues(10.dp)) { Text("重新登录") }
                    OutlinedButton(onClick = { confirm = UjingConfirm.Logout },
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                        enabled = !working, contentPadding = PaddingValues(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text("退出登录")
                    }
                }
            } else {
                Button(onClick = openService, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !working, contentPadding = PaddingValues(10.dp)) { Text("去登录") }
            }
        }
        when (confirm) {
            UjingConfirm.Logout -> SignOutDialog(
                title = "退出 U净账号？",
                text = "将清除本机保存的 U净登录状态与当前订单缓存，不会取消已提交的洗衣订单，也不影响校园账号和其他服务。",
                confirmLabel = "退出登录",
                onConfirm = { confirm = null; signOutThen {} },
                onDismiss = { confirm = null },
            )
            UjingConfirm.Relogin -> SignOutDialog(
                title = "重新登录 U净账号？",
                text = "将先退出当前账号并打开 U净登录页；本机订单缓存会被清除，不会取消已提交的洗衣订单。",
                confirmLabel = "重新登录",
                onConfirm = { confirm = null; signOutThen(openService) },
                onDismiss = { confirm = null },
            )
            null -> Unit
        }
    }
}

private enum class UjingConfirm { Logout, Relogin }

// ---------------------------------------------------------------- 慧生活喝水

private fun readWaterAccount(context: Context): Pair<String, Boolean> {
    @Suppress("UNCHECKED_CAST")
    val raw = runCatching { LearningVault(context.applicationContext, "ilife").read() }.getOrNull()
    val pair = (raw as? Array<String?>) ?: return "" to false
    return try {
        pair.getOrNull(0).orEmpty() to !pair.getOrNull(1).isNullOrEmpty()
    } finally {
        pair.fill(null)
    }
}

private fun clearWaterAccount(context: Context, vault: LearningVault, expected: Long): Boolean =
    cn.nynu.campusdemo.IlifePrefsStore(context, vault).forgetSession(expected)

@Composable
private fun WaterAccountSheet(dismiss: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    val (rawPhone, signedIn) = remember(revision) { readWaterAccount(context) }
    val phone = servicePhoneMask(rawPhone)
    var message by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<WaterConfirm?>(null) }
    val scope = rememberCoroutineScope()
    val openService = {
        dismiss()
        context.openService(ServiceKind.WATER)
    }
    fun clearThen(then: () -> Unit) {
        if (working) return
        working = true
        message = ""
        val vault = LearningVault(context.applicationContext, "ilife")
        val expected = vault.revision()
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { clearWaterAccount(context, vault, expected) }.getOrDefault(false)
            }
            working = false
            if (ok) {
                revision++
                failed = false
                message = "已退出慧生活账号"
                then()
            } else {
                failed = true
                message = "退出登录失败，请重试"
            }
        }
    }
    ProfileSheet("慧生活喝水账号", dismiss) {
        AccountSheetColumn {
            AccountHeader(
                title = if (signedIn) "已登录慧生活" else "未登录慧生活",
                detail = when {
                    signedIn && phone.isNotEmpty() -> "账号 $phone，登录凭证加密保存在本机"
                    signedIn -> "登录凭证加密保存在本机"
                    else -> "登录需要手机号 + 图形码 + 短信码"
                },
                chip = if (signedIn) "已登录" else "未登录",
            )
            AccountMessage(message, failed)
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
            if (signedIn) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = { confirm = WaterConfirm.Relogin },
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                        enabled = !working, contentPadding = PaddingValues(10.dp)) { Text("重新登录") }
                    OutlinedButton(onClick = { confirm = WaterConfirm.Logout },
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                        enabled = !working, contentPadding = PaddingValues(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text("退出登录")
                    }
                }
            } else {
                Button(onClick = openService, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !working, contentPadding = PaddingValues(10.dp)) { Text("去登录") }
            }
        }
        when (confirm) {
            WaterConfirm.Logout -> SignOutDialog(
                title = "退出慧生活账号？",
                text = "将删除本机保存的慧生活登录凭证并清除今日喝水统计，不影响校园账号和其他服务。",
                confirmLabel = "退出登录",
                onConfirm = { confirm = null; clearThen {} },
                onDismiss = { confirm = null },
            )
            WaterConfirm.Relogin -> SignOutDialog(
                title = "重新登录慧生活账号？",
                text = "将先删除本机慧生活登录凭证并清除今日喝水统计，然后打开慧生活登录页。",
                confirmLabel = "重新登录",
                onConfirm = { confirm = null; clearThen(openService) },
                onDismiss = { confirm = null },
            )
            null -> Unit
        }
    }
}

private enum class WaterConfirm { Logout, Relogin }
