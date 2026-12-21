package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

/**
 * 首次进入校园地图时的原生 Compose 下载准备页：
 *  - 未登录 → 引导使用现有校园账号登录流程（不发起地图请求）；
 *  - 已登录 → 自动检查并下载基础地图包，展示真实进度（百分比 + 已下载/总量 + 进度条）；
 *  - 下载中可取消，失败/中断给出明确可读原因并可重试，顶部与底部均提供返回；
 *  - 下载完成后由页面协调层自动加载真实地图，无需重新打开页面；已安装用户不会看到本页。
 * 只使用主题色以适配深色模式，保留 0.2.1 的窗口白闪修复（Activity 背景透明+系统栏策略不变）。
 */
@Composable
internal fun CampusMapPrepareScreen(
    state: BaseMapUiState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val active = state.downloading
    val blocked = state.denied == HdDeniedReason.UPGRADE_REQUIRED ||
        state.denied == HdDeniedReason.DEVICE_BLOCKED ||
        state.denied == HdDeniedReason.NOT_ELIGIBLE
    val failedOrPaused = state.loggedIn && !active && (state.failed || state.paused || state.checkFailed ||
        (state.denied != HdDeniedReason.NONE && state.denied != HdDeniedReason.LOGIN_REQUIRED))
    val total = state.totalBytes.takeIf { it > 0L }
    val sizeText = total?.let(::formatPackSize) ?: "校园地图"

    Box(Modifier.fillMaxSize().background(colors.background)) {
        // 顶部返回（48dp 热区，深色/浅色均用主题 onSurfaceVariant）
        Box(
            Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 8.dp, top = 4.dp)
                .size(48.dp).clip(CircleShape)
                .semantics { contentDescription = "返回" },
            contentAlignment = Alignment.Center,
        ) {
            TextButton(onClick = onClose, modifier = Modifier.fillMaxSize()) {
                Mark(mapBackIcon, 22.dp, colors.onSurfaceVariant)
            }
        }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding()
                .padding(horizontal = 28.dp, vertical = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mark(mapLayersIcon, 18.dp, colors.primary)
                Text(
                    "校园地图",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                )
            }
            Spacer(Modifier.height(22.dp))
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(colors.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Mark(Glyph.pin, 36.dp, colors.primary)
            }
            Spacer(Modifier.height(22.dp))
            Text(
                headline(state),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(10.dp))
            Text(
                description(state, sizeText),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 21.sp,
            )

            when {
                state.loginUnknown -> {
                    Spacer(Modifier.height(28.dp))
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                }
                !state.loggedIn -> {
                    Spacer(Modifier.height(30.dp))
                    Button(
                        onClick = onLogin,
                        modifier = Modifier.fillMaxWidth().height(50.dp).semantics { contentDescription = if (state.loginExpired) "重新登录" else "去登录" },
                        shape = RoundedCornerShape(16.dp),
                    ) { Text(if (state.loginExpired) "重新登录" else "去登录", fontWeight = FontWeight.SemiBold) }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) { Text("返回") }
                }
                active -> {
                    Spacer(Modifier.height(26.dp))
                    Text(
                        "${state.percent}%",
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { contentDescription = "下载进度 ${state.percent}%" },
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = colors.primary,
                        trackColor = colors.surfaceVariant,
                        strokeCap = StrokeCap.Round,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (state.phase == HdDownloadPhase.VERIFYING) "正在校验地图文件…"
                        else formatBaseProgress(state.downloadedBytes, state.totalBytes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(28.dp))
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = state.phase == HdDownloadPhase.DOWNLOADING,
                        modifier = Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = "取消下载" },
                        shape = RoundedCornerShape(16.dp),
                    ) { Text("取消下载") }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) { Text("返回") }
                }
                state.checking || (state.phase == HdDownloadPhase.IDLE && !failedOrPaused && state.denied == HdDeniedReason.NONE) -> {
                    Spacer(Modifier.height(28.dp))
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.height(10.dp))
                    Text("正在检查地图资源…", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) { Text("返回") }
                }
                failedOrPaused -> {
                    Spacer(Modifier.height(26.dp))
                    if (state.paused) {
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.fillMaxWidth().height(50.dp).semantics { contentDescription = "继续下载" },
                            shape = RoundedCornerShape(16.dp),
                        ) { Text("继续下载", fontWeight = FontWeight.SemiBold) }
                    } else if (!blocked) {
                        Button(
                            onClick = onRetry,
                            enabled = !state.checking,
                            modifier = Modifier.fillMaxWidth().height(50.dp).semantics { contentDescription = "重试" },
                            shape = RoundedCornerShape(16.dp),
                        ) { Text(if (state.checking) "正在重试…" else "重试", fontWeight = FontWeight.SemiBold) }
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) { Text("返回") }
                }
                else -> {
                    Spacer(Modifier.height(24.dp))
                    TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) { Text("返回") }
                }
            }
        }
    }
}

private fun headline(state: BaseMapUiState): String = when {
    state.loginUnknown -> "正在检查登录状态"
    !state.loggedIn -> if (state.loginExpired) "登录已过期" else "登录后下载校园地图"
    state.downloading -> if (state.phase == HdDownloadPhase.VERIFYING) "正在校验校园地图" else "正在准备校园地图"
    state.denied == HdDeniedReason.UNAVAILABLE -> "校园地图暂未开放"
    state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.denied == HdDeniedReason.DEVICE_BLOCKED ||
        state.denied == HdDeniedReason.NOT_ELIGIBLE -> "暂时无法下载校园地图"
    state.denied == HdDeniedReason.NOT_PUBLISHED -> "地图资源暂未发布"
    state.denied != HdDeniedReason.NONE -> "校园地图暂时无法下载"
    state.paused -> "已取消下载"
    state.failed || state.checkFailed -> "地图准备未完成"
    state.checking -> "正在准备校园地图"
    else -> "正在准备校园地图"
}

private fun description(state: BaseMapUiState, sizeText: String): String = when {
    state.loginUnknown -> "正在确认当前校园账号的登录状态…"
    !state.loggedIn -> if (state.loginExpired) "校园登录已过期，请重新登录后下载校园地图，下载完成后可离线使用。"
    else "使用校园账号登录后，即可下载校园地图资源，下载完成后可离线使用。"
    state.downloading -> "首次使用需要下载约 $sizeText 地图资源，下载完成后可离线使用。"
    state.denied == HdDeniedReason.UNAVAILABLE -> "地图资源下载服务尚未开启，当前不会下载。请稍后再试。"
    state.denied == HdDeniedReason.NOT_PUBLISHED -> "地图数据暂未发布，请稍后再试。"
    state.paused -> "下载已暂停，已下载的进度会保留，可随时继续。"
    state.checkFailed && state.denied == HdDeniedReason.NONE -> "网络连接失败或服务暂时不可用，请检查网络后重试。"
    state.failed || state.denied != HdDeniedReason.NONE -> baseFailureMessage(state)
    state.checking -> "正在检查可用的地图数据…"
    else -> "正在准备可用的校园地图数据…"
}
