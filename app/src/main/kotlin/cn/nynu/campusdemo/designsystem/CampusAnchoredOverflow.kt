package cn.nynu.campusdemo.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

/** Page actions are anchored to their own top-right button, never to the page bottom. */
@Composable
internal fun CampusAnchoredOverflow(
    label: String,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val close = { expanded = false }
    Box {
        IconButton({ expanded = true }, Modifier.size(48.dp).semantics { contentDescription = label }) {
            Mark(Glyph.more, 22.dp, colors.onSurface.copy(.78f))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = close,
            shape = RoundedCornerShape(22.dp),
            containerColor = colors.surface,
            tonalElevation = 0.dp,
            shadowElevation = 5.dp,
            border = BorderStroke(1.dp, colors.primary.copy(.13f)),
        ) { content(close) }
    }
}

@Composable
internal fun CampusOverflowAction(
    label: String,
    icon: String,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.primary.copy(alpha = if (enabled) 1f else .45f)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(15.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = action)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(Modifier.size(30.dp).background(colors.primary.copy(.09f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Mark(icon, 18.dp, ink)
        }
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
            color = colors.onSurface.copy(alpha = if (enabled) 1f else .45f))
    }
}
