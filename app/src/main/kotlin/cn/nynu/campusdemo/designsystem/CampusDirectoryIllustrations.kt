package cn.nynu.campusdemo.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.feature.home.CampusDirectory
import cn.nynu.campusdemo.Mark

// All scenery is decorative original vector art, not a geographic map or service data.
@Composable
internal fun DirectoryLandscape(dark: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val shore = h - 42.dp.toPx()
        val lake = if (dark) Color(0xFF234962) else Color(0xFF9FDCE6)
        val pine = if (dark) Color(0xFF23605E) else Color(0xFF58AF96)
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, lake.copy(.55f)), endY = shore))
        drawCircle(if (dark) Color(0xFFFFEDC8) else Color(0xFFFFD585), 12.dp.toPx(), Offset(w * .39f, shore * .34f))
        drawPath(Path().apply {
            moveTo(0f, shore)
            lineTo(0f, shore * .78f)
            cubicTo(.17f*w, shore*.98f, .32f*w, shore*.35f, .52f*w, shore*.76f)
            quadraticTo(.76f*w, shore*.98f, w, shore*.48f)
            lineTo(w, shore)
            close()
        }, pine.copy(.32f))
        repeat(32) { i ->
            val radius = (8 + i * 7 % 12).dp.toPx()
            drawCircle(if (i % 3 == 0) pine else lerp(pine, lake, .35f),
                radius, Offset(w * i / 31, shore - radius * .2f))
        }
        drawRect(Brush.verticalGradient(listOf(lake, lake.copy(0f)), startY = shore, endY = h),
            Offset(0f, shore), Size(w, h - shore))
        repeat(20) { i ->
            val x = w * (i * 37 % 97) / 100
            val y = shore + (4 + i * 11 % 26).dp.toPx()
            segment(x, y, x + (9 + i % 5 * 4).dp.toPx(), y, Color.White.copy(if (dark) .14f else .55f), 1.dp.toPx())
        }
    }
}

@Composable
internal fun DirectoryMeadow(dark: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val grass = if (dark) Color(0xFF387261) else Color(0xFF98D2A4)
        val w = size.width
        val h = size.height
        drawOval(grass.copy(.5f), Offset(-w*.2f, h*.8f), Size(w, h*.6f))
        drawOval(grass, Offset(w*.32f, h*.65f), Size(w, h*.86f))
        repeat(10) { i ->
            val x = w * (.04f + i * .1f)
            val y = h * (.92f - (i % 3) * .035f)
            drawCircle(Color.White.copy(.8f), 2.6.dp.toPx(), Offset(x, y))
            drawCircle(Color(0xFFFFBE51), 1.2.dp.toPx(), Offset(x, y))
        }
    }
}

@Composable
internal fun DirectoryCampusArt(dark: Boolean, modifier: Modifier) {
    val brick = if (dark) Color(0xFF8AA9C1) else Color(0xFF9FBDD6)
    val roof = if (dark) Color(0xFF557A9A) else Color(0xFF5D8DB7)
    val trees = if (dark) Color(0xFF53958E) else Color(0xFF94C6B3)
    val glass = if (dark) Color(0xFFC2E4ED) else Color(0xFFF8FCFF)
    val cloud = if (dark) Color(0x333E759B) else Color(0xB3FFFFFF)
    DirectoryVector(modifier, 204f, 82f) {
        drawOval(trees.copy(alpha = .23f), Offset(1f, 57f), Size(202f, 24f))
        drawOval(trees.copy(alpha = .25f), Offset(25f, 65f), Size(156f, 14f))
        drawOval(cloud, Offset(8f, 22f), Size(47f, 7f))
        drawCircle(cloud, 7f, Offset(24f, 22f))
        drawCircle(cloud, 5f, Offset(36f, 23f))
        drawOval(cloud, Offset(75f, 14f), Size(46f, 7f))
        drawCircle(cloud, 7f, Offset(91f, 14f))
        drawCircle(cloud, 4f, Offset(103f, 15f))
        drawPath(Path().apply {
            moveTo(50f, 26f); quadraticTo(54f, 22f, 58f, 26f); quadraticTo(62f, 22f, 66f, 25f)
            moveTo(137f, 32f); quadraticTo(140f, 29f, 143f, 32f); quadraticTo(146f, 28f, 149f, 31f)
        }, roof, style = Stroke(1.1f, cap = StrokeCap.Round))
        // West library: recessed glazing, rounded wings and broad entrance steps.
        val wall = if (dark) Color(0xFFB58979) else Color(0xFFF4C49D)
        block(59f, 23f, 76f, 46f, 1f, wall)
        block(66f, 27f, 62f, 40f, 0f, roof)
        block(71f, 30f, 52f, 22f, 0f, glass)
        repeat(8) { col ->
            repeat(4) { row ->
                block(72f + col * 6.4f, 31f + row * 5.3f, 5f, 4f, .3f, brick)
            }
        }
        for (x in listOf(34f, 132f)) {
            block(x + 6f, 33f, 16f, 10f, 4f, lerp(wall, roof, .32f))
            block(x, 38f, 28f, 31f, 6f, wall)
            repeat(4) { row -> block(x + 3f, 42f + row * 7f, 22f, 3.5f, 1.5f, roof) }
        }
        block(80f, 54f, 34f, 2f, 0f, wall)
        repeat(4) { block(82f + it * 8f, 57f, 6f, 7f, 0f, brick) }
        repeat(5) { block(80f - it * 2f, 64f + it * 1.7f, 34f + it * 4f, 1.4f, 0f, glass) }
        for ((x, y) in listOf(10f to 61f, 52f to 67f, 126f to 67f, 177f to 63f, 195f to 67f)) {
            segment(x, y, x, y + 10, roof.copy(alpha = .62f), 1.5f)
            drawCircle(trees, 5.5f, Offset(x, y))
            drawCircle(trees.copy(alpha = .67f), 3.5f, Offset(x - 3f, y + 2f))
        }
        drawPath(Path().apply {
            moveTo(92f, 73f); cubicTo(109f, 77f, 120f, 77f, 139f, 77f)
            moveTo(92f, 73f); cubicTo(113f, 73f, 129f, 74f, 147f, 75f)
        }, glass.copy(alpha = .55f), style = Stroke(1.2f, cap = StrokeCap.Round))
    }
}

