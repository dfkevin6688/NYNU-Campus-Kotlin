package cn.nynu.campusdemo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.feature.hot.HotBoard
import cn.nynu.campusdemo.feature.hot.HotFlow
import cn.nynu.campusdemo.feature.hot.HotUnavailableScreen
import cn.nynu.campusdemo.feature.hot.loadHotSeed
import cn.nynu.campusdemo.feature.hot.hotCacheNote
import cn.nynu.campusdemo.feature.hot.previewPartialBoard
import cn.nynu.campusdemo.feature.hot.previewSummaryBoard

/**
 * 仅 Debug 包：热点新版界面状态预览菜单（不进入 Release）。
 * 用真实布局 + 示例数据展示 0.3.0 的几种前端状态，方便在模拟器里逐项查看。
 */
@Composable
fun HotPreviewMenu() {
    val context = LocalContext.current
    val seed = remember { runCatching { loadHotSeed(context) }.getOrNull() }
    var mode by remember { mutableStateOf("menu") }
    BackHandler(enabled = mode != "menu") { mode = "menu" }
    Surface(Modifier.fillMaxSize().background(CampusServiceBackground()), color = Color.Transparent) {
        when (mode) {
            "normal" -> seed?.let { PreviewHost(it, null) { mode = "menu" } }
            "cached" -> seed?.let { PreviewHost(it, hotCacheNote(it)) { mode = "menu" } }
            "partial" -> seed?.let { PreviewHost(previewPartialBoard(it), null) { mode = "menu" } }
            "summary" -> seed?.let { PreviewHost(previewSummaryBoard(it), null) { mode = "menu" } }
            "empty" -> HotUnavailableScreen({ mode = "menu" }, "暂无可用热点", "离线且没有本地缓存时显示这里。\n稍后再来看看，联网后会自动更新。")
            "disabled" -> HotUnavailableScreen({ mode = "menu" }, "热点内容暂不可用", "运营关闭展示热点内容时显示这里。")
            else -> PreviewMenuList(seed != null) { mode = it }
        }
    }
}

@Composable
private fun PreviewHost(board: HotBoard, cacheNote: String?, onExit: () -> Unit) {
    Box(Modifier.fillMaxSize().background(CampusServiceBackground())) {
        HotFlow(board, cacheNote, onExit)
    }
}

@Composable
private fun PreviewMenuList(seedReady: Boolean, onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("今日热点 · 新版界面预览", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            Text(
                "仅调试包可见。下面每个入口都使用 0.3.0 的真实布局与示例数据，用来查看正常、历史、离线、降级等各种状态。",
                fontSize = 12.5.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant,
            )
            if (!seedReady) {
                Text("示例数据加载失败", color = colors.error, fontSize = 13.sp)
            }
            PreviewEntry("normal", "今日热点 · 下午场（默认）", "顶部显示「12 月 27 日下午场 · 20:32 更新」；右上角「历史」可进入历史热点页，按日期与上午场 / 下午场回看（每天两期，手动刷新替换对应场次）。", colors, onPick)
            PreviewEntry("cached", "离线缓存", "列表顶部出现「离线缓存 · 12 月 27 日 20:32 抓取，联网后自动更新」提示条。", colors, onPick)
            PreviewEntry("partial", "抓取降级（部分成功）", "第 1 条：本期评论暂未同步；第 2 条：详情暂未获取；第 3 条：本快照收录 N 条（共 M 条）。", colors, onPick)
            PreviewEntry("summary", "摘要模式（仅标题摘要）", "平台只允许展示摘要时：详情页只有标题、分类、摘要与「去微信查看」，不显示图片和评论区。", colors, onPick)
            PreviewEntry("empty", "暂无可用热点", "离线且本地没有缓存时的空状态。", colors, onPick)
            PreviewEntry("disabled", "停止展示", "运营关闭展示开关时，全端不再显示热点内容。", colors, onPick)
            Text("提示：进入任一页面后，使用页面内返回箭头或系统返回键回到此菜单。", Modifier.padding(top = 4.dp),
                fontSize = 11.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant.copy(alpha = .82f))
        }
    }
}

@Composable
private fun PreviewEntry(key: String, title: String, desc: String, colors: androidx.compose.material3.ColorScheme, onPick: (String) -> Unit) {
    Surface(
        onClick = { onPick(key) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = colors.surface, contentColor = colors.onSurface,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Text(desc, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
            }
            Mark(Glyph.arrow, 16.dp, colors.onSurfaceVariant)
        }
    }
}
