package cn.nynu.campusdemo.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import cn.nynu.campusdemo.feature.laundry.washerAddress

@Composable
internal fun UtilityPanel(panel: JSONObject) {
    val source = panel.optJSONArray("lines")
    val lines = if (source == null) emptyList() else List(source.length()) { source.optString(it) }
    UtilityPanel(panel.optString("place"), panel.optString("title"), panel.optString("status"), lines)
}

@Composable
internal fun UtilityPanel(place: String, title: String, status: String, lines: List<String>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (place.isNotBlank()) {
            val label = washerAddress(place).label()
            Text(label, style = MaterialTheme.typography.titleMedium)
            if (label != place) Text(place, style = MaterialTheme.typography.bodySmall)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(status, color = MaterialTheme.colorScheme.primary)
        for (line in lines) Text(line, style = MaterialTheme.typography.bodyMedium)
    }
}