@Composable
internal fun DirectoryQuickArt(entry: CampusDirectory.Entry, dark: Boolean, modifier: Modifier) {
    val ink = entry.tint.ink(dark)
    val back = entry.tint.back(dark)
    val light = lerp(back, if (dark) ink else Color.White, if (dark) .45f else .75f)
    val mid = lerp(back, ink, if (dark) .58f else .42f)
    when (entry.id) {
        "rooms", "grades", "library", "laundry" -> DirectoryVector(modifier, 78f, 67f) {
            drawOval(ink.copy(alpha = .12f), Offset(4f, 52f), Size(70f, 10f))
            drawCircle(light.copy(alpha = .58f), 10f, Offset(59f, 15f))
            drawCircle(ink.copy(alpha = .36f), 1.5f, Offset(73f, 26f))
            drawCircle(ink.copy(alpha = .26f), 1.8f, Offset(9f, 24f))
            when (entry.id) {
                "rooms" -> {
                    building(7f, 32f, 56f, 23f, mid, ink, light)
                    building(25f, 23f, 20f, 32f, light, ink, back, windows = false)
                    block(31f, 43f, 7f, 12f, 1f, ink)
                    drawCircle(ink, 3.2f, Offset(35f, 32f))
                    drawCircle(back, 1.9f, Offset(35f, 32f))
                    drawCircle(mid, 6f, Offset(65f, 49f))
                    segment(65f, 52f, 65f, 58f, ink, 1.5f)
                }
                "grades" -> {
                    block(15f, 11f, 42f, 46f, 5f, mid)
                    block(10f, 8f, 42f, 46f, 5f, light)
                    block(20f, 17f, 21f, 2.5f, 1f, ink.copy(alpha = .78f))
                    segment(18f, 45f, 43f, 45f, ink, 1.4f)
                    block(20f, 36f, 5f, 8f, 1f, mid)
                    block(28f, 32f, 5f, 12f, 1f, mid)
                    block(36f, 26f, 5f, 18f, 1f, ink)
                    polygon(lerp(mid, Color(0xFFF2B287), .55f), 60f, 16f, 66f, 19f, 49f, 51f, 42f, 55f, 43f, 47f)
                    polygon(ink, 43f, 50f, 47f, 52f, 42f, 55f)
                }
                "library" -> {
                    block(7f, 37f, 53f, 18f, 4f, ink)
                    polygon(light, 9f, 35f, 31f, 37f, 50f, 30f, 57f, 34f, 57f, 50f, 32f, 54f, 10f, 49f)
                    polygon(mid, 31f, 37f, 50f, 30f, 57f, 34f, 57f, 50f, 32f, 54f)
                    segment(14f, 42f, 25f, 43f, ink, 1.1f)
                    segment(14f, 46f, 25f, 47f, ink, 1.1f)
                    withTransform({ translate(9f, 8f); scale(.48f, .48f, Offset.Zero) }) { cat(dark) }
                }
                "laundry" -> {
                    block(17f, 9f, 43f, 48f, 6f, mid)
                    block(12f, 8f, 45f, 49f, 6f, light)
                    block(12f, 8f, 45f, 12f, 5f, mid)
                    segment(13f, 20f, 56f, 20f, ink.copy(alpha = .6f), 1.2f)
                    drawCircle(ink, 2f, Offset(48f, 14f))
                    drawCircle(light, 1.5f, Offset(41f, 14f))
                    drawCircle(mid, 14f, Offset(34.5f, 37f))
                    drawCircle(ink, 11f, Offset(34.5f, 37f))
                    drawCircle(light, 8.2f, Offset(34.5f, 37f))
                    drawPath(Path().apply {
                        moveTo(28f, 38f); cubicTo(32f, 41f, 39f, 33f, 42f, 38f)
                    }, mid, style = Stroke(2.6f, cap = StrokeCap.Round))
                }
            }
        }
        "mimi" -> DirectoryMimiArt(dark, modifier)
        else -> Box(modifier, contentAlignment = Alignment.Center) {
            DirectoryVector(Modifier.matchParentSize(), 78f, 67f) {
                drawCircle(light.copy(alpha = .75f), 24f, Offset(38f, 35f))
                drawOval(ink.copy(alpha = .11f), Offset(12f, 53f), Size(52f, 7f))
                drawCircle(mid, 2f, Offset(66f, 23f))
                drawCircle(mid, 1.75f, Offset(15f, 18f))
            }
            Mark(entry.icon, 29.dp, ink)
        }
    }
}

