package cn.nynu.campusdemo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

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
