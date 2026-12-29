package cn.nynu.campusdemo.feature.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun LearningPicker(snapshot: JSONObject, action: (String) -> Unit) {
    val rows = snapshot.getJSONArray("choices")
    val identity = remember(rows) { rows.toString() }
    var selected by remember(identity) {
        mutableStateOf((0 until rows.length()).mapNotNull {
            val row = rows.getJSONObject(it)
            row.getString("id").takeIf { id -> id.isNotBlank() && row.optBoolean("checked") }
        }.toSet())
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("要同步的课程", style = MaterialTheme.typography.titleLarge)
        Text(if (selected.isEmpty()) "未选课程，保存后不查询作业" else "已选 ${selected.size} 门",
            style = MaterialTheme.typography.bodyMedium)
        LazyColumn(Modifier.weight(1f)) {
            if (rows.length() == 0) item { Text("学习通目前没有可选课程") }
            items(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val id = row.getString("id")
                val checked = id in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .toggleable(checked, enabled = id.isNotEmpty(), role = Role.Checkbox) {
                        selected = if (it) selected + id else selected - id
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(row.getString("name"))
                        if (row.optString("info").isNotEmpty())
                            Text(row.getString("info"), style = MaterialTheme.typography.bodySmall)
                    }
                    Checkbox(checked, null, enabled = id.isNotEmpty())
                }
                HorizontalDivider()
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            if (snapshot.optBoolean("manual")) TextButton({ action("automatic") }) { Text("恢复自动匹配") }
            Button({ action("choose:" + JSONArray(selected.toList())) }) { Text("保存并同步") }
        }
    }
}