@Composable
internal fun DirectoryHotDusk(dark: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val glow = if (dark) Color(0xFF7A4638) else Color(0xFFFFC391)
        val hill = if (dark) Color(0xFF6C4046) else Color(0xFFF3B48B)
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, glow.copy(if (dark) .42f else .34f))))
        drawOval(hill.copy(.5f), Offset(-w * .2f, h * .8f), Size(w, h * .6f))
        drawOval(hill, Offset(w * .34f, h * .66f), Size(w, h * .86f))
        repeat(9) { i ->
            val x = w * (.05f + i * .108f)
            val y = h * (.92f - (i % 3) * .04f)
            drawCircle(if (dark) Color(0xFFFFD98A).copy(.85f) else Color.White.copy(.9f), 2.4.dp.toPx(), Offset(x, y))
            drawCircle(Color(0xFFFF9A4D), 1.1.dp.toPx(), Offset(x, y))
        }
    }
}

@Composable
internal fun DirectoryHotArt(dark: Boolean, modifier: Modifier) {
    val outer = if (dark) Color(0xFFFF8A4C) else Color(0xFFFF7A3D)
    val inner = if (dark) Color(0xFFFFD27A) else Color(0xFFFFC24E)
    val cream = if (dark) Color(0xFFFFE7C4) else Color(0xFFFFF4E2)
    val ink = Color(0xFF5B3A36)
    DirectoryVector(modifier, 100f, 71f) {
        drawOval(Color(0xFFFF9E45).copy(alpha = if (dark) .16f else .2f), Offset(14f, 10f), Size(76f, 58f))
        for ((x, y, r) in listOf(Triple(46f, 10f, 1.7f), Triple(62f, 14f, 1.25f), Triple(35f, 17f, 1.2f), Triple(72f, 28f, 1.1f), Triple(67f, 8f, 1.0f))) {
            drawCircle(inner, r, Offset(x, y))
        }
        // 左侧聊天气泡：论坛里的讨论
        block(8f, 21f, 27f, 17f, 8f, cream.copy(alpha = .93f))
        polygon(cream.copy(alpha = .93f), 24f, 36f, 32f, 44f, 33f, 36f)
        for (x in listOf(15f, 21.5f, 28f)) drawCircle(ink.copy(alpha = .55f), 2.1f, Offset(x, 29.5f))
        // 柴火与火焰：热点
        segment(40f, 64f, 63f, 58f, ink, 4.6f)
        segment(40f, 58f, 63f, 64f, ink.copy(alpha = .86f), 4.6f)
        drawPath(Path().apply {
            moveTo(51.5f, 64f)
            cubicTo(37f, 62f, 39f, 46f, 50f, 35f)
            cubicTo(52f, 42f, 55f, 42f, 57f, 31f)
            cubicTo(67.5f, 43f, 69f, 57f, 59f, 63f)
            cubicTo(57f, 64f, 54f, 64.4f, 51.5f, 64f)
            close()
        }, outer)
        drawPath(Path().apply {
            moveTo(52f, 62.5f)
            cubicTo(45f, 61.5f, 45f, 52.5f, 52.5f, 45.5f)
            cubicTo(53f, 49f, 56f, 48.5f, 57.5f, 44.5f)
            cubicTo(62.5f, 51f, 62.5f, 59f, 56.5f, 62.2f)
            cubicTo(55f, 62.6f, 53.4f, 62.8f, 52f, 62.5f)
            close()
        }, inner)
        // 右侧聊天气泡：校园里的新鲜事
        block(65f, 12f, 25f, 16f, 8f, cream)
        polygon(cream, 72f, 27f, 67f, 35f, 79f, 27f)
        for (x in listOf(72.5f, 78f, 83.5f)) drawCircle(outer, 1.8f, Offset(x, 20f))
    }
}

