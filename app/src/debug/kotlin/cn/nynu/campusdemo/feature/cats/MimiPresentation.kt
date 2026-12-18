@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private const val detailStar = "M12 3L14.8 8.5L21 9.4L16.5 13.8L17.6 20L12 17L6.4 20L7.5 13.8L3 9.4L9.2 8.5Z"
private const val detailBack = "M15 5L8 12L15 19"

internal data class MimiDetailFit(val inline: Boolean, val coverDp: Int)
internal fun mimiDetailFit(contentWidth: Float, scale: Float) =
    MimiDetailFit(contentWidth / scale.coerceAtLeast(1f) >= 300f,
        if (contentWidth < 283f || scale >= 1.2f) 88 else if (contentWidth < 316f) 100 else 124)

internal fun mimiDetailVoteLabel(text: String) = if (text == "投 票") "投 1 票" else text

@Composable
internal fun MimiBackground(): Brush {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .45f
    val lavender = if (dark) Color(0xFF302945) else Color(0xFFF0E8FB)
    val mist = if (dark) Color(0xFF142E38) else Color(0xFFE3F4F4)
    return Brush.linearGradient(listOf(colors.background, lerp(colors.surfaceContainerLow, lavender, .58f), mist))
}

@Composable
internal fun MimiCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = lerp(colors.surface, colors.surfaceContainerHigh, .32f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .70f)),
    ) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val column = this
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) { column.content() }
        }
    }
}

@Composable
internal fun MimiPill(label: String, back: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, if (back) Color.Transparent else colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (back) colors.primaryContainer.copy(alpha = .55f) else colors.surfaceContainerHigh,
            contentColor = colors.primary,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
    ) {
        if (back) { Mark(detailBack, 15.dp); Spacer(Modifier.width(2.dp)) }
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun MimiDetailToolbar(items: List<JSONObject>, onBack: () -> Unit, action: (String) -> Unit) {
    BoxWithConstraints(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        val options = @Composable {
            items.filter { it.optString("text") in setOf("信息有误", "管理") }.forEach { item ->
                MimiPill(item.optString("text")) { action(item.optString("action")) }
            }
        }
        if (mimiDetailFit(maxWidth.value, LocalDensity.current.fontScale).inline) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                MimiPill("返回咪咪", back = true, onClick = onBack)
                Spacer(Modifier.weight(1f))
                options()
            }
        } else FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MimiPill("返回咪咪", back = true, onClick = onBack)
            options()
        }
    }
}

@Composable
internal fun MimiDetailHero(
    title: String, coverKey: String, metadata: DetailMetadata, controls: DetailControls,
    follow: JSONObject?, action: (String) -> Unit, onCover: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    MimiCard {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fit = mimiDetailFit(maxWidth.value, LocalDensity.current.fontScale)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val touch = if (onCover != null) Modifier.clickable(role = Role.Button, onClick = onCover) else Modifier
                CatImage(coverKey, Modifier.size(fit.coverDp.dp).clip(CircleShape).background(colors.surface)
                    .border(1.dp, colors.outlineVariant.copy(alpha = .5f), CircleShape)
                    .padding(4.dp).clip(CircleShape).then(touch)
                    .semantics { contentDescription = "$title 的封面" })
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = if (fit.coverDp >= 120) MaterialTheme.typography.headlineMedium
                        else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    if (metadata.status.isNotBlank()) Text(metadata.status, color = colors.primary,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (metadata.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        metadata.tags.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant) }
                    }
                }
                val command = follow?.optString("action").orEmpty()
                if (command.isNotBlank()) {
                    val followed = follow?.optBoolean("before") == true || follow?.optString("text") == "取消关注"
                    OutlinedIconButton(
                        onClick = { action(command) },
                        modifier = Modifier.size(48.dp).semantics {
                            contentDescription = if (followed) "取消关注" else "关注"
                            stateDescription = if (followed) "已关注" else "未关注"
                        },
                        shape = CircleShape, border = BorderStroke(1.dp, colors.outlineVariant),
                        colors = IconButtonDefaults.outlinedIconButtonColors(
                            containerColor = if (followed) colors.primaryContainer else colors.surfaceContainerHigh,
                            contentColor = if (followed) colors.primary else colors.onSurfaceVariant,
                        ),
                    ) { Mark(detailStar, 22.dp) }
                }
            }
        }
        if (metadata.photoCount.isNotBlank() || controls.vote != null || controls.upload != null) {
            HorizontalDivider(color = colors.outlineVariant)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = @Composable {
                    if (metadata.photoCount.isNotBlank()) Text(metadata.photoCount,
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                val actions = @Composable {
                    controls.vote?.let { MimiPill(mimiDetailVoteLabel(it.optString("text"))) { action(it.optString("action")) } }
                    controls.upload?.let { MimiPill(it.optString("text")) { action(it.optString("action")) } }
                }
                if (mimiDetailFit(maxWidth.value, LocalDensity.current.fontScale).inline) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { count() }
                        actions()
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    count()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) { actions() }
                }
            }
        }
    }
}

@Composable
internal fun MimiDetailIntroduction(body: String, edit: JSONObject?, action: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    MimiCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("介绍", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            edit?.let {
                TextButton(onClick = { action(it.optString("action")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(it.optString("text"), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text(body.ifBlank { "还没有介绍。" },
            color = if (body.isBlank()) colors.onSurfaceVariant else colors.onSurface,
            style = MaterialTheme.typography.bodyLarge)
    }
}
