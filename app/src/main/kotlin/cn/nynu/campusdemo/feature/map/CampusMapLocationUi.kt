package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val mapLocationIcon = "M12 2V5M12 19V22M2 12H5M19 12H22M12 7A5 5 0 1 1 12 17A5 5 0 1 1 12 7M12 10A2 2 0 1 1 12 14A2 2 0 1 1 12 10"

/**
 * 仅 Debug 可调试包可打开的临时定位诊断面板（正式/发布包不显示；不保存、不上传原始位置）。
 * 显示当前来源、原始 WGS84、精度、更新时间、转换后的校园米制、图层与坐标转换状态。
 */
@Composable
internal fun LocationDiagnosticsPanel(
    snapshot: MapLocationSnapshot,
    permission: LocationPermissionLevel,
    systemEnabled: Boolean,
    rasterMode: Boolean,
    originValid: Boolean,
    headingDeg: Float?,
    headingReliable: Boolean,
    modifier: Modifier = Modifier,
    onClose: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val raw = snapshot.rawFix
    val time = if (raw != null) SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(raw.timestampMs)) else "—"
    val localText = if (snapshot.localX != null && snapshot.localY != null) {
        String.format(Locale.US, "%.1f, %.1f m", snapshot.localX, snapshot.localY)
    } else "—"
    val accuracy = snapshot.accuracyM?.let { String.format(Locale.US, "±%.1f m", it) } ?: "—"
    val heading = if (headingReliable && headingDeg != null) String.format(Locale.US, "%.0f°（真北）", headingDeg) else "不可用/不可靠"
    val chain = when {
        !originValid -> "缺少校园原点：不可转换"
        rasterMode -> "WGS84→局部米制→georef 仿射→栅格（无屋顶抬升）"
        else -> "WGS84→局部米制→2.5D 矢量（无屋顶抬升）"
    }
    Surface(
        modifier = modifier.widthIn(max = 280.dp).semantics { traversalIndex = 95f },
        shape = RoundedCornerShape(12.dp),
        color = colors.surface.copy(alpha = .94f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("定位诊断（仅 Debug）", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            Text("状态：${snapshot.status.label}", style = MaterialTheme.typography.bodySmall)
            Text("权限：$permission · 系统定位：${if (systemEnabled) "开" else "关"}", style = MaterialTheme.typography.bodySmall)
            Text("来源：${raw?.source?.ifBlank { "—" } ?: "—"}", style = MaterialTheme.typography.bodySmall)
            Text(
                raw?.let { String.format(Locale.US, "原始 WGS84：%.6f, %.6f", it.lat, it.lon) } ?: "原始 WGS84：—",
                style = MaterialTheme.typography.bodySmall,
            )
            Text("精度：$accuracy · 更新时间：$time", style = MaterialTheme.typography.bodySmall)
            Text("校园局部米制：$localText", style = MaterialTheme.typography.bodySmall)
            Text("当前图层：${if (rasterMode) "45° 实景（栅格）" else "2.5D 示意（矢量）"}", style = MaterialTheme.typography.bodySmall)
            Text("转换：$chain", style = MaterialTheme.typography.bodySmall)
            Text("朝向：$heading", style = MaterialTheme.typography.bodySmall)
            Text("注：绝对地面精度待实地控制点校准。", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            androidx.compose.material3.TextButton(
                onClick = onClose,
                modifier = Modifier.padding(top = 0.dp),
            ) { Text("关闭诊断", style = MaterialTheme.typography.labelMedium) }
        }
    }
}
