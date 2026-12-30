package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 高清实景二级管理页（面板内切换；本地登录只控界面门槛，下载权限由服务端按设备凭据逐次校验）。 */
@Composable
internal fun HdManageContent(
    state: HdSheetState,
    onLogin: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onViewRaster: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var confirmDelete by remember { mutableStateOf(false) }
    val installed = state.installed
    val retryable = state.denied == HdDeniedReason.TEMP_UNAVAILABLE ||
        state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED || state.denied == HdDeniedReason.RATE_LIMITED
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "放大后能看清更多建筑细节，仅用于 45° 实景。下载后可离线查看。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("文件大小", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(
                state.sizeLabel ?: "11.6 MB",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }

        if (!state.loggedIn || state.denied == HdDeniedReason.LOGIN_REQUIRED) {
            val expired = state.loginExpired || state.denied == HdDeniedReason.LOGIN_REQUIRED
            if (expired) {
                Text(
                    "校内登录已过期，请重新登录校内账号后下载。",
                    style = MaterialTheme.typography.bodySmall, color = colors.error,
                )
            } else {
                Text(
                    "使用当前已登录的校园账号即可下载高清实景；下载权限由服务端按设备凭据校验，不上传学校密码或 Cookie。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = onLogin,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
            ) { Text(if (expired) "重新登录" else "登录后下载", fontWeight = FontWeight.Bold) }
        } else {
            when {
                state.denied == HdDeniedReason.UNAVAILABLE -> {
                    Text(
                        "暂未开放：高清实景下载服务尚未开启。当前不会发起下载，也不会模拟下载成功。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂未开放") }
                }
                state.denied == HdDeniedReason.TEMP_UNAVAILABLE -> {
                    Text(
                        state.message ?: "高清实景暂不可用，请稍后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.DEVICE_BLOCKED -> {
                    Text(
                        state.message ?: "当前设备已被限制下载高清实景，已保留当前底图/旧包。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("设备受限") }
                }
                state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED -> {
                    Text(
                        state.message ?: "设备凭据未登记或已失效，请完成设备初始化后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.RATE_LIMITED -> {
                    Text(
                        state.message ?: "请求过于频繁，请稍后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "重试") }
                }
                state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.requiresAppUpdate -> {
                    Text(
                        state.message ?: "当前应用版本过低，请先更新南师一览后再下载高清实景。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.error, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("请先更新应用") }
                }
                state.denied == HdDeniedReason.NOT_PUBLISHED -> {
                    Text(
                        state.message ?: "高清实景暂未发布，已保留当前底图。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂无资源") }
                }
                state.phase == HdDownloadPhase.VERIFYING -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    Text(
                        "正在校验并安装高清实景…",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onPause,
                        enabled = false,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("正在校验") }
                }
                state.phase == HdDownloadPhase.DOWNLOADING -> {
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    Text(
                        "正在下载 ${state.percent}% · ${formatPackSize(state.downloadedBytes)} / ${formatPackSize(state.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onPause,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("暂停下载") }
                }
                state.phase == HdDownloadPhase.PAUSED -> {
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                    )
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("继续下载 ${state.percent}%", fontWeight = FontWeight.Bold) }
                    if (installed != null) {
                        TextButton(
                            onClick = { confirmDelete = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) { Text("删除高清包", color = colors.error) }
                    }
                }
                state.phase == HdDownloadPhase.FAILED -> {
                    val resumable = state.canResume && state.downloadedBytes > 0L
                    if (resumable) {
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                        )
                    }
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(if (resumable) "继续下载 ${state.percent}%" else "重试下载", fontWeight = FontWeight.Bold)
                    }
                    if (installed != null) {
                        TextButton(
                            onClick = { confirmDelete = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) { Text("删除高清包", color = colors.error) }
                    }
                }
                installed != null && state.updateReady -> {
                    Text(
                        "发现高清实景新版本 ${state.availableVersion.orEmpty()}，可更新。",
                        style = MaterialTheme.typography.bodySmall, color = colors.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("更新高清实景", fontWeight = FontWeight.Bold) }
                    TextButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { Text("删除高清包", color = colors.error) }
                }
                installed != null && (state.checking || !state.updateAvailable) -> {
                    Text(
                        "已安装高清实景，45° 实景放大后生效。",
                        style = MaterialTheme.typography.bodySmall, color = colors.primary,
                    )
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onViewRaster,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("查看实景", fontWeight = FontWeight.Bold) }
                    TextButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { Text("删除高清包", color = colors.error) }
                }
                else -> {
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = onDownload,
                        enabled = !state.checking,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.checking) "正在检查…" else "下载高清实景 · 11.6 MB", fontWeight = FontWeight.Bold) }
                }
            }
            // 临时错误/受限状态下，若本机仍装有旧高清包，保留删除入口（不影响离线使用）。
            if (installed != null && (retryable || state.denied == HdDeniedReason.UNAVAILABLE ||
                    state.denied == HdDeniedReason.DEVICE_BLOCKED || state.denied == HdDeniedReason.NOT_PUBLISHED ||
                    state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.requiresAppUpdate) &&
                state.phase != HdDownloadPhase.PAUSED && state.phase != HdDownloadPhase.FAILED
            ) {
                TextButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                ) { Text("删除高清包", color = colors.error) }
            }
        }
        if (state.denied == HdDeniedReason.NONE && state.message != null && installed != null &&
            state.phase != HdDownloadPhase.FAILED && state.phase != HdDownloadPhase.PAUSED && !state.checking
        ) {
            Text(
                requireNotNull(state.message), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp), textAlign = TextAlign.Center,
            )
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除高清包？") },
            text = { Text("删除后将回到基础实景底图，2.5D 示意与已下载数据不受影响。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("删除", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
            },
        )
    }
}
