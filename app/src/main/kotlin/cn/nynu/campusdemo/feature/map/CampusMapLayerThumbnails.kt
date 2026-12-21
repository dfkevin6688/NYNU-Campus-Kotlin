package cn.nynu.campusdemo.feature.map

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 图层选择面板的预览缩略图（同一取景区域，异步生成并在内存中复用）。 */
internal class LayerThumbnails {
    var raster by mutableStateOf<ImageBitmap?>(null)
    var vector by mutableStateOf<ImageBitmap?>(null)
}

private const val THUMB_W = 360
private const val THUMB_H = 176

/** 小尺寸缩略图缓存：按底图数据版本/主题/包代次复用，不缓存整屏或整校园大图。 */
private object LayerThumbnailCache {
    private val lru = object : LruCache<String, Bitmap>(16) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(key: String): Bitmap? = lru.get(key)

    fun put(key: String, bitmap: Bitmap) {
        lru.put(key, bitmap)
    }
}

@Composable
internal fun rememberLayerThumbnails(
    scope: CoroutineScope,
    obliqueLoader: ObliqueTileLoader,
    outdoor: OutdoorMap?,
    dataVersion: String,
    palette: MapPalette,
    bounds: MapBounds,
    rasterEnabled: Boolean,
    packGeneration: Int,
): LayerThumbnails {
    val state = remember { LayerThumbnails() }
    LaunchedEffect(outdoor, dataVersion, palette, bounds, rasterEnabled, packGeneration) {
        val map = outdoor ?: return@LaunchedEffect
        if (!bounds.isValid) return@LaunchedEffect
        val focus = thumbnailFocusBounds(bounds)
        val vectorKey = "vector|$dataVersion|${palette.hashCode()}|$THUMB_W" +
            "x$THUMB_H|${focus.minX},${focus.minY},${focus.maxX},${focus.maxY}"
        val rasterKey = "raster|$dataVersion|$packGeneration|$THUMB_W" +
            "x$THUMB_H|${focus.minX},${focus.minY},${focus.maxX},${focus.maxY}"
        val cachedVector = LayerThumbnailCache.get(vectorKey)
        val cachedRaster = if (rasterEnabled) LayerThumbnailCache.get(rasterKey) else null
        if (cachedVector != null) state.vector = cachedVector.asImageBitmap()
        if (cachedRaster != null) state.raster = cachedRaster.asImageBitmap()
        scope.launch {
            if (cachedVector == null) {
                val bmp = withContext(Dispatchers.Default) {
                    runCatching { renderOutdoorThumbnail(map, focus, THUMB_W, THUMB_H, palette) }.getOrNull()
                }
                if (bmp != null) {
                    LayerThumbnailCache.put(vectorKey, bmp)
                    state.vector = bmp.asImageBitmap()
                }
            }
            if (rasterEnabled && cachedRaster == null) {
                val bmp = withContext(Dispatchers.Default) {
                    runCatching {
                        obliqueLoader.renderThumbnail(THUMB_W, THUMB_H, focus.centerX, focus.centerY, focus.width)
                    }.getOrNull()
                }
                if (bmp != null) {
                    LayerThumbnailCache.put(rasterKey, bmp)
                    state.raster = bmp.asImageBitmap()
                }
            }
        }
    }
    return state
}

/** 地图页入口：按当前分区/全校范围取景（与用户当前浏览区域一致），复用异步缩略图缓存。 */
@Composable
internal fun rememberMapLayerThumbnails(
    scope: CoroutineScope,
    obliqueLoader: ObliqueTileLoader,
    outdoor: OutdoorMap,
    manifest: CampusMapManifest,
    zone: String,
    palette: MapPalette,
    rasterEnabled: Boolean,
    packGeneration: Int,
): LayerThumbnails {
    val bounds = remember(manifest, outdoor, zone) {
        val zoneBounds = if (zone != "all") manifest.zone(zone)?.bounds else null
        zoneBounds?.takeIf { it.isValid } ?: outdoor.bounds
    }
    return rememberLayerThumbnails(
        scope, obliqueLoader, outdoor, manifest.version, palette, bounds, rasterEnabled, packGeneration,
    )
}
