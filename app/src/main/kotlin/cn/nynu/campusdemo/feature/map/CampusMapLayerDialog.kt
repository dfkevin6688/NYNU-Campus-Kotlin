package cn.nynu.campusdemo.feature.map

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import java.util.Locale

private enum class LayerPage { MAIN, CATEGORY, INFO, HD }

/**
 * 图层面板（底部 ModalBottomSheet）：
 *  - 顶栏“图层”+ 信息/关闭 48dp 热区；二级内容在原面板内切换，返回先回主面板。
 *  - 45° 实景 / 2.5D 示意 两张并排缩略图，点整张切换且面板保留、背景地图实时变化。
 *  - 公共点位 / 全景漫游 / 航拍校园 三个独立开关行；点位开启时显示分类入口。
 *  - 在线高清下载入口仅在真实地图且运行环境允许时显示；正式版/样例包/无实景不显示不可用入口；生产不提供 ZIP 导入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLayerDialog(
    manifest: CampusMapManifest,
    hasObliqueBase: Boolean,
    rasterMode: Boolean,
    hdState: HdSheetState,
    busy: Boolean,
    message: String?,
    messageIsError: Boolean,
    thumbnails: LayerThumbnails,
    onRaster: () -> Unit,
    onVector: () -> Unit,
    onImport: () -> Unit,
    points: List<PublicPoint>,
    showPublicPoints: Boolean,
    publicPointFilter: String?,
    onTogglePublicPoints: () -> Unit,
    onFilterPublicPoints: (String?) -> Unit,
    panoramaScenes: List<PanoramaScene> = emptyList(),
    showGroundPanorama: Boolean = false,
    showAerialPanorama: Boolean = false,
    onToggleGroundPanorama: () -> Unit = {},
    onToggleAerialPanorama: () -> Unit = {},
    onOpenPanoramaList: () -> Unit = {},
    onOpenHdManage: () -> Unit,
    onHdDownload: () -> Unit,
    onHdPause: () -> Unit,
    onHdDelete: () -> Unit,
    onHdViewRaster: () -> Unit,
    onHdLogin: () -> Unit,
    onHdPageVisible: () -> Unit = {},
    debugBuild: Boolean = false,
    onOpenLocationDiagnostics: () -> Unit = {},
    legacyCalibration: LegacyCalibrationInfo = LegacyCalibrationInfo(),
    legacyMessage: String? = null,
    onExportLegacyCalibration: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val compact = LocalConfiguration.current.screenWidthDp <= 340
    val horizontal = if (compact) 14.dp else 20.dp
    var page by remember { mutableStateOf(LayerPage.MAIN) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val realHdAvailable = hasObliqueBase && !manifest.demo && hdState.realAvailable
    val panoAvailable = panoramaScenes.filter { it.available }
    val groundCount = panoAvailable.count { it.kind == PanoramaKind.GROUND }
    val aerialCount = panoAvailable.count { it.kind == PanoramaKind.AERIAL }
    // 进入高清管理页（或登录状态恢复为已登录）时才主动检查最新清单；不在打开图层面板时联网。
    LaunchedEffect(page, hdState.loggedIn, hdState.denied) {
        if (page == LayerPage.HD && hdState.loggedIn && hdState.denied == HdDeniedReason.NONE) onHdPageVisible()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.surface,
        tonalElevation = 0.dp,
        dragHandle = null,
    ) {
        // 二级内容在原面板内切换：系统返回先回主面板，不直接关闭整个面板。
        // 注册在 ModalBottomSheet 内容内，优先于面板自身的关闭返回处理。
        BackHandler(enabled = page != LayerPage.MAIN) { page = LayerPage.MAIN }
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = horizontal)
                .padding(bottom = if (compact) 12.dp else 16.dp),
        ) {
            LayerSheetHeader(
                title = when (page) {
                    LayerPage.MAIN -> "图层"
                    LayerPage.CATEGORY -> "点位分类"
                    LayerPage.INFO -> "地图信息"
                    LayerPage.HD -> "高清实景"
                },
                showBack = page != LayerPage.MAIN,
                showInfo = page == LayerPage.MAIN,
                onBack = { page = LayerPage.MAIN },
                onInfo = { page = LayerPage.INFO },
                onClose = onDismiss,
            )
            when (page) {
                LayerPage.MAIN -> {
                    PreviewPair(
                        hasObliqueBase = hasObliqueBase,
                        rasterSelected = rasterMode && hasObliqueBase,
                        vectorSelected = !rasterMode || !hasObliqueBase,
                        thumbnails = thumbnails,
                        enabled = !busy,
                        compact = compact,
                        onRaster = onRaster,
                        onVector = onVector,
                    )
                    LayerSwitchRow(
                        icon = Glyph.pin,
                        title = "公共点位",
                        checked = showPublicPoints,
                        enabled = !busy && points.isNotEmpty(),
                        onToggle = onTogglePublicPoints,
                        trailing = if (showPublicPoints && points.isNotEmpty()) {
                            {
                                val label = PointGroups.groupById(publicPointFilter)?.title ?: "全部"
                                Row(
                                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                                        .clickable(role = Role.Button) { page = LayerPage.CATEGORY }
                                        .semantics { contentDescription = "点位分类，当前$label" }
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    Mark(Glyph.arrow, 14.dp, colors.onSurfaceVariant)
                                }
                            }
                        } else null,
                    )
                    LayerSwitchRow(
                        icon = Glyph.pano,
                        title = "全景漫游",
                        checked = showGroundPanorama,
                        enabled = !busy && groundCount > 0,
                        onToggle = onToggleGroundPanorama,
                    )
                    LayerSwitchRow(
                        icon = Glyph.plane,
                        title = "航拍校园",
                        checked = showAerialPanorama,
                        enabled = !busy && aerialCount > 0,
                        onToggle = onToggleAerialPanorama,
                    )
                    if ((showGroundPanorama || showAerialPanorama) && panoAvailable.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onOpenPanoramaList() }
                                .padding(start = 32.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "查看全景点位", style = MaterialTheme.typography.bodyMedium,
                                color = colors.primary, fontWeight = FontWeight.Medium,
                            )
                            Mark(Glyph.arrow, 15.dp, colors.primary)
                        }
                    }
                    if (realHdAvailable) {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
                        HdEntryRow(
                            state = hdState,
                            onClick = {
                                if (!hdState.loggedIn) {
                                    // 未登录：直接进入现有校园账号登录流程（不开放下载、不模拟登录）。
                                    onHdLogin()
                                } else {
                                    onOpenHdManage()
                                    page = LayerPage.HD
                                }
                            },
                        )
                    }
                }
                LayerPage.CATEGORY -> {
                    val current = PointGroups.groupById(publicPointFilter)?.id
                    CategoryRow("全部", selected = current == null) {
                        onFilterPublicPoints(null)
                        page = LayerPage.MAIN
                    }
                    PointGroups.groups.forEach { group ->
                        CategoryRow(group.title, selected = current == group.id) {
                            onFilterPublicPoints(group.id)
                            page = LayerPage.MAIN
                        }
                    }
                }
                LayerPage.INFO -> {
                    MapInfoContent(
                        manifest = manifest,
                        hasObliqueBase = hasObliqueBase,
                        hdState = hdState,
                        realHdAvailable = realHdAvailable,
                        busy = busy,
                        message = message,
                        messageIsError = messageIsError,
                        debugBuild = debugBuild,
                        onOpenHd = {
                            onOpenHdManage()
                            page = LayerPage.HD
                        },
                        onImport = onImport,
                        onOpenLocationDiagnostics = onOpenLocationDiagnostics,
                        legacyCalibration = legacyCalibration,
                        legacyMessage = legacyMessage,
                        onExportLegacyCalibration = onExportLegacyCalibration,
                    )
                }
                LayerPage.HD -> {
                    HdManageContent(
                        state = hdState,
                        onLogin = onHdLogin,
                        onDownload = onHdDownload,
                        onPause = onHdPause,
                        onDelete = onHdDelete,
                        onViewRaster = onHdViewRaster,
                    )
                }
            }
        }
    }
}

@Composable
private fun LayerSheetHeader(
    title: String,
    showBack: Boolean,
    showInfo: Boolean,
    onBack: () -> Unit,
    onInfo: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 62.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            LayerHeaderButton("返回", Glyph.back, onBack, Modifier.padding(start = 0.dp))
            Spacer(Modifier.width(2.dp))
        }
        Text(
            title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (showInfo) {
            LayerHeaderButton("地图信息", Glyph.info, onInfo)
        }
        LayerHeaderButton("关闭", Glyph.close, onClose, Modifier.padding(start = 2.dp))
    }
}

@Composable
private fun LayerHeaderButton(label: String, glyph: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Mark(glyph, 22.dp, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PreviewPair(
    hasObliqueBase: Boolean,
    rasterSelected: Boolean,
    vectorSelected: Boolean,
    thumbnails: LayerThumbnails,
    enabled: Boolean,
    compact: Boolean,
    onRaster: () -> Unit,
    onVector: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PreviewTile(
            title = "45° 实景",
            bitmap = thumbnails.raster,
            selected = rasterSelected,
            enabled = enabled && hasObliqueBase,
            compact = compact,
            modifier = Modifier.weight(1f),
            onClick = onRaster,
        )
        PreviewTile(
            title = "2.5D 示意",
            bitmap = thumbnails.vector,
            selected = vectorSelected,
            enabled = enabled,
            compact = compact,
            modifier = Modifier.weight(1f),
            onClick = onVector,
        )
    }
}

@Composable
private fun PreviewTile(
    title: String,
    bitmap: androidx.compose.ui.graphics.ImageBitmap?,
    selected: Boolean,
    enabled: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val imageHeight: Dp = if (compact) 61.dp else 76.dp
    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(bottom = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().height(imageHeight)
                .clip(RoundedCornerShape(14.dp))
                .then(
                    if (selected) Modifier.border(2.dp, colors.primary, RoundedCornerShape(14.dp)).padding(3.dp)
                    else Modifier.border(1.dp, colors.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
                ),
        ) {
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(if (selected) 10.dp else 13.dp))
                    .background(colors.surfaceVariant),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp)
                        .clip(CircleShape).background(colors.primary)
                        .border(1.5.dp, colors.surface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Mark(Glyph.check, 12.dp, colors.onPrimary)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            title,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun LayerSwitchRow(
    icon: String,
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() })
            .alpha(if (enabled) 1f else 0.45f)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mark(icon, 21.dp, colors.onSurfaceVariant)
        Spacer(Modifier.width(11.dp))
        Text(
            title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
        Spacer(Modifier.width(4.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
private fun HdEntryRow(state: HdSheetState, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action: Pair<String, Boolean> = when {
        !state.loggedIn -> "登录后下载" to false
        state.downloading -> (if (state.phase == HdDownloadPhase.VERIFYING) "校验中…" else "${state.percent}%") to false
        state.checking -> "检查中…" to false
        state.installed != null && state.updateReady -> "更新" to false
        state.installed != null && !state.updateAvailable && !state.requiresAppUpdate -> "已安装" to true
        state.denied == HdDeniedReason.UNAVAILABLE -> "暂未开放" to true
        state.denied == HdDeniedReason.TEMP_UNAVAILABLE -> "暂不可用" to true
        state.denied == HdDeniedReason.DEVICE_BLOCKED -> "设备受限" to true
        state.denied == HdDeniedReason.RATE_LIMITED -> "稍后重试" to true
        state.denied == HdDeniedReason.UPGRADE_REQUIRED || state.requiresAppUpdate -> "需更新" to true
        state.denied == HdDeniedReason.NOT_PUBLISHED -> "暂无资源" to true
        state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED -> "重试" to true
        state.paused -> "继续下载" to false
        state.phase == HdDownloadPhase.FAILED && state.canResume -> "继续下载" to false
        state.phase == HdDownloadPhase.FAILED -> "重试" to false
        else -> "下载高清实景 · 11.6 MB" to false
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mark(Glyph.hd, 21.dp, colors.onSurfaceVariant)
        Spacer(Modifier.width(11.dp))
        Text("高清实景", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, modifier = Modifier.weight(1f))
        if (action.first != "下载高清实景 · 11.6 MB") {
            state.sizeLabel?.let {
                Text(it, fontSize = 13.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(end = 10.dp))
            }
        }
        Row(
            Modifier.heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (action.first == "下载高清实景 · 11.6 MB" || action.first == "更新") {
                Mark(Glyph.download, 17.dp, colors.primary)
            }
            Text(action.first, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
            if (action.second) Mark(Glyph.arrow, 15.dp, colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun CategoryRow(title: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title, fontSize = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurface,
        )
        if (selected) Mark(Glyph.check, 20.dp, colors.primary)
    }
}

@Composable
private fun MapInfoContent(
    manifest: CampusMapManifest,
    hasObliqueBase: Boolean,
    hdState: HdSheetState,
    realHdAvailable: Boolean,
    busy: Boolean,
    message: String?,
    messageIsError: Boolean,
    debugBuild: Boolean,
    onOpenHd: () -> Unit,
    onImport: () -> Unit,
    onOpenLocationDiagnostics: () -> Unit,
    legacyCalibration: LegacyCalibrationInfo,
    legacyMessage: String?,
    onExportLegacyCalibration: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var detailsExpanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "45° 实景和 2.5D 示意均可离线查看。全景漫游和航拍校园需联网打开。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        InfoRow("基础地图", manifest.builtAt.take(10).ifBlank { "未知" })
        InfoRow("数据来源", manifest.source.ifBlank { if (manifest.demo) "内置合成样例（仅演示）" else "本机离线数据" })
        InfoRow(
            "高清实景",
            when {
                !realHdAvailable -> "不可用"
                hdState.installed != null -> "已安装"
                else -> "未安装"
            },
        )
        if (realHdAvailable) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onOpenHd)
                    .semantics { contentDescription = "管理高清实景" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("管理高清实景", fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Mark(Glyph.arrow, 16.dp, colors.onSurfaceVariant)
            }
        }
        if (debugBuild && hasObliqueBase && !manifest.demo) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = !busy, role = Role.Button, onClick = onImport)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("本地导入（内部版）", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, modifier = Modifier.weight(1f))
                Text("仅内部版", fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 2.dp))
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = if (messageIsError) colors.error else colors.primary)
            }
        } else {
            InfoRow("本地导入", "仅内部版")
        }
        if (debugBuild) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)
            Text("开发诊断 · Debug", style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onOpenLocationDiagnostics,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "打开定位诊断（Debug）" },
                ) { Text("定位诊断") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { detailsExpanded = !detailsExpanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (detailsExpanded) "收起地图数据" else "地图数据详情")
                }
            }
            if (detailsExpanded) {
                val indoorCount = manifest.buildings.count { it.indoorFile.isNotBlank() && it.floors.isNotEmpty() }
                Text(
                    "版本 ${manifest.version.ifBlank { "未知" }} · 覆盖室内楼栋 $indoorCount 栋 · " +
                        "基础实景包：" + if (hasObliqueBase) "已内置 45° 底图（z19）" else "未安装，仅 2.5D 示意",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
                Text(
                    "地图数据版本与 App 版本相互独立；文件按清单 SHA-256 校验，可选文件缺失时局部降级。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        }
        if (debugBuild && legacyCalibration.hasRecords) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)
            Text("旧版采集记录（Debug 迁移）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "本机保留旧版采集记录 ${legacyCalibration.total} 条（GPS ${legacyCalibration.gps} 条）。采集工具已独立为「南师地图采集助手」；" +
                    "原记录不会被删除，可导出 ZIP 后在该助手的“导入已有记录”中选择导入。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
            legacyCalibration.warning?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.error) }
            OutlinedButton(
                onClick = onExportLegacyCalibration, enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp).padding(top = 2.dp), shape = RoundedCornerShape(14.dp),
            ) { Text("导出旧采集 ZIP") }
            legacyMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.primary) }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 38.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 15.sp, color = colors.onSurface)
        Spacer(Modifier.weight(1f))
        Text(
            value, fontSize = 13.sp, color = colors.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

internal fun formatPackSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    return String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
}
