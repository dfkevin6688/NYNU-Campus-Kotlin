@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import cn.nynu.campusdemo.designsystem.CampusAnchoredOverflow
import cn.nynu.campusdemo.designsystem.CatImage
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

private const val detailStar = "M12 3L14.8 8.5L21 9.4L16.5 13.8L17.6 20L12 17L6.4 20L7.5 13.8L3 9.4L9.2 8.5Z"
private const val detailCheck = "M5 12L9 16L19 6"
internal const val mimiBackIcon = "M20 12H4M11 5L4 12L11 19"

internal data class MimiDetailFit(val inline: Boolean, val coverDp: Int)
internal fun mimiDetailFit(contentWidth: Float, scale: Float) =
    MimiDetailFit(contentWidth / scale.coerceAtLeast(1f) >= 300f,
        if (contentWidth < 283f || scale >= 1.2f) 68 else if (contentWidth < 316f) 76 else 84)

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
internal fun MimiCard(
    spacing: androidx.compose.ui.unit.Dp = 12.dp,
    padding: androidx.compose.ui.unit.Dp = 15.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = lerp(colors.surface, colors.surfaceContainerHigh, .32f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .70f)),
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(spacing)) {
            val column = this
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) { column.content() }
        }
    }
}

@Composable
internal fun MimiPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.surfaceContainerHigh,
            contentColor = colors.primary,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun MimiDetailToolbar(items: List<JSONObject>, onBack: () -> Unit, action: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val options = items.filter { it.optString("text") in setOf("信息有误", "管理") }
    BoxWithConstraints(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val compact = maxWidth.value / LocalDensity.current.fontScale < if (options.size > 1) 302f else 240f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = onBack, modifier = Modifier.size(48.dp)
                .semantics { contentDescription = "返回咪咪" }) {
                Mark(mimiBackIcon, 21.dp, colors.primary)
            }
            Spacer(Modifier.width(10.dp))
            Text("猫咪档案", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, color = colors.onSurface)
            if (compact && options.isNotEmpty()) {
                CampusAnchoredOverflow("档案操作") { close ->
                    options.forEach { item ->
                        DropdownMenuItem(text = { Text(item.getString("text")) },
                            onClick = { close(); action(item.getString("action")) })
                    }
                }
            } else options.forEach { item ->
                TextButton({ action(item.getString("action")) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(item.getString("text"), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun FollowCat(follow: JSONObject, action: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val followed = follow.optBoolean("before") || follow.optString("text") == "取消关注"
    val busy = follow.optBoolean("busy")
    FilledTonalButton(
        onClick = { action(follow.getString("action")) },
        enabled = !busy && follow.optBoolean("enabled", true),
        modifier = modifier.heightIn(min = 48.dp).semantics {
            contentDescription = if (followed) "取消关注" else "关注"
            stateDescription = if (followed) "已关注" else "未关注"
        },
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = if (followed) colors.primaryContainer else colors.primary,
            contentColor = if (followed) colors.onPrimaryContainer else colors.onPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Mark(if (followed) detailCheck else detailStar, 16.dp)
        Spacer(Modifier.width(5.dp))
        Text(if (busy) "保存中" else if (followed) "已关注" else "关注", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun MimiDetailHero(
    albumId: String, title: String, coverKey: String, metadata: DetailMetadata, controls: DetailControls, body: String,
    follow: JSONObject?, action: (String) -> Unit, onCover: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val followAction = follow?.takeIf { it.optString("action").isNotBlank() }
    MimiCard {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val fit = mimiDetailFit(maxWidth.value, scale)
            val inline = fit.inline || (maxWidth >= 276.dp && scale <= 1.1f && title.length <= 4)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val touch = if (onCover != null) Modifier.clickable(role = Role.Button, onClick = onCover) else Modifier
                    Box(Modifier.size(fit.coverDp.dp).then(mimiPortraitMotion(albumId)).clip(CircleShape).then(touch)
                        .semantics { contentDescription = "$title 的封面" }) {
                        val image = Modifier.fillMaxSize()
                        CatImage(coverKey, if (coverKey.startsWith("cats/portraits/")) image.scale(1.09f) else image)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (metadata.status.isNotBlank()) Text(metadata.status, color = colors.primary,
                                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            if (metadata.photoCount.isNotBlank()) Text(metadata.photoCount,
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (metadata.tags.isNotEmpty()) Text(metadata.tags.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (inline && followAction != null) FollowCat(followAction, action)
                }
                follow?.optString("feedback")?.takeIf { it.isNotBlank() }?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                if (!inline && followAction != null) FollowCat(followAction, action, Modifier.fillMaxWidth())
                if (controls.vote != null || controls.upload != null) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOfNotNull(controls.vote, controls.upload).forEach { item ->
                            val vote = item === controls.vote
                            val text = item.optString("text")
                            FilledTonalButton(
                                { action(item.getString("action")) },
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = colors.surfaceContainerHigh, contentColor = colors.primary),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            ) {
                                Mark(if (vote) Glyph.chart else panelPhotoMark, 18.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(if (vote) mimiDetailVoteLabel(text) else text)
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("介绍", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                controls.menu.firstOrNull { it.optString("text") == "建议修改" }?.let { edit ->
                    TextButton({ action(edit.getString("action")) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Mark(Glyph.edit, 15.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("建议修改", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Text(body.ifBlank { "还没有介绍。" }, color = if (body.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}
