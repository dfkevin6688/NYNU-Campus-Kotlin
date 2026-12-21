package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 图层二级页「地图资源管理」：基础地图 + 高清实景 + 底部维护操作。
 * 只展示用户可理解的信息（已安装状态、体积、数据版本、错误原因），
 * 不展示 z19/z20、SHA-256、内部文件路径等技术参数；开发诊断仍只在 Debug 构建的地图信息页。
 */
@Composable
internal fun MapResourcesContent(
    baseUi: BaseMapUiState,
    hdState: HdSheetState,
    onLogin: () -> Unit,
    onBaseCheck: () -> Unit,
    onBaseUpdate: () -> Unit,
    onBaseRedownload: () -> Unit,
    onBaseDelete: () -> Unit,
    onBaseCancel: () -> Unit,
    hdOnDownload: () -> Unit,
    hdOnPause: () -> Unit,
    hdOnDelete: () -> Unit,
    hdOnViewRaster: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var confirmDeleteBase by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    val installed = baseUi.installed
    val baseSize = baseUi.installedSizeLabel ?: baseUi.sizeLabel
    val baseBusy = baseUi.downloading || baseUi.checking
    val baseFailed = baseUi.failed || baseUi.paused || baseUi.denied != HdDeniedReason.NONE

    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // ---------------- 基础地图 ----------------
        Text(
            "基础地图",
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (installed) "已安装" + (baseSize?.let { " · 约 $it" } ?: "") else "未安装" + (baseSize?.let { " · 约 $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (installed && baseUi.installedVersion != null) {
                Text(
                    "当前数据版本 ${baseUi.installedVersion}",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        }
        when {
            baseUi.phase == HdDownloadPhase.VERIFYING -> {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(
                    "正在校验并安装新版本地图，当前地图仍可正常使用…",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            baseUi.phase == HdDownloadPhase.DOWNLOADING -> {
                LinearProgressIndicator(
                    progress = { baseUi.percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Text(
                    "正在下载 ${baseUi.percent}% · ${formatBaseProgress(baseUi.downloadedBytes, baseUi.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = onBaseCancel,
                        modifier = Modifier.heightIn(min = 44.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("取消下载") }
                    Text(
                        "当前地图继续可用，完成后下次进入生效。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            baseUi.checking -> {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                Text("正在检查地图更新…", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            installed && baseUi.lastStatus == 0 -> {
                Text("检查更新失败，请检查网络后重试。", style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            installed && baseUi.lastStatus != null && baseUi.lastStatus >= 400 -> {
                Text("检查更新失败，请稍后重试。", style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            baseUi.updateAvailable && baseUi.availableVersion != null -> {
                Text(
                    "发现新版本 ${baseUi.availableVersion}，更新过程中当前地图可继续使用。",
                    style = MaterialTheme.typography.bodySmall, color = colors.primary,
                )
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = onBaseUpdate,
                    enabled = baseUi.loggedIn,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp),
                ) { Text("立即更新", fontWeight = FontWeight.SemiBold) }
            }
            baseUi.paused -> {
                LinearProgressIndicator(
                    progress = { baseUi.percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                Text("已暂停下载，进度已保留。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
                Button(
                    onClick = onBaseUpdate,
                    enabled = baseUi.loggedIn,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp),
                ) { Text("继续下载", fontWeight = FontWeight.SemiBold) }
            }
            baseUi.failed || baseUi.denied != HdDeniedReason.NONE -> {
                Text(
                    baseFailureMessage(baseUi),
                    style = MaterialTheme.typography.bodySmall, color = colors.error,
                )
            }
        }
        if (!baseUi.loggedIn && !baseUi.loginUnknown) {
            Text(
                if (baseUi.loginExpired) "校园登录已过期，请重新登录后检查更新或下载。" else "登录校园账号后可检查更新、下载或重新下载地图。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!baseUi.loggedIn) {
                OutlinedButton(
                    onClick = onLogin,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (baseUi.loginExpired) "重新登录" else "登录后管理", fontWeight = FontWeight.Medium) }
            } else {
                OutlinedButton(
                    onClick = onBaseCheck,
                    enabled = !baseBusy,
                    modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "检查地图更新" },
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (baseUi.checking) "检查中…" else "检查更新") }
                OutlinedButton(
                    onClick = onBaseRedownload,
                    enabled = !baseBusy && installed,
                    modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "重新下载基础地图" },
                    shape = RoundedCornerShape(14.dp),
                ) { Text("重新下载") }
            }
        }
        if (installed && !baseBusy && baseUi.updateAvailable.not() && baseUi.phase == HdDownloadPhase.IDLE &&
            baseUi.denied == HdDeniedReason.NONE && !baseUi.checking
        ) {
            Text(
                if (baseUi.lastCheckedAt > 0L) "地图数据已是最新" else "已安装，可直接离线使用",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = colors.outlineVariant)

        // ---------------- 高清实景 ----------------
        Text(
            "高清实景",
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        HdManageContent(
            state = hdState,
            onLogin = onLogin,
            onDownload = hdOnDownload,
            onPause = hdOnPause,
            onDelete = hdOnDelete,
            onViewRaster = hdOnViewRaster,
        )

        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = colors.outlineVariant)

        // ---------------- 底部维护操作 ----------------
        Text(
            "数据来源与版本",
            fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            "地图数据由南师一览自有服务独立分发，与 App 版本更新无关；已安装的地图保存在本机，离线也可使用。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
        TextButton(
            onClick = { showDetails = !showDetails },
            modifier = Modifier.heightIn(min = 44.dp),
        ) { Text(if (showDetails) "收起" else "查看地图数据来源及版本") }
        if (showDetails) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SourceRow("当前基础地图版本", baseUi.installedVersion ?: "未安装")
                SourceRow("已安装大小", baseUi.installedSizeLabel ?: "—")
                SourceRow("数据生成时间", baseUi.installedBuiltAt.take(10).ifBlank { "—" })
                SourceRow("数据来源", baseUi.installedSource.ifBlank { "南师一览地图服务" })
                SourceRow("高清实景", if (hdState.installed != null) "已安装" + (hdState.installed?.let { " · 约 ${formatPackSize(it.fileBytes)}" } ?: "") else "未安装")
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)

        if (installed) {
            TextButton(
                onClick = { confirmDeleteBase = true },
                enabled = !baseUi.downloading,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            ) { Text("删除基础地图", color = colors.error) }
        }
    }

    if (confirmDeleteBase) {
        AlertDialog(
            onDismissRequest = { confirmDeleteBase = false },
            title = { Text("删除基础地图？") },
            text = {
                Text(
                    "删除后离线校园地图将不可用，再次进入地图需要重新下载基础地图资源" +
                        (baseSize?.let { "（约 $it）" } ?: "") +
                        "。已安装的高清实景会保留，但需要基础地图版本匹配后才能使用。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmDeleteBase = false; onBaseDelete() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("删除", color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteBase = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SourceRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(value, fontSize = 13.sp, color = colors.onSurface, modifier = Modifier.padding(start = 12.dp))
    }
}
