@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.FlowRow
import org.json.JSONObject

@Composable
private fun NativeLaundryFavorites(
    shelf: FavoriteShelf?,
    busy: Boolean,
    message: String,
    open: (FavoriteKey, Int) -> Unit,
) {
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Glass {
                Text("收藏设备", style = MaterialTheme.typography.titleMedium)
                if (busy) Text("正在查询…")
                if (shelf == null) Text("收藏暂时无法读取，请返回后重试。")
                else if (shelf.rows.isEmpty()) Text("暂无收藏，可在设备详情里添加。")
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (shelf != null) items(shelf.rows, key = { it.key.stableKey }) { item ->
            val title = washerAddress(item.name).label().ifBlank { item.label }
            Glass {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.width(6.dp))
                    Text("已收藏")
                }
                if (item.name.isNotBlank() && item.name != title) Text(item.name, style = MaterialTheme.typography.bodySmall)
                if (item.label != title && item.label != item.name) Text(item.label, style = MaterialTheme.typography.bodySmall)
                Text(item.status, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { open(item.key, shelf.revision) }, enabled = !busy) {
                    Text(if (item.key.kind == FavoriteKind.WASHER) "查看设备" else "查看洗衣房")
                }
            }
        }
    }
}

@Composable
internal fun NativeLaundry(
    data: JSONObject, action: (String) -> Unit, openFavorite: (FavoriteKey, Int) -> Unit,
    nearbyFloor: (String, String) -> Unit, openNearby: (FavoriteKey, String) -> Unit,
    nearbyControl: (String, String) -> Unit,
) {
    val busy = data.optBoolean("busy", false)
    val stage = data.optString("stage")
    val message = data.optString("message")
    if (stage == "favorites") {
        val shelf = remember(data) { laundryFavoriteShelf(data.optJSONObject("favoriteShelf")) }
        NativeLaundryFavorites(shelf, busy, message, openFavorite)
        return
    }
    val rows = data.optJSONArray("rows")
    val panel = data.optJSONObject("panel")
    val availability = if (stage == "availability") remember(data) {
        laundryAvailabilityView(data.optJSONObject("availability"))
    } else null
    val controls = data.optJSONArray("controls")
    val nearby = if (stage == "nearby") remember(data, busy) {
        laundryNearbyShelf(data.optJSONObject("nearbyShelf"), busy)
    } else null
    val navigation = if (stage == "nearby") remember(data) {
        laundryNearbyNavigation(data.optJSONObject("nearbyShelf")?.optJSONObject("navigation"))
    } else null
    var floorsOpen by remember(nearby?.stamp, navigation?.stamp) { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Glass {
                Text(when (stage) {
                    "availability" -> "洗衣房状态"
                    "scanned" -> "洗衣机详情"
                    "nearby" -> "附近洗衣机"
                    else -> "洗衣服务"
                }, style = MaterialTheme.typography.titleMedium)
                if (busy) Text("正在查询…")
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (stage == "availability") item {
            Glass {
                val view = availability
                if (view == null) Text("洗衣房状态暂时无法读取，请刷新重试。")
                else UtilityPanel(view.place, view.title, view.status, view.lines)
            }
        } else if (panel != null) item { Glass { UtilityPanel(panel) } }
        if ((controls?.length() ?: 0) > 0 || navigation?.controls?.isNotEmpty() == true) {
            item {
                Glass {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (i in 0 until (controls?.length() ?: 0)) {
                            val c = controls?.optJSONObject(i) ?: continue
                            val label = c.optString("label")
                            val act = c.optString("action")
                            if (label.isBlank() || act.isBlank()) continue
                            val isFloor = stage == "nearby" && act == "ujing-select-floor"
                            val floorReady = nearby != null && !nearby.other && nearby.floors.isNotEmpty()
                            OutlinedButton(onClick = {
                                if (isFloor) floorsOpen = true else action(act)
                            }, enabled = !busy && (!isFloor || floorReady)) {
                                Text(if (c.optBoolean("selected")) "✓ $label" else label)
                            }
                        }
                        navigation?.let { chooser ->
                            for (choice in chooser.controls) {
                                val floorReady = nearby != null && !nearby.other && nearby.floors.isNotEmpty()
                                OutlinedButton(
                                    onClick = { if (choice.isFloor) floorsOpen = true else nearbyControl(choice.key, chooser.stamp) },
                                    enabled = !busy && (!choice.isFloor || floorReady),
                                ) { Text(if (choice.selected) "✓ ${choice.title}" else choice.title) }
                            }
                        }
                    }
                }
            }
        }
        if (stage == "nearby") {
            when {
                nearby == null -> item { Glass { Text("附近列表暂时无法读取，请刷新重试。") } }
                nearby.other && nearby.loaded -> item {
                    Glass { Text("其他洗衣点"); Text("距离按东区宿舍区中心计算，楼栋待确认") }
                }
            }
            if (nearby != null && nearby.loaded && nearby.rows.isEmpty() && !busy) {
                item {
                    Glass {
                        Text(when {
                            nearby.other -> "暂未查到其他洗衣点"
                            nearby.selectedFloor.isNotEmpty() && nearby.selectedFloor != "unknown" ->
                                "${nearby.selectedFloor} 楼暂未查到洗衣点"
                            else -> "当前筛选条件下暂无洗衣机，可换楼层或扫码。"
                        })
                    }
                }
            }
            if (nearby != null) items(nearby.rows, key = { it.key.stableKey }) { row ->
                Glass {
                    val title = if (nearby.other) row.title else washerAddress(row.title).label().ifBlank { row.label }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        if (row.favorite) { Spacer(Modifier.width(6.dp)); Text("已收藏") }
                    }
                    if (row.title.isNotBlank() && row.title != title) Text(row.title, style = MaterialTheme.typography.bodySmall)
                    if (row.label.isNotBlank() && row.label != title && row.label != row.title) Text(row.label)
                    Text(row.status, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { openNearby(row.key, nearby.stamp) }, enabled = !busy) {
                        Text(if (row.key.kind == FavoriteKind.WASHER) "查看设备" else "查看洗衣房")
                    }
                }
            }
        }
        if (stage != "nearby" && rows != null && rows.length() > 0) {
            items(rows.length()) { idx ->
                val r = rows.optJSONObject(idx) ?: return@items
                val name = r.optString("name")
                val label = r.optString("label")
                val status = r.optString("status")
                val ctrl = r.optString("action")
                val fav = r.optBoolean("favorite", false)
                val addr = washerAddress(name)
                Glass {
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(addr.label(), style = MaterialTheme.typography.titleSmall)
                            if (fav) {
                                Spacer(Modifier.width(6.dp))
                                Text("已收藏")
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (addr.label().isNotBlank() && addr.label() != name) {
                            Text(name, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(2.dp))
                        if (label != name && label != addr.label()) Text(label, style = MaterialTheme.typography.bodySmall)
                        if (status.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(status, style = MaterialTheme.typography.bodySmall)
                        }
                        if (ctrl.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Button(onClick = { action(ctrl) }, enabled = !busy) {
                                Text(if ("washer" in ctrl) "查看设备" else "查看洗衣房")
                            }
                        }
                    }
                }
            }
        }
    }
    if (floorsOpen && nearby != null) AlertDialog(
        onDismissRequest = { floorsOpen = false },
        title = { Text("选择楼层") },
        confirmButton = { TextButton({ floorsOpen = false }) { Text("取消") } },
        text = {
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(listOf("") + nearby.floors, key = { it }) { floor ->
                    val label = when (floor) { "" -> "全部楼层"; "unknown" -> "楼层待确认"; else -> "${floor}楼" }
                    TextButton(onClick = {
                        floorsOpen = false
                        nearbyFloor(floor, nearby.stamp)
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (floor == nearby.selectedFloor) "✓ $label" else label)
                    }
                }
            }
        },
    )
}
