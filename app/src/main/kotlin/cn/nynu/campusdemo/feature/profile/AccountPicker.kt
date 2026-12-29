package cn.nynu.campusdemo.feature.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AccountPicker(
    current: String,
    accounts: List<String>,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val normalizedCurrent = current.trim().lowercase()
    val uniqueAccounts = remember(accounts) {
        accounts.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }
    var removeTarget by remember { mutableStateOf<String?>(null) }
    var switchingAccount by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "学校账号管理") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "列表只记录登录过的学号。保存的密码仅供当前账号使用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (uniqueAccounts.isEmpty()) {
                    Text(
                        text = "暂无已保存的账号",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(uniqueAccounts, key = { it }) { account ->
                            AccountRow(
                                account = account,
                                isCurrent = account == normalizedCurrent,
                                onSelect = { if (normalizedCurrent.isEmpty()) onSelect(account) else switchingAccount = account },
                                onRemove = { removeTarget = account },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "切换账号会先退出登录并清理当前账号在本机保存的数据，之后需重新认证。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (normalizedCurrent.isEmpty()) onSelect("") else switchingAccount = "" }) {
                Text(text = "登录其他账号")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "关闭")
            }
        },
    )

    val target = removeTarget
    if (target != null) {
        val removingCurrent = target == normalizedCurrent
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = {
                Text(text = if (removingCurrent) "退出并移除当前账号" else "移除账号")
            },
            text = {
                Text(
                    text = if (removingCurrent) {
                        "“$target”为当前登录账号。移除后将退出登录并清理本机保存的该账号数据，需重新认证。确认继续？"
                    } else {
                        "确定要移除账号“$target”吗？"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeTarget = null
                        onRemove(target)
                    },
                    colors = if (removingCurrent) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                ) {
                    Text(text = if (removingCurrent) "退出并移除" else "确认移除")
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) {
                    Text(text = "取消")
                }
            },
        )
    }

    val next = switchingAccount
    if (next != null) {
        AlertDialog(
            onDismissRequest = { switchingAccount = null },
            title = { Text(text = "登录其他账号") },
            text = {
                Text(text = "将退出当前账号并清除本机课程、教务记录和服务登录状态。洗衣或接水订单不会取消，请先处理未完成订单。确认切换？")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        switchingAccount = null
                        onSelect(next)
                    },
                ) {
                    Text(text = "继续")
                }
            },
            dismissButton = {
                TextButton(onClick = { switchingAccount = null }) {
                    Text(text = "取消")
                }
            },
        )
    }
}

@Composable
private fun AccountRow(
    account: String,
    isCurrent: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        color = if (isCurrent) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (isCurrent) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isCurrent, onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isCurrent) {
                    Text(
                        text = "当前账号",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            TextButton(
                onClick = onRemove,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text(text = "移除")
            }
        }
    }
}
