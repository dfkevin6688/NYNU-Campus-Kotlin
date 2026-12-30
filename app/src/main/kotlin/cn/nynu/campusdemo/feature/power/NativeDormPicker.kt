package cn.nynu.campusdemo.feature.power

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun NativeDormPicker(
    directory: DormDirectory,
    busy: Boolean,
    issue: String,
    dismiss: () -> Unit,
    fallback: () -> Unit,
    staticLevels: (DormBuilding) -> List<DormFloor>?,
    loadFloor: suspend (DormBuilding, DormFloor) -> DormGroup?,
    choose: (DormChoice) -> Unit,
) {
    var step by remember(directory) { mutableStateOf<DormStep>(DormStep.Areas) }
    var query by remember(step) { mutableStateOf("") }
    val loading = step as? DormStep.LoadingFloor
    LaunchedEffect(loading) {
        if (loading == null) return@LaunchedEffect
        val group = loadFloor(loading.origin.building, loading.floor)
        if (step !== loading) return@LaunchedEffect
        step = if (group == null) DormStep.FloorUnavailable(loading.origin, loading.floor)
            else DormStep.Rooms(loading.origin.building, group, loading.origin)
    }
    val heading = when (step) {
        DormStep.Areas -> "选择校区"
        is DormStep.Buildings -> "选择楼栋"
        is DormStep.Floors, is DormStep.StaticFloors -> "选择楼层"
        is DormStep.LoadingFloor -> "读取房间"
        is DormStep.FloorUnavailable -> "房间目录暂时不可用"
        is DormStep.Missing -> "房间目录未内置"
        is DormStep.Rooms -> "选择房间"
    }
    val page = step
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
                when (page) {
                    DormStep.Areas -> DormOptions(directory.areas.map { it.name to it.id }, busy) {
                        step = directory.pickArea(step, it)
                    }
                    is DormStep.Buildings -> {
                        Text(page.area.name)
                        DormOptions(directory.buildings(page.area).map { it.name to it.id }, busy) {
                            val next = directory.pickBuilding(step, it)
                            step = if (next is DormStep.Missing) {
                                staticLevels(next.building)?.let { levels -> DormStep.StaticFloors(next.building, levels) } ?: next
                            } else next
                        }
                    }
                    is DormStep.Floors -> {
                        Text("${page.building.area.name} · ${page.building.name}")
                        DormOptions(page.groups.mapIndexed { index, group ->
                            ("${group.floor.title} · ${group.rooms.size} 间") to index.toString()
                        }, busy) { index ->
                            page.groups.getOrNull(index.toIntOrNull() ?: -1)?.let { step = step.pickDormFloor(it.floor) }
                        }
                    }
                    is DormStep.StaticFloors -> {
                        Text("${page.building.area.name} · ${page.building.name}")
                        DormOptions(page.floors.mapIndexed { index, floor -> floor.title to index.toString() }, busy) { index ->
                            page.floors.getOrNull(index.toIntOrNull() ?: -1)?.let { step = DormStep.LoadingFloor(page, it) }
                        }
                    }
                    is DormStep.LoadingFloor -> {
                        Text("${page.origin.building.name} · ${page.floor.title}")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is DormStep.FloorUnavailable -> {
                        Text("暂未读到这一层的房间。可重试，也可从原入口查看。")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { step = DormStep.LoadingFloor(page.origin, page.floor) }, enabled = !busy) {
                                Text("重试")
                            }
                            OutlinedButton(onClick = fallback, enabled = !busy) { Text("使用原入口") }
                        }
                    }
                    is DormStep.Missing -> {
                        Text("${page.building.name}未内置楼层，可从原入口查看。")
                        OutlinedButton(onClick = fallback, enabled = !busy) { Text("使用原入口") }
                    }
                    is DormStep.Rooms -> {
                        Text("${page.building.name} · ${page.group.floor.title}")
                        OutlinedTextField(query, { query = it.take(32) }, label = { Text("按房号搜索") },
                            singleLine = true, enabled = !busy)
                        val results = findDormRooms(page.group, query)
                        if (results.total == 0) Text("没有匹配的房间")
                        else {
                            Text(if (results.total > 24) "找到 ${results.total} 间，可继续缩小范围" else "找到 ${results.total} 间")
                            DormOptions(results.visible.map { it.name to it.id }, busy) { id ->
                                directory.pickRoom(step, id)?.let(choose)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("取消") } },
        dismissButton = if (page == DormStep.Areas) null else ({
            TextButton(onClick = { step = directory.previousDormStep(step) }, enabled = !busy) { Text("上一步") }
        }),
    )
}

@Composable
private fun DormOptions(items: List<Pair<String, String>>, busy: Boolean, choose: (String) -> Unit) {
    if (items.isEmpty()) Text("暂无可选项") else LazyColumn(Modifier.heightIn(max = 236.dp)) {
        items(items, key = { it.second }) { (name, id) ->
            OutlinedButton(onClick = { choose(id) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                Text(name)
            }
        }
    }
}
