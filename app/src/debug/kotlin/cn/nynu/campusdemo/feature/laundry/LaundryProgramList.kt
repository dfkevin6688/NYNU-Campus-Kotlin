package cn.nynu.campusdemo.feature.laundry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Mark

internal data class LaundryProgramRow(val name: String, val duration: String, val price: String)

/** Shared presentation only. Live selection and offline confirmation are owned by their callers. */
@Composable
internal fun LaundryProgramList(
    entries: List<LaundryProgramRow>,
    selectedIndex: Int? = null,
    enabled: Boolean = true,
    onChoose: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = colors.surface) {
        Column {
            entries.forEachIndexed { index, entry ->
                if (index != 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp),
                    color = colors.onSurface.copy(alpha = .08f))
                val isSelected = selectedIndex == index
                Surface(
                    onClick = { onChoose(index) },
                    enabled = enabled,
                    color = if (isSelected) colors.primaryContainer.copy(alpha = .6f) else colors.surface,
                    modifier = Modifier.fillMaxWidth().semantics {
                        if (selectedIndex != null) selected = isSelected
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(entry.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold)
                        if (entry.duration.isNotBlank()) Text(entry.duration, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, textAlign = TextAlign.End)
                        if (entry.price.isNotBlank()) Text(entry.price, style = MaterialTheme.typography.labelLarge,
                            color = colors.primary, textAlign = TextAlign.End)
                        val path = when {
                            isSelected -> "M5 12L10 17L19 8"
                            selectedIndex != null -> "M4 12A8 8 0 1 1 20 12A8 8 0 1 1 4 12"
                            else -> "M9 6L15 12L9 18"
                        }
                        Mark(path, 14.dp, if (isSelected) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
