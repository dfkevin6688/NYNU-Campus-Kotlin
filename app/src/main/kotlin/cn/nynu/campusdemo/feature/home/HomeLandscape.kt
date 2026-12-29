package cn.nynu.campusdemo.feature.home

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.format.DateTimeFormatter
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.designsystem.SceneArtImage

@Composable
internal fun HomeLandscape(scene: Scene, plan: DailyPlan, artHeight: Dp, editing: Boolean,
                           edit: () -> Unit, open: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val sky = if (dark) Color(0xff102338) else Color(0xff97d0ff)
    val mist = if (dark) Color(0xff142e49) else Color(0xffe5f3fd)
    val status = if (dark) Color(0xffacd9ff) else Color(0xff154e80)
    val type = MaterialTheme.typography
    val row = plan.featured
    val title = row?.name ?: when {
        !plan.available -> "查看课表"
        plan.today.isEmpty() -> "今天没课"
        else -> "今日课程"
    }
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding().coerceAtLeast(24.dp)
    val start = 23.dp
    val end = 16.dp
    Box(Modifier.fillMaxWidth().heightIn(min = artHeight).background(sky)
        .then(if (editing) Modifier else Modifier.combinedClickable(
            onLongClickLabel = "编辑首页", onLongClick = edit, onClickLabel = "查看课表", onClick = open))) {
        Crossfade(scene, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(artHeight),
            label = "校园风景") { current ->
            SceneArtImage(current, dark, Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds, contentDescription = current.label)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to sky, .16f to sky.copy(0f), .85f to mist.copy(0f), 1f to mist)))
        }
        Layout(modifier = Modifier.fillMaxWidth().padding(top = top + 11.dp, start = start, end = end), content = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.Center) {
                        Text(plan.date.format(DateTimeFormatter.ofPattern("M月d日")) + "   周" +
                            "一二三四五六日"[plan.date.dayOfWeek.value - 1], style = type.bodyMedium, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium)
                        plan.week?.let {
                            Text("第 $it 周", style = type.bodySmall, fontSize = 13.sp, lineHeight = 21.sp, color = status)
                        }
                    }
                    if (!editing) IconButton(edit, Modifier.size(48.dp).semantics { contentDescription = "编辑首页" }) {
                        Mark(Glyph.edit, 19.dp)
                    } else Spacer(Modifier.size(48.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val accent = MaterialTheme.colorScheme.primary
                    Box(Modifier.size(15.dp).background(accent.copy(.14f), CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(7.dp).background(accent, CircleShape))
                    }
                    Text(plan.status, Modifier.padding(start = 6.dp), color = status,
                        style = type.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(title, Modifier.padding(top = 6.dp).semantics { heading() },
                style = if (title.length > 5 || artHeight < 380.dp) type.headlineMedium else type.displaySmall,
                fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (row != null) {
                listOf(Glyph.pin to row.room.ifBlank { "地点待定" }, Glyph.clock to row.periodLabel()).forEach { (icon, label) ->
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Mark(icon, 16.dp)
                        Text(label, Modifier.padding(start = 7.dp), style = type.bodyMedium, fontSize = 15.sp, maxLines = 3,
                            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }) { children, constraints ->
            // Measure once, using the actual scaled text. Extend only the sky above the
            // fixed-size artwork, just enough to clear the roof behind each line.
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val blocks = children.map { it.measure(loose) }
            val left = start.roundToPx()
            val width = constraints.maxWidth + left + end.roundToPx()
            var bottom = blocks.first().height // Date, edit entry and status
            var height = bottom
            for (index in 1 until blocks.size) {
                val block = blocks[index]
                bottom += block.height
                val right = (left + block.width).toFloat() / width
                // 取所有背景在同一行文字下所需的最大屋顶留白：若按当前背景各自的屋顶高度计算，
                // 矮屋顶背景（如图书馆/西子湖）的顶部区域更矮，底部卡片整体上移，在卡片与底部导航之间
                // 留下明显空白；统一取最大留白后，任何背景的卡片位置与底部占空比都保持一致。
                val reserve = maxHomeArtReserve(right, isTitle = index == 1)
                height = maxOf(height, bottom + (artHeight * reserve).roundToPx())
            }
            layout(constraints.maxWidth, constraints.constrainHeight(height)) {
                var y = 0
                blocks.forEach { block ->
                    block.placeRelative(0, y)
                    y += block.height
                }
            }
        }
    }
}

// Fractions of the original scene: the lake has a wider clear area to the left;
// the hall and library have a lower side wing. Long lines also need to clear the birds/moon.
internal fun Scene.homeArtReserve(right: Float, isTitle: Boolean): Float {
    fun ramp(from: Float, to: Float) = ((right - from) / (to - from)).coerceIn(0f, 1f)
    val roof = when (this) {
        Scene.Lake, Scene.Snow -> .43f + .18f * ramp(.48f, .53f)
        Scene.Gate -> .55f + .06f * ramp(.35f, .47f)
        Scene.Yangzi -> .48f + .13f * ramp(.32f, .41f)
        Scene.Sakura -> .50f + .14f * ramp(.25f, .46f)
        Scene.Motto -> .49f + .20f * ramp(.45f, .58f)
        Scene.Arts -> .50f + .03f * ramp(.20f, .25f)
        Scene.ZhangHeng -> .47f + .11f * ramp(.29f, .33f)
        Scene.Dining -> .51f + .03f * ramp(.28f, .37f)
        Scene.Hall, Scene.Library, Scene.Sunset -> .43f + .10f * ramp(.36f, .385f) + .08f * ramp(.42f, .47f)
    }
    val base = if (isTitle) .58f else roof
    return base + (.78f - base) * ramp(.54f, .60f)
}

/**
 * 同一行文字（右侧占比 [right]）在所有首页背景中需要的最大屋顶留白。
 * 布局高度统一使用该值，底部卡片位置与底部空白占比不再随背景变化。
 */
internal fun maxHomeArtReserve(right: Float, isTitle: Boolean): Float =
    Scene.entries.maxOf { it.homeArtReserve(right, isTitle) }
