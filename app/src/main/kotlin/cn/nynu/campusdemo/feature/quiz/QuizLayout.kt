package cn.nynu.campusdemo.feature.quiz

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceBar
import cn.nynu.campusdemo.common.CampusWindowTheme

private val quizBookmarkColor = Color(0xFFFFC482)

internal data class QuizCoverColors(
    val container: Color,
    val title: Color,
    val detail: Color,
)

@Composable
internal fun quizCoverColors(): QuizCoverColors {
    val colors = MaterialTheme.colorScheme
    return if (colors.background.luminance() < 0.45f) {
        QuizCoverColors(
            Color(0xFF193650), Color.White, Color(0xFFC5DBEC),
        )
    } else {
        QuizCoverColors(
            colors.primaryContainer, colors.onPrimaryContainer, colors.onSurfaceVariant,
        )
    }
}
internal const val QuizSheetIcon = "M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z"
internal const val QuizSearchIcon = "M14.5 14.5L20 20M16 10A6 6 0 1 0 4 10A6 6 0 1 0 16 10"
internal const val QuizBookmarkIcon = "M6 4H18V21L12 17L6 21Z"
internal const val QuizShuffleIcon = "M3 6H6C10 6 14 18 18 18H21M17 14L21 18L17 22M3 18H6C7.3 18 8.5 16.6 9.8 14.7M14 9C15.5 7.1 16.6 6 18 6H21M17 2L21 6L17 10"

@Composable
internal fun QuizPage(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val background = if (dark) Color(0xFF0F2235) else Color(0xFFF5F8FD)
    CampusWindowTheme.SystemBars(dark = dark, statusBarColor = background.toArgb())
    Box(
        Modifier.fillMaxSize().background(background).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 580.dp).fillMaxSize()) {
            CampusServiceBar(title = title, onBack = onBack, actions = actions)
            Column(Modifier.weight(1f), content = content)
            if (footer != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                        footer()
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuizItems(
    scrollKey: String? = null,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = key(scrollKey) { rememberLazyListState() },
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
internal fun QuizPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun QuizSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
internal fun QuizSecondary(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun QuizEmpty(title: String, message: String) {
    QuizPanel {
        QuizSectionTitle(title)
        QuizSecondary(message)
    }
}

/** 加载/下载失败的统一重试卡片：标题 + 说明 + 48dp 触控区主按钮。 */
@Composable
internal fun QuizErrorCard(title: String, message: String, actionLabel: String = "重试", onAction: () -> Unit) {
    QuizPanel {
        QuizSectionTitle(title)
        QuizSecondary(message)
        Button(onAction, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(actionLabel) }
    }
}

@Composable
internal fun QuizPaperArt(modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val paper = if (dark) Color(0xFFE3EEF5) else Color.White
    val backing = if (dark) Color(0xFF547697) else Color(0xFF7DA1C3)
    Canvas(modifier.size(116.dp, 108.dp)) {
        val unit = size.width / 116f
        fun sheet(x: Float, y: Float, color: Color) = drawRoundRect(
            color, Offset(x * unit, y * unit), Size(66 * unit, 78 * unit), CornerRadius(6 * unit),
        )
        rotate(16f, Offset(65 * unit, 53 * unit)) { sheet(34f, 12f, backing) }
        rotate(-13f, Offset(50 * unit, 61 * unit)) {
            sheet(17f, 18f, paper)
            drawRoundRect(quizBookmarkColor, Offset(56 * unit, 18 * unit), Size(16 * unit, 25 * unit), CornerRadius(2 * unit))
            repeat(3) { index ->
                val y = (43 + index * 13) * unit
                drawCircle(Color(0xFF51718C), 2.8f * unit, Offset(28 * unit, y))
                drawLine(Color(0xFF7590A5), Offset(36 * unit, y), Offset(69 * unit, y), 2.4f * unit)
            }
        }
    }
}
