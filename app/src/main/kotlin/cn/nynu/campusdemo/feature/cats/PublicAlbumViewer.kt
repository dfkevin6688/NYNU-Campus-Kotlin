package cn.nynu.campusdemo.feature.cats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import cn.nynu.campusdemo.designsystem.CatImage
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

internal const val PUBLIC_VIEWER_MIN_SCALE = 1f
internal const val PUBLIC_VIEWER_MAX_SCALE = 4f
internal const val PUBLIC_VIEWER_DOUBLE_TAP_SCALE = 2.5f

private const val VIEWER_BACK_ICON = "M20 12H4M11 5L4 12L11 19"

/** Clamps viewer zoom scale into the supported `[1f, 4f]` range. */
internal fun clampViewerScale(scale: Float): Float =
    if (!scale.isFinite()) PUBLIC_VIEWER_MIN_SCALE
    else scale.coerceIn(PUBLIC_VIEWER_MIN_SCALE, PUBLIC_VIEWER_MAX_SCALE)

/** Clamps pan translation so a zoomed image stays within its viewport bounds. */
internal fun clampPanOffset(offset: Offset, scale: Float, viewportSize: IntSize): Offset {
    if (!scale.isFinite() || scale <= PUBLIC_VIEWER_MIN_SCALE ||
        viewportSize.width <= 0 || viewportSize.height <= 0 ||
        !offset.x.isFinite() || !offset.y.isFinite()) {
        return Offset.Zero
    }
    val clampedScale = clampViewerScale(scale)
    val maxX = viewportSize.width * (clampedScale - 1f) / 2f
    val maxY = viewportSize.height * (clampedScale - 1f) / 2f
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

/** Chooses the next scale for double-tap zoom toggling between 1x and 2.5x. */
internal fun doubleTapZoomTarget(currentScale: Float): Float =
    if (!currentScale.isFinite() || currentScale > 1.05f) PUBLIC_VIEWER_MIN_SCALE else PUBLIC_VIEWER_DOUBLE_TAP_SCALE

/** Computes the clamped pan offset focused around [tap] after a double-tap scale change. */
internal fun doubleTapPanOffset(
    tap: Offset,
    viewportSize: IntSize,
    currentScale: Float,
    targetScale: Float,
): Offset {
    if (targetScale <= 1.02f || viewportSize.width <= 0 || viewportSize.height <= 0 ||
        !tap.x.isFinite() || !tap.y.isFinite()) {
        return Offset.Zero
    }
    val centerX = viewportSize.width / 2f
    val centerY = viewportSize.height / 2f
    val ratio = clampViewerScale(targetScale) / clampViewerScale(currentScale)
    val raw = Offset((centerX - tap.x) * (ratio - 1f), (centerY - tap.y) * (ratio - 1f))
    return clampPanOffset(raw, targetScale, viewportSize)
}

/** Formats the viewer page indicator, preferring [total] when available and coherent. */
internal fun formatViewerPageIndicator(index: Int, loadedCount: Int, total: Long?): String {
    if (loadedCount <= 0) return "0 / 0 已加载"
    val position = index.coerceIn(0, loadedCount - 1) + 1
    return if (total != null && total >= loadedCount.toLong()) "$position / $total"
    else "$position / $loadedCount 已加载"
}

/** Returns true when viewing the last idle photo should automatically trigger next-page loading. */
internal fun shouldAutoRequestNextPage(
    isScrollInProgress: Boolean,
    isCurrentSelection: Boolean,
    album: PublicAlbum,
    activePhotoId: String,
): Boolean = !isScrollInProgress && isCurrentSelection && !album.info.retryable && album.canRequestPage(activePhotoId)

/** Returns valid neighboring indices `[index - 1, index + 1]` for browse-image preheating. */
internal fun adjacentPrefetchIndices(index: Int, count: Int): List<Int> {
    if (count <= 0 || index !in 0 until count) return emptyList()
    return buildList(2) {
        if (index - 1 >= 0) add(index - 1)
        if (index + 1 < count) add(index + 1)
    }
}

/** Returns true when a 1x vertical swipe gesture clearly intends to dismiss the viewer. */
internal fun shouldSwipeDownToClose(totalDx: Float, totalDy: Float, thresholdPx: Float): Boolean =
    totalDx.isFinite() && totalDy.isFinite() && thresholdPx > 0f &&
        totalDy > thresholdPx && abs(totalDy) > abs(totalDx) * 1.8f

/** Formats the floating zoom badge label shown while zoomed in. */
internal fun formatZoomBadge(scale: Float): String =
    String.format(Locale.US, "%.1f×", clampViewerScale(scale))

private data class BrowseFrame(
    val selection: PublicAlbumSelection? = null,
    val url: String = "",
    val image: ImageBitmap? = null,
    val loading: Boolean = false,
)

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PublicAlbumViewer(
    album: PublicAlbum,
    start: PublicAlbumSelection,
    title: String,
    load: suspend (PublicAlbumSelection, String) -> ImageBitmap?,
    onPageRequest: (String, String?, String?) -> Unit,
    onOldViewer: (NativePhotoGesture) -> Boolean,
    onClose: () -> Unit,
    nativeActions: MimiViewerActions? = null,
) {
    val outerScheme = MaterialTheme.colorScheme
    var selected by remember(start) { mutableStateOf(start) }
    val latestAlbum by rememberUpdatedState(album)
    val index = remember(album, selected) { rebindPhoto(selected, album) }
    if (index == null) {
        LaunchedEffect(album.id, selected) { onClose() }
        return
    }
    val active = album.photos[index]
    val request = selected
    var showOriginal by remember(request) { mutableStateOf(false) }
    var original by remember(request) { mutableStateOf<MimiViewerOriginal?>(null) }
    var originalLoading by remember(request) { mutableStateOf(false) }
    var likeOverride by remember(request, active.liked, active.likes) { mutableStateOf<MimiViewerLike?>(null) }
    var nativeActionBusy by remember(request) { mutableStateOf(false) }
    var nativeIssue by remember(request) { mutableStateOf("") }
    var nativeMenu by remember(request) { mutableStateOf(false) }
    val uncertainLikes = remember(album.id, album.visit) { mutableStateMapOf<String, Boolean>() }
    val latestSelection by rememberUpdatedState(selected)
    LaunchedEffect(request, showOriginal, nativeActions != null) {
        if (!showOriginal || original != null || nativeActions == null) return@LaunchedEffect
        originalLoading = true
        try {
            val reply = nativeActions.loadOriginal(request)
            if (latestSelection == request) {
                original = reply
                if (reply == null) {
                    showOriginal = false
                    nativeIssue = ViewerIssues.ORIGINAL_UNAVAILABLE
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (latestSelection == request) {
                showOriginal = false
                nativeIssue = ViewerIssues.ORIGINAL_UNAVAILABLE
            }
        } finally {
            if (latestSelection == request) originalLoading = false
        }
    }
    var retry by remember(active.id, active.browse) { mutableIntStateOf(0) }
    val result by produceState(BrowseFrame(), request, active.browse, retry) {
        if (active.browse.isBlank()) { value = BrowseFrame(); return@produceState }
        value = BrowseFrame(request, active.browse, loading = true)
        val image = try { load(request, active.browse) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        value = BrowseFrame(request, active.browse, image)
    }
    // ProduceState can retain a value at a key transition. Never draw a previous photo in the next slot.
    val frame = result.takeIf { it.selection == request && it.url == active.browse }
        ?: BrowseFrame(request, active.browse, loading = active.browse.isNotBlank())
    val order = remember(album.photos) { album.photos.map { it.id } }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        MaterialTheme(colorScheme = outerScheme) {
            key(order) {
                // Re-initialize only when identity order changes, at the same selected photo.
                val pager = rememberPagerState(initialPage = index) { album.photos.size }
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                val touchSlop = LocalViewConfiguration.current.touchSlop
                val dismissThresholdPx = remember(density) { with(density) { 96.dp.toPx() } }

                var chromeVisible by remember { mutableStateOf(true) }
                var scale by remember { mutableFloatStateOf(PUBLIC_VIEWER_MIN_SCALE) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                var dismissOffsetY by remember { mutableFloatStateOf(0f) }
                var viewportSize by remember { mutableStateOf(IntSize.Zero) }

                LaunchedEffect(pager, order) {
                    snapshotFlow { pager.settledPage }.collect { position ->
                        val latest = latestAlbum
                        if (latest.matchesPage(album.id, album.visit) && latest.photos.map { it.id } == order) {
                            order.getOrNull(position)?.let {
                                selected = PublicAlbumSelection(album.id, it, album.visit)
                            }
                        }
                    }
                }
                LaunchedEffect(pager.settledPage, active.id) {
                    scale = PUBLIC_VIEWER_MIN_SCALE
                    offset = Offset.Zero
                    dismissOffsetY = 0f
                }

                fun isCurrentSelection(): Boolean =
                    !pager.isScrollInProgress && order.getOrNull(pager.settledPage) == active.id &&
                        selected == request && latestAlbum.matchesPage(request.album, request.visit)

                val liked = likeOverride?.liked ?: active.liked
                val likes = likeOverride?.likes ?: active.likes
                val uncertain = uncertainLikes[active.id] == true
                val bursts = remember(request) { mutableStateListOf<LikeBurst>() }
                var viewerOrigin by remember { mutableStateOf(Offset.Zero) }
                var buttonCenter by remember { mutableStateOf(Offset.Zero) }
                var buttonTap by remember(request) { mutableStateOf<Offset?>(null) }
                fun changeLike(desired: Boolean, point: Offset) {
                    val host = nativeActions
                    val decision = decideViewerLike(
                        liked, desired, host != null, isCurrentSelection(), uncertain, nativeActionBusy,
                    ) ?: return
                    // Give each gesture its own animation, but serialize server writes.
                    if (decision.animateBurst) {
                        if (bursts.size >= 6) bursts.removeAt(0)
                        bursts.add(LikeBurst(point))
                    }
                    if (!decision.startRequest) return
                    val before = liked ?: return
                    nativeActionBusy = true
                    scope.launch {
                        val reply = try { host!!.setLiked(request, before, desired) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        if (reply == null) uncertainLikes[request.photoId] = true
                        if (latestSelection == request) {
                            nativeActionBusy = false
                            if (reply == null) nativeIssue = ViewerIssues.LIKE_UNCONFIRMED
                            else {
                                likeOverride = reply
                                nativeIssue = ""
                            }
                        }
                    }
                }
                val doubleLike by rememberUpdatedState({ point: Offset -> changeLike(true, point) })

                LaunchedEffect(
                    active.id,
                    selected,
                    album.visit,
                    album.photos.size,
                    album.info.hasMore,
                    album.info.busy,
                    album.info.retryable,
                    pager.isScrollInProgress,
                ) {
                    if (shouldAutoRequestNextPage(pager.isScrollInProgress, isCurrentSelection(), latestAlbum, active.id)) {
                        onPageRequest(request.album,request.visit,request.photoId)
                    }
                }

                LaunchedEffect(index, order, album.visit) {
                    for (neighborIndex in adjacentPrefetchIndices(index, latestAlbum.photos.size)) {
                        val neighbor = latestAlbum.photos.getOrNull(neighborIndex) ?: continue
                        if (neighbor.browse.isBlank()) continue
                        val target = PublicAlbumSelection(latestAlbum.id, neighbor.id, latestAlbum.visit)
                        try {
                            load(target, neighbor.browse)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                }

                val cardBg = Color(0xDB14202F)
                val textPrimary = Color.White
                val textSecondary = Color(0xFFD3DFEB)
                val btnBg = Color.White.copy(alpha = .15f)
                val btnFg = Color.White

                Box(Modifier.fillMaxSize().background(Color(0xFF080C12))
                    .onGloballyPositioned { viewerOrigin = it.positionInRoot() }) {
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.fillMaxSize(),
                        userScrollEnabled = scale <= 1.02f,
                        key = { order[it] },
                    ) { n ->
                        val photo = album.photos[n]
                        val isActivePage = photo.id == active.id
                        val publicImage = if (isActivePage) {
                            if (showOriginal) original?.image ?: frame.image else frame.image
                        } else null
                        val pageScale = if (isActivePage) scale else PUBLIC_VIEWER_MIN_SCALE
                        val pageOffset = if (isActivePage) offset else Offset.Zero
                        val pageDismissY = if (isActivePage) dismissOffsetY else 0f

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .onSizeChanged { if (isActivePage) viewportSize = it }
                                .pointerInput(isActivePage) {
                                    if (!isActivePage) return@pointerInput
                                    detectTapGestures(
                                        onTap = { chromeVisible = !chromeVisible },
                                        onDoubleTap = { point -> doubleLike(point) },
                                    )
                                }
                                .pointerInput(isActivePage, dismissThresholdPx, touchSlop) {
                                    if (!isActivePage) return@pointerInput
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        var totalDx = 0f
                                        var totalDy = 0f
                                        var lockedHorizontal = false
                                        var verticalDismissing = false
                                        var multiTouchUsed = false
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.size >= 2) {
                                                multiTouchUsed = true
                                                verticalDismissing = false
                                                dismissOffsetY = 0f
                                                val zoom = event.calculateZoom()
                                                val pan = event.calculatePan()
                                                val nextScale = clampViewerScale(scale * zoom)
                                                val nextOffset = if (nextScale <= 1.02f) Offset.Zero
                                                else clampPanOffset(offset + pan, nextScale, viewportSize)
                                                scale = nextScale
                                                offset = nextOffset
                                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                            } else if (pressed.size == 1 && !multiTouchUsed) {
                                                val change = pressed[0]
                                                val delta = change.position - change.previousPosition
                                                if (scale > 1.02f) {
                                                    if (change.positionChanged()) {
                                                        offset = clampPanOffset(offset + delta, scale, viewportSize)
                                                        change.consume()
                                                    }
                                                } else if (!lockedHorizontal) {
                                                    totalDx += delta.x
                                                    totalDy += delta.y
                                                    if (!verticalDismissing) {
                                                        if (abs(totalDx) > touchSlop && abs(totalDx) >= abs(totalDy)) {
                                                            // Leave 1x horizontal drags unconsumed for HorizontalPager.
                                                            lockedHorizontal = true
                                                        } else if (totalDy > touchSlop && abs(totalDy) > abs(totalDx) * 1.8f) {
                                                            verticalDismissing = true
                                                        }
                                                    }
                                                    if (verticalDismissing) {
                                                        dismissOffsetY = totalDy.coerceAtLeast(0f)
                                                        if (change.positionChanged()) change.consume()
                                                    }
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })

                                        if (verticalDismissing) {
                                            if (shouldSwipeDownToClose(totalDx, totalDy, dismissThresholdPx)) {
                                                onClose()
                                            } else {
                                                dismissOffsetY = 0f
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val imageModifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = pageScale
                                    scaleY = pageScale
                                    translationX = pageOffset.x
                                    translationY = pageOffset.y + pageDismissY
                                }
                            if (publicImage != null) {
                                Image(
                                    bitmap = publicImage,
                                    contentDescription = "第 ${n + 1} 张公开照片",
                                    modifier = imageModifier,
                                    contentScale = ContentScale.Fit,
                                )
                            } else {
                                key(photo.thumbnail) {
                                    CatImage(photo.thumbnail, imageModifier, ContentScale.Fit)
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = chromeVisible,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(.72f), Color.Transparent)))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Surface(
                            color = Color.Transparent,
                            modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FilledTonalIconButton(
                                    onClick = onClose,
                                    shape = CircleShape,
                                    modifier = Modifier.size(48.dp).semantics { contentDescription = "返回相册" },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = btnBg,
                                        contentColor = btnFg,
                                    ),
                                ) { Mark(VIEWER_BACK_ICON, 20.dp) }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        color = textPrimary,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = formatViewerPageIndicator(index, album.photos.size, album.total),
                                        color = textSecondary,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                if (nativeActions != null) {
                                    Box {
                                        FilledTonalIconButton(
                                            onClick = { nativeMenu = true },
                                            modifier = Modifier.size(48.dp).semantics { contentDescription = "照片操作" },
                                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                containerColor = btnBg, contentColor = btnFg),
                                        ) { Mark(Glyph.more, 24.dp) }
                                        if (nativeMenu) ModalBottomSheet(
                                            onDismissRequest = { nativeMenu = false },
                                            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                                            containerColor = outerScheme.surface,
                                        ) {
                                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                                .padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                                            Text(title + "  ·  " + formatViewerPageIndicator(index, album.photos.size, album.total),
                                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                                    val currentOriginal = original
                                                val save = nativeActions.saveOriginal
                                                if (currentOriginal != null && save != null) DropdownMenuItem(
                                                    leadingIcon = { Mark("M12 3V15M7 10L12 15L17 10M4 16V20H20V16", 21.dp, outerScheme.primary) },
                                                    text = { Text("保存原图") },
                                                    enabled = !nativeActionBusy,
                                                    onClick = {
                                                        nativeMenu = false
                                                        if (isCurrentSelection() && !nativeActionBusy) {
                                                            nativeActionBusy = true
                                                            scope.launch {
                                                                val ok = try { save(request, currentOriginal) }
                                                                catch (e: CancellationException) { throw e }
                                                                catch (_: Exception) { false }
                                                                if (latestSelection == request) {
                                                                    nativeActionBusy = false
                                                                    nativeIssue = if (ok) "原图已保存" else "未能保存原图"
                                                                }
                                                            }
                                                        }
                                                    },
                                                )
                                                val items = listOf("补认照片" to MimiViewerFeature.Tag, "反馈照片信息" to MimiViewerFeature.Appeal) +
                                                    if (nativeActions.isAdmin) listOf("管理照片" to MimiViewerFeature.Admin) else emptyList()
                                                items.forEach { (title, feature) ->
                                                    DropdownMenuItem(text = { Text(title) },
                                                        leadingIcon = { Mark(when (feature) {
                                                            MimiViewerFeature.Tag -> Glyph.cats
                                                            MimiViewerFeature.Appeal -> Glyph.edit
                                                            else -> Glyph.grid
                                                        }, 21.dp, outerScheme.primary) }, onClick = {
                                                        nativeMenu = false
                                                        if (isCurrentSelection() && nativeActions.openFeature(request, feature)) onClose()
                                                    })
                                                }
                                            }
                                        }
                                    }
                                } else if (active.oldViewerAction.isNotBlank()) {
                                    FilledTonalButton(
                                        onClick = {
                                            if (isCurrentSelection() &&
                                                onOldViewer(NativePhotoGesture(request, active.thumbnail, active.browse))) {
                                                onClose()
                                            }
                                        },
                                        shape = RoundedCornerShape(999.dp),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = btnBg,
                                            contentColor = btnFg,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.heightIn(min = 36.dp),
                                    ) { Text("原图与互动", maxLines = 1, style = MaterialTheme.typography.labelLarge) }
                                }
                            }
                        }
                    }

                    if (nativeIssue.isNotEmpty()) {
                        Surface(
                            color = cardBg,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 86.dp, start = 18.dp, end = 18.dp),
                        ) {
                            Text(nativeIssue, Modifier.padding(10.dp), color = textPrimary)
                        }
                    }

                    AnimatedVisibility(
                        visible = scale > 1.05f,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(top = if (chromeVisible) 84.dp else 14.dp, end = 16.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF0E1D2E).copy(alpha = 0.80f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                            modifier = Modifier.clickable {
                                scale = PUBLIC_VIEWER_MIN_SCALE
                                offset = Offset.Zero
                            },
                        ) {
                            Text(
                                text = formatZoomBadge(scale),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }

                    if (chromeVisible && nativeActions != null) {
                        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.68f))))
                            .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 26.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val glass = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(.15f), contentColor = Color.White,
                                disabledContainerColor = Color.White.copy(.08f), disabledContentColor = textSecondary)
                            FilledTonalButton(
                                onClick = {
                                    if (isCurrentSelection()) {
                                        nativeIssue = ""
                                        showOriginal = !showOriginal
                                    }
                                }, enabled = !originalLoading, colors = glass,
                                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp)
                            ) {
                                Text(if (originalLoading) "加载中…" else if (showOriginal) "返回预览" else "查看原图")
                            }
                            Spacer(Modifier.weight(1f))
                            if (liked != null) FilledTonalButton(
                                onClick = {
                                    changeLike(!liked, buttonTap ?: buttonCenter)
                                    buttonTap = null
                                },
                                enabled = !nativeActionBusy && !uncertain, colors = glass,
                                modifier = Modifier.onGloballyPositioned {
                                    buttonCenter = it.positionInRoot() - viewerOrigin + Offset(it.size.width / 2f, it.size.height / 2f)
                                }.pointerInput(request) {
                                    awaitEachGesture {
                                        val tap = awaitFirstDown(false, PointerEventPass.Initial)
                                        buttonTap = buttonCenter + tap.position - Offset(size.width / 2f, size.height / 2f)
                                    }
                                }.semantics { contentDescription = if (liked) "取消点赞" else "点赞" },
                                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp)
                            ) {
                                ViewerHeart(liked, Modifier.size(21.dp))
                                Spacer(Modifier.width(7.dp))
                                Text(if (uncertain) "待确认" else likes?.toString() ?: if (liked) "已赞" else "点赞")
                            }
                        }
                    }
                    if (chromeVisible) {
                        Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                            .padding(bottom = if (nativeActions != null) 72.dp else 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (frame.loading || originalLoading || album.info.busy) {
                                CircularProgressIndicator(Modifier.size(22.dp), color = textSecondary, strokeWidth = 2.dp)
                            } else {
                                if (active.browse.isNotBlank() && frame.image == null && !showOriginal) {
                                    FilledTonalButton(onClick = { retry++ }) { Text("重试大图") }
                                }
                                if (album.info.retryable && album.canRequestPage(active.id)) {
                                    FilledTonalButton(onClick = {
                                        if (isCurrentSelection()) onPageRequest(request.album, request.visit, request.photoId)
                                    }) { Text("重试加载照片") }
                                }
                            }
                        }
                    }
                    bursts.forEach { burst ->
                        key(burst) {
                            LikeAnimation(burst, Modifier.matchParentSize()) { bursts.remove(burst) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerHeart(filled: Boolean, modifier: Modifier) {
    val path = remember {
        androidx.compose.ui.graphics.vector.PathParser()
            .parsePathString("M12 21L3.8 13C-2 6 6 0 12 6C18 0 26 6 20.2 13Z").toPath()
    }
    Canvas(modifier) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            if (filled) drawPath(path, Color(0xFFFF6385))
            else drawPath(path, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f))
        }
    }
}

private class LikeBurst(val point: Offset) {
    val angle = if (kotlin.random.Random.nextBoolean()) 13f else -13f
}

@Composable
private fun LikeAnimation(burst: LikeBurst, modifier: Modifier, done: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(burst) {
        progress.animateTo(1f, tween(760, easing = LinearEasing))
        done()
    }
    val heart = remember {
        androidx.compose.ui.graphics.vector.PathParser().parsePathString(
            "M12 22C10 20 1 14 1 8C1 2 8 0 12 5C16 0 23 2 23 8C23 14 14 20 12 22Z"
        ).toPath()
    }
    val fill = remember { Brush.verticalGradient(listOf(Color(0xFFFF739A), Color(0xFFFF174F)), 0f, 22f) }
    Canvas(modifier) {
        val t = progress.value
        val pop = (t / .2f).coerceAtMost(1f)
        val rise = ((t - .22f) / .78f).coerceAtLeast(0f)
        val alpha = ((1f - t) / .4f).coerceIn(0f, 1f)
        val zoom = .16f + .98f * (1 - (1-pop)*(1-pop)) -
            .18f * ((t-.2f)/.15f).coerceIn(0f,1f) + .25f * rise
        val factor = 92.dp.toPx() * zoom / 24f
        translate(burst.point.x, burst.point.y - 112.dp.toPx() * rise * rise) {
            rotate(burst.angle * (1f - t*.65f), Offset.Zero) {
                scale(factor, Offset.Zero) {
                    translate(-12f, -12f) {
                        drawPath(heart, fill, alpha)
                        drawPath(heart, Color.White.copy(.85f * alpha),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(.55f))
                    }
                }
            }
        }
    }
}
