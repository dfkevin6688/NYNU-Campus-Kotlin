package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import kotlin.math.roundToInt

/**
 * 投稿批次定位的地图选点层：点击地图任意位置放置/移动标记，可缩放拖动微调；
 * 确认后把地图局部米制坐标经 CampusLocationProjector 换算为 WGS84 经纬度返回。
 */
@Composable
internal fun BoxScope.MapLocationPickOverlay(
    sc: MapScaffold,
    onCancel: () -> Unit,
    onConfirm: (latitude: Double, longitude: Double) -> Unit,
) {
    val state = sc.state
    val camera = sc.controller.camera.value
    val density = LocalDensity.current
    val dp = density.density
    val colors = MaterialTheme.colorScheme
    val px = state.pickedX
    val py = state.pickedY
    val picked = px != null && py != null && px.isFinite() && py.isFinite()
    if (picked && px != null && py != null) {
        val display = MapLocationGeometry.displayPoint(px, py, sc.rasterMode, sc.georef)
        val sx = MapCameraMath.screenX(display[0], camera, sc.mapWidth)
        val sy = MapCameraMath.screenY(display[1], camera, sc.height)
        if (sx.isFinite() && sy.isFinite()) {
            Box(
                Modifier.offset { IntOffset((sx - 17f * dp).roundToInt(), (sy - 40f * dp).roundToInt()) }
                    .size(34.dp)
                    .shadow(4.dp, CircleShape).clip(CircleShape).background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Mark(Glyph.pin, 20.dp, colors.onPrimary)
            }
        }
    }
    Surface(
        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        shadowElevation = 8.dp,
        tonalElevation = 2.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("在地图上选点", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                if (picked) "点击地图任意位置可移动标记，缩放拖动微调后再确认；将按此位置判断所属区域并随投稿发送。"
                else "请点击地图上的实际位置放置标记。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    onClick = {
                        if (px != null && py != null) {
                            val projector = CampusLocationProjector(sc.manifest.originLon, sc.manifest.originLat)
                            val wgs = projector.localToWgs(px, py)
                            if (wgs != null && wgs.size == 2 && wgs[0].isFinite() && wgs[1].isFinite()) {
                                onConfirm(wgs[1], wgs[0])
                            }
                        }
                    },
                    enabled = picked,
                    modifier = Modifier.weight(1.2f),
                ) { Text("使用此位置") }
            }
        }
    }
}
