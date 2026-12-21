package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp

/**
 * P4.11.3 页面 chrome 布局：宽屏右侧栏（顶栏+可滚动卡片）与竖屏顶部/底部分层；
 * 面板实测高度用于计算地图和路线的可见区域。
 */
@Composable
internal fun BoxScope.MapChromeLayout(
    sc: MapScaffold,
    onClose: () -> Unit,
    onBackOverride: () -> Boolean,
    onTopInset: (Float) -> Unit,
    onBottomInset: (Float) -> Unit,
    onOpenPanoramaList: () -> Unit,
    onOpenIndoorRoute: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val state = sc.state
    val manifest = sc.manifest
    val vm = sc.vm
    val onBackAction: () -> Unit = { if (!onBackOverride()) handleCampusMapBack(state, vm, onClose) }
    val onSearchAction: () -> Unit = { vm.openSearch() }
    val bottomCall: @Composable () -> Unit = {
        MapBottomContent(
            state, vm, manifest,
            onOpenPanoramaList = onOpenPanoramaList,
            onOpenRoutePanel = { vm.setNavPanel(true) },
            routePanelVisible = state.navPanelOpen,
            onCollapseRoutePanel = { vm.setNavPanel(false) },
            location = sc.session.snapshot,
            onOpenIndoorRoute = onOpenIndoorRoute,
        )
    }
    if (sc.wide) {
        // 宽屏右侧栏：顶栏 + 分区/楼层条固定在上方，提示与卡片可滚动
        Surface(
            modifier = Modifier.align(Alignment.CenterEnd).width(with(sc.density) { sc.sidebarWidthPx.toDp() }).fillMaxHeight(),
            color = colors.background, contentColor = colors.onSurface,
            shadowElevation = 0.dp, tonalElevation = 0.dp,
        ) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MapHeaderContent(state, manifest, vm, onBackAction, onSearchAction)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { bottomCall() }
            }
        }
    } else {
        // 顶部：返回 + 搜索栏 + 分区 / 楼层条
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to colors.background,
                        .28f to colors.background.copy(alpha = .94f),
                        1f to colors.background.copy(alpha = 0f),
                    ),
                ),
            )
            Column(
                Modifier.fillMaxWidth().semantics { traversalIndex = 0f }
                    .onSizeChanged { onTopInset(it.height.toFloat()) }
                    .statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MapHeaderContent(state, manifest, vm, onBackAction, onSearchAction)
            }
        }
        // 底部：提示条 + 地点卡 / 楼层卡 / 分类入口
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.widthIn(max = 580.dp).fillMaxWidth().semantics { traversalIndex = 20f }
                    .onSizeChanged { onBottomInset(it.height.toFloat()) }
                    .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
                    .heightIn(max = with(sc.density) { sc.height.toDp() * .55f })
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { bottomCall() }
        }
    }
}
