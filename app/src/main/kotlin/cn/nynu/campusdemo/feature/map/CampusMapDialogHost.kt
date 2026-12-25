package cn.nynu.campusdemo.feature.map

import androidx.compose.runtime.Composable

/**
 * P4.11 地图页对话框宿主：图层/高清管理底部面板、全景点位列表、室内路线选择。
 * 由 MapContent 仅传入已协调好的状态与回调，避免页面协调层堆积对话框布局与相机/定位状态。
 */
@Composable
internal fun MapDialogHost(
    sc: MapScaffold,
    obliqueReady: Boolean?,
    hdState: HdSheetState,
    baseUi: BaseMapUiState,
    hdBusy: Boolean,
    hdMessage: String?,
    hdError: Boolean,
    thumbnails: LayerThumbnails,
    layersVisible: Boolean,
    onRaster: () -> Unit,
    onVector: () -> Unit,
    onImport: () -> Unit,
    onOpenHdManage: () -> Unit,
    onHdDownload: () -> Unit,
    onHdPause: () -> Unit,
    onHdDelete: () -> Unit,
    onHdViewRaster: () -> Unit,
    onHdLogin: () -> Unit,
    onHdPageVisible: () -> Unit,
    onBaseCheck: () -> Unit,
    onBaseUpdate: () -> Unit,
    onBaseRedownload: () -> Unit,
    onBaseDelete: () -> Unit,
    onBaseCancel: () -> Unit,
    onOpenLocationDiag: () -> Unit,
    legacyCalibration: LegacyCalibrationInfo,
    legacyMessage: String?,
    onExportLegacyCalibration: () -> Unit,
    onOpenPanoramaList: () -> Unit,
    onDismissLayers: () -> Unit,
    panoramaListVisible: Boolean,
    onSelectPanorama: (PanoramaScene) -> Unit,
    onDismissPanoramaList: () -> Unit,
    indoorRouteVisible: Boolean,
    onConfirmIndoorRoute: (String, String, IndoorVerticalPreference) -> Unit,
    onDismissIndoorRoute: () -> Unit,
) {
    val state = sc.state
    val vm = sc.vm
    if (layersVisible) {
        MapLayerDialog(
            manifest = sc.manifest,
            hasObliqueBase = obliqueReady == true && sc.georef != null,
            rasterMode = sc.rasterMode,
            hdState = hdState,
            baseUi = baseUi,
            busy = hdBusy,
            message = hdMessage,
            messageIsError = hdError,
            thumbnails = thumbnails,
            onRaster = onRaster,
            onVector = onVector,
            onImport = onImport,
            points = state.points,
            showPublicPoints = state.showPublicPoints,
            publicPointFilters = state.publicPointFilters,
            onTogglePublicPoints = { vm.setPublicPointVisibility(!state.showPublicPoints) },
            onSetPublicPointFilters = { vm.setPublicPointFilters(it) },
            panoramaScenes = state.panoramas,
            showGroundPanorama = state.showGroundPanorama,
            showAerialPanorama = state.showAerialPanorama,
            onToggleGroundPanorama = { vm.setPanoramaLayer(PanoramaKind.GROUND, !state.showGroundPanorama) },
            onToggleAerialPanorama = { vm.setPanoramaLayer(PanoramaKind.AERIAL, !state.showAerialPanorama) },
            onOpenPanoramaList = onOpenPanoramaList,
            onOpenHdManage = onOpenHdManage,
            onHdDownload = onHdDownload,
            onHdPause = onHdPause,
            onHdDelete = onHdDelete,
            onHdViewRaster = onHdViewRaster,
            onHdLogin = onHdLogin,
            onHdPageVisible = onHdPageVisible,
            onBaseCheck = onBaseCheck,
            onBaseUpdate = onBaseUpdate,
            onBaseRedownload = onBaseRedownload,
            onBaseDelete = onBaseDelete,
            onBaseCancel = onBaseCancel,
            debugBuild = sc.debugBuild,
            onOpenLocationDiagnostics = onOpenLocationDiag,
            legacyCalibration = legacyCalibration,
            legacyMessage = legacyMessage,
            onExportLegacyCalibration = onExportLegacyCalibration,
            onDismiss = onDismissLayers,
        )
    }
    if (panoramaListVisible && state.panoramas.any { it.available }) {
        PanoramaListDialog(
            scenes = state.panoramas.filter { it.available },
            selectedId = state.selectedPanoramaId,
            onSelect = onSelectPanorama,
            onDismiss = onDismissPanoramaList,
        )
    }
    val indoorFloors = state.floors
    if (indoorRouteVisible && indoorFloors != null) {
        IndoorRouteDialog(
            floors = indoorFloors, currentLevel = state.floorLevel, currentRoomId = state.selectedRoomId,
            currentPreference = state.indoorPreference, onConfirm = onConfirmIndoorRoute, onDismiss = onDismissIndoorRoute,
        )
    }
}
