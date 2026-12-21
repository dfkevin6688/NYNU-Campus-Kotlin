package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

@Composable
internal fun MapPlaceRow(
    title: String,
    subtitle: String,
    icon: String,
    onClick: () -> Unit,
    query: String = "",
    selected: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected) colors.secondaryContainer else colors.surface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 60.dp).clickable(role = Role.Button, onClick = onClick)
                .semantics { if (selected) stateDescription = "已选中" }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(36.dp).background(colors.primaryContainer, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Mark(icon, 18.dp, colors.onPrimaryContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    highlightedPlaceText(title, query), style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        highlightedPlaceText(subtitle, query), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (action == null) Mark(Glyph.arrow, 16.dp, colors.onSurfaceVariant)
        }
        action?.invoke()
    }
}

@Composable
internal fun MapCategoryTile(title: String, icon: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(colors.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Mark(icon, 20.dp, colors.primary)
        Text(title, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = colors.onSurface)
    }
}

@Composable
private fun highlightedPlaceText(text: String, query: String): androidx.compose.ui.text.AnnotatedString {
    val primary = MaterialTheme.colorScheme.primary
    return remember(text, query, primary) {
        buildAnnotatedString {
            append(text)
            for (range in searchMatchRanges(text, query)) {
                addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = primary), range.first, range.last + 1)
            }
        }
    }
}

internal fun mapBuildingIcon(category: String): String =
    categoryOrder.firstOrNull { it.first == category }?.second?.second ?: mapLessonIcon

internal fun PlaceHit.mapIcon(): String = when (this) {
    is PlaceHit.RoomHit -> Glyph.grid
    is PlaceHit.PointHit -> PointGroups.groupById(groupId)?.iconPath ?: Glyph.pin
    is PlaceHit.BuildingHit -> mapLessonIcon
    is PlaceHit.OutdoorHit -> mapBuildingIcon(building.category)
}


@Composable
internal fun MapBottomPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
internal fun MapPanelHeading(
    title: String,
    onClose: () -> Unit,
    subtitle: String = "",
    closeLabel: String = "关闭",
    action: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (subtitle.isNotBlank()) Text(subtitle, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        action?.invoke()
        IconButton(onClick = onClose, modifier = Modifier.size(48.dp).semantics { contentDescription = closeLabel }) {
            Mark(mapCloseIcon, 18.dp, colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun MapListDialog(
    title: String, closeLabel: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onClose) {
        MapBottomPanel(Modifier.widthIn(max = 440.dp)) {
            MapPanelHeading(title, onClose, closeLabel = closeLabel)
            content()
        }
    }
}

@Composable
internal fun MapActionButton(
    label: String, icon: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = true, enabled: Boolean = true, loading: Boolean = false,
) {
    val body: @Composable RowScope.() -> Unit = {
        if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Mark(icon, 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
    val size = modifier.heightIn(min = 48.dp)
    val shape = RoundedCornerShape(14.dp)
    val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    if (primary) Button(onClick, size, enabled, shape, contentPadding = padding, content = body)
    else FilledTonalButton(onClick, size, enabled, shape, contentPadding = padding, content = body)
}
