package cn.nynu.campusdemo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// 24-unit paths shared with the WebView icon vocabulary.
internal object Glyph {
    const val home = "M3 10L12 3L21 10V20H3ZM9 20V14H15V20"
    const val grid = "M6 5H18Q21 5 21 8V18Q21 21 18 21H6Q3 21 3 18V8Q3 5 6 5ZM7 3V7M17 3V7M3 10H21M9 13V18M15 13V18"
    const val book = "M12 6C9 4 5 4 2 5V18C5 17 9 17 12 19C15 17 19 17 22 18V5C19 4 15 4 12 6ZM12 6V19"
    const val tasks = "M9 5H7Q5 5 5 8V18Q5 21 8 21H16Q19 21 19 18V8Q19 5 17 5H15M9 3H15V7H9ZM8 13L10 15L15 10"
    const val user = "M8 8A4 4 0 1 1 16 8A4 4 0 1 1 8 8M4 21V20A8 7 0 0 1 20 20V21"
    const val bolt = "M13 2L5 14H11L10 22L19 10H13Z"
    const val washer = "M7 3H17Q20 3 20 6V18Q20 21 17 21H7Q4 21 4 18V6Q4 3 7 3ZM4 8H20M8 5.5H9M15 5.5H16M8 14A4 4 0 1 0 16 14A4 4 0 1 0 8 14"
    const val drop = "M12 3C15.6 7.3 18 10.6 18 13.4A6 6 0 0 1 6 13.4C6 10.6 8.4 7.3 12 3Z"
    const val chart = "M4 4V20H20M8 16V13M13 16V9M18 16V5"
    const val cats = "M5 15A7 7 0 0 0 19 15C19 12 16 9 12 9S5 12 5 15ZM3 9A1.7 1.7 0 1 0 6.4 9A1.7 1.7 0 1 0 3 9M7 5A1.7 1.7 0 1 0 10.4 5A1.7 1.7 0 1 0 7 5M13.6 5A1.7 1.7 0 1 0 17 5A1.7 1.7 0 1 0 13.6 5M17.6 9A1.7 1.7 0 1 0 21 9A1.7 1.7 0 1 0 17.6 9"
    const val more = "M5 12h.1M12 12h.1M19 12h.1"
    const val pin = "M19 10C19 15 12 21 12 21S5 15 5 10A7 7 0 1 1 19 10ZM10 10A2 2 0 1 1 14 10A2 2 0 1 1 10 10"
    const val clock = "M3 12A9 9 0 1 1 21 12A9 9 0 1 1 3 12M12 7V13L16 15"
    const val arrow = "M9 5L16 12L9 19"
    const val edit = "M3 16L16 3L21 8L8 21H3ZM13 6L18 11M13 21H21"
}

@Composable
internal fun Mark(data: String, size: Dp = 21.dp, color: Color = LocalContentColor.current) {
    val path = remember(data) { PathParser().parsePathString(data).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, color, style = Stroke(if (data == Glyph.more) 3f else 1.7f,
                cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