@Composable
internal fun DirectoryMimiArt(dark: Boolean, modifier: Modifier) {
    val grass = if (dark) Color(0xFF86B9A1) else Color(0xFF9ABB87)
    DirectoryVector(modifier, 100f, 71f) {
        drawOval(grass.copy(alpha = .27f), Offset(3f, 47f), Size(90f, 18f))
        drawOval(grass.copy(alpha = .31f), Offset(12f, 55f), Size(83f, 9f))
        for ((x, y) in listOf(8f to 57f, 82f to 53f, 93f to 60f)) {
            segment(x, y, x - 2.8f, y - 4f, grass, 1.2f)
            segment(x, y, x + 2.2f, y - 5.4f, grass, 1.2f)
        }
        cat(dark)
    }
}

private fun DrawScope.cat(dark: Boolean) {
    val ginger = if (dark) Color(0xFFCB9169) else Color(0xFFE6A777)
    val shadow = if (dark) Color(0xFF9F634F) else Color(0xFFB97451)
    val cream = if (dark) Color(0xFFF0C595) else Color(0xFFFFE4BD)
    val ink = Color(0xFF6E4339)
    drawPath(Path().apply {
        moveTo(70f, 48f); cubicTo(98f, 47f, 96f, 29f, 89f, 33f); cubicTo(84f, 34f, 88f, 42f, 75f, 42f)
    }, ginger, style = Stroke(5f, cap = StrokeCap.Round))
    drawOval(ginger, Offset(37f, 32f), Size(45f, 24f))
    drawOval(shadow.copy(alpha = .55f), Offset(38f, 49f), Size(38f, 7f))
    polygon(ginger, 19f, 40f, 18f, 25f, 27f, 31f, 36f, 30f, 46f, 24f, 46f, 41f)
    polygon(shadow, 20f, 33f, 20f, 28f, 25f, 32f)
    polygon(shadow, 40f, 32f, 44f, 28f, 44f, 34f)
    drawOval(ginger, Offset(18f, 31f), Size(31f, 23f))
    drawOval(cream, Offset(23f, 43f), Size(21f, 11f))
    drawOval(cream, Offset(41f, 51f), Size(18f, 5f))
    drawPath(Path().apply {
        moveTo(23f, 40f); quadraticTo(26f, 42f, 29f, 40f)
        moveTo(37f, 40f); quadraticTo(40f, 42f, 43f, 40f)
    }, ink, style = Stroke(1.3f, cap = StrokeCap.Round))
    polygon(ink, 31.2f, 44f, 35f, 44f, 33f, 46f)
    segment(32f, 32.5f, 32f, 36f, shadow, 1.4f)
    segment(36f, 33f, 35.7f, 36f, shadow, 1.4f)
    segment(62f, 33f, 65f, 38f, shadow, 1.8f)
    segment(69f, 35f, 72f, 39f, shadow, 1.8f)
}

@Composable
private fun DirectoryVector(modifier: Modifier, wide: Float, high: Float, figure: DrawScope.() -> Unit) {
    Canvas(modifier) {
        val ratio = minOf(size.width / wide, size.height / high)
        withTransform({
            translate((size.width - wide * ratio) / 2, (size.height - high * ratio) / 2)
            scale(ratio, ratio, Offset.Zero)
        }, figure)
    }
}

private fun DrawScope.building(
    x: Float, y: Float, w: Float, h: Float, wall: Color, roof: Color, windowsColor: Color, windows: Boolean = true,
) {
    polygon(lerp(wall, roof, .35f), x + w, y, x + w + 7f, y - 5f, x + w + 7f, y + h - 5f, x + w, y + h)
    block(x, y, w, h, 1f, wall)
    polygon(roof, x - 2f, y + .8f, x + 5f, y - 5.5f, x + w + 8.2f, y - 5.5f, x + w + .9f, y + .8f)
    if (windows) for (floor in 0..1) {
        for (col in 0..3) block(x + 3f + col * (w - 3f) / 4f, y + 6f + floor * 8f, 4f, 3.8f, .7f, windowsColor)
    }
}

private fun DrawScope.block(x: Float, y: Float, w: Float, h: Float, round: Float, color: Color) =
    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(round))

private fun DrawScope.segment(x: Float, y: Float, x2: Float, y2: Float, color: Color, thickness: Float) =
    drawLine(color, Offset(x, y), Offset(x2, y2), thickness, cap = StrokeCap.Round)

private fun DrawScope.polygon(color: Color, vararg points: Float) =
    drawPath(Path().apply {
        moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
        close()
    }, color)
