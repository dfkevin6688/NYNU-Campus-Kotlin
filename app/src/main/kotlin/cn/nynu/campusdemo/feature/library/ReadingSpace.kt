package cn.nynu.campusdemo.feature.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceCard
import cn.nynu.campusdemo.CampusServicePalette
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage

/** 图书馆与其他校园二级页共享底色，气氛只保留在插画和书衣上。 */
@Composable
internal fun ReadingSpace(content: @Composable ColumnScope.() -> Unit) {
    CampusServicePalette {
        Column(
            Modifier.fillMaxSize().background(CampusServiceBackground()),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
internal fun ReadingCard(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        CampusServiceCard(content = content)
    }
}

@Composable
internal fun ReadingHero(personal: Boolean, count: Int? = null) {
    val dark = isSystemInDarkTheme()
    val base = MaterialTheme.colorScheme.primaryContainer
    val ink = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(23.dp)
    BoxWithConstraints(
        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)
            .clip(shape).background(base).border(1.dp, ink.copy(alpha = .10f), shape),
    ) {
        // 原画为近正方形，主楼与台阶位于垂直方向约 41%~79% 处。
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            SceneArtImage(
                Scene.Library, dark, Modifier.fillMaxHeight().fillMaxWidth(.78f),
                contentScale = ContentScale.Crop, contentDescription = null,
                alignment = BiasAlignment(1f, .52f),
            )
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to base, .25f to base, .53f to base.copy(alpha = 0f),
            )))
        }
        Column(
            Modifier.fillMaxWidth(.51f).heightIn(min = (maxWidth * .41f).coerceAtLeast(128.dp))
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            Mark(Glyph.book, 20.dp, ink)
            Text(if (personal) "我的借阅" else "馆藏查询", color = ink,
                style = if (personal) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold)
            if (personal) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(count?.toString() ?: "—", Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.headlineLarge, color = ink, fontWeight = FontWeight.Bold)
                    Text(" 本", color = ink, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

internal enum class LibrarySection(val label: String) {
    Current("当前借阅"), History("借阅历史"), Catalogue("馆藏查询"),
}

@Composable
internal fun BorrowTabs(
    selected: LibrarySection,
    showCurrent: () -> Unit,
    showHistory: () -> Unit,
    toCatalogue: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp)
            .background(colors.primary.copy(alpha = .07f), RoundedCornerShape(22.dp))
            .padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LibrarySection.entries.forEach { section ->
            val active = selected == section
            val action = when (section) {
                LibrarySection.Current -> showCurrent
                LibrarySection.History -> showHistory
                LibrarySection.Catalogue -> toCatalogue
            }
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(19.dp))
                    .background(if (active) colors.primary else Color.Transparent)
                    .selectable(active, role = Role.Tab, onClick = action)
                    .padding(vertical = 8.dp, horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(section.label, color = when {
                    active -> colors.onPrimary
                    else -> colors.onSurface
                }, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center)
            }
        }
    }
}

private val cloth = listOf(Color(0xFF3E695C), Color(0xFF425F79), Color(0xFF875D44), Color(0xFF585875))

/** 本地书衣：用书名稳定选色和纹样；标题已在旁边完整朗读。 */
@Composable
internal fun ClothCover(title: String, modifier: Modifier) {
    val hash = title.hashCode().ushr(1)
    val foil = Color(0xFFFFE1A0)
    Box(modifier.clip(RoundedCornerShape(3.dp, 6.dp, 6.dp, 3.dp))
        .background(cloth[hash % cloth.size]).clearAndSetSemantics { }) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawRect(Color.Black.copy(alpha = .20f), size = Size(w * .105f, h))
            drawLine(foil.copy(alpha = .45f), Offset(w * .11f, 0f), Offset(w * .11f, h), 1.dp.toPx())
            val cx = if (hash and 4 == 0) w * .34f else w * .76f
            drawCircle(foil, .072f * w, Offset(w * 1.10f - cx, h * .68f))
            repeat(5) {
                drawCircle(foil.copy(alpha = .60f), w * (.20f + it * .075f), Offset(cx, h * 1.07f),
                    style = Stroke(.85.dp.toPx()))
            }
        }
        Text(title.ifBlank { "未命名" }, Modifier.fillMaxWidth().fillMaxHeight(.62f)
            .padding(start = 10.dp, end = 3.dp, top = 6.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFF5DF),
            fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ReadingEmpty(label: String) {
    val dark = isSystemInDarkTheme()
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(168.dp, 112.dp)) {
            scale(size.width / 168f, size.height / 112f, pivot = Offset.Zero) {
                val fur = Color(0xFFE8A56C)
                val cream = Color(0xFFFFE6C7)
                val ink = Color(0xFF61433A)
                val stripe = Color(0xFFC57746)
                val light = if (dark) Color(0x66FFD585) else Color(0x88FFE3AA)
                drawCircle(Brush.radialGradient(listOf(light, light.copy(alpha = 0f)),
                    center = Offset(84f, 56f), radius = 60f), radius = 60f, center = Offset(84f, 56f))
                drawOval(Color.Black.copy(alpha = .09f), Offset(10f, 98f), Size(149f, 10f))
                fun book(x: Float, y: Float, w: Float, binding: Color, reverse: Boolean) {
                    drawRoundRect(binding, Offset(x, y), Size(w, 14f), CornerRadius(5f))
                    drawRoundRect(Color(0xFFF7EED5), Offset(x + if (reverse) 0f else 9f, y + 3f),
                        Size(w - 9f, 8f), CornerRadius(2f))
                    drawLine(Color(0xFFCDB994), Offset(x + 14f, y + 7f), Offset(x + w - 14f, y + 7f))
                }
                book(18f, 88f, 132f, Color(0xFF55728B), false)
                book(32f, 74f, 116f, Color(0xFFBB8462), true)
                book(21f, 60f, 121f, Color(0xFF679886), false)
                drawOval(fur, Offset(54f, 25f), Size(83f, 39f))
                val tail = Path().apply { moveTo(128f, 48f); cubicTo(151f, 52f, 142f, 88f, 154f, 82f) }
                drawPath(tail, fur, style = Stroke(10f, cap = StrokeCap.Round))
                drawCircle(cream, 5f, Offset(154f, 82f))
                repeat(3) { i ->
                    val x = 90f + 11f * i
                    drawLine(stripe, Offset(x, 28f), Offset(x + 3f, 35f), 4f, StrokeCap.Round)
                }
                drawPath(Path().apply {
                    moveTo(36f, 44f); lineTo(37f, 21f); lineTo(55f, 34f)
                    lineTo(77f, 21f); lineTo(79f, 44f); close()
                }, fur)
                drawOval(fur, Offset(33f, 29f), Size(48f, 34f))
                drawOval(cream, Offset(34f, 47f), Size(45f, 17f))
                drawOval(cream, Offset(74f, 55f), Size(23f, 11f))
                listOf(42f, 62f).forEach { x ->
                    drawArc(ink, 10f, 160f, false, Offset(x, 43f), Size(9f, 6f), style = Stroke(1.7f, cap = StrokeCap.Round))
                }
                drawOval(ink, Offset(54f, 50f), Size(5f, 3f))
            }
        }
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}
