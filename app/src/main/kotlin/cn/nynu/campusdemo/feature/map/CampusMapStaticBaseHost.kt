package cn.nynu.campusdemo.feature.map

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope

/**
 * 2.5D 静态底图缓存的页面级生命周期：随页面创建，在切出/退出时释放；系统低内存时丢弃位图与任务。
 * 实际请求与重建由 MapStage 的相机稳定防抖逻辑驱动。
 */
@Composable
internal fun rememberStaticBaseCache(context: Context, scope: CoroutineScope): StaticBaseCache {
    val cache = remember(scope) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val metrics = context.resources.displayMetrics
        val policy = deviceStaticBasePolicy(
            memoryClassMb = am?.memoryClass ?: 128,
            lowRamDevice = am?.isLowRamDevice ?: false,
            screenMaxDimPx = maxOf(metrics.widthPixels, metrics.heightPixels),
        )
        mapPerfLog(context, "staticPolicy margin=${policy.marginFraction} maxBase=${policy.maxBaseBytes / (1024 * 1024)}MiB " +
            "maxTotal=${policy.maxTotalBytes / (1024 * 1024)}MiB coarse=${policy.coarseMaxDim} " +
            "debounce=${policy.debounceMs} gesture=${policy.gestureIntervalMs}")
        StaticBaseCache(scope, policy, perf = { mapPerfLog(context, "staticBase $it") })
    }
    DisposableEffect(cache, context) {
        val app = context.applicationContext
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) cache.trim()
            }
            override fun onLowMemory() { cache.trim() }
            override fun onConfigurationChanged(newConfig: Configuration) {}
        }
        app.registerComponentCallbacks(callbacks)
        onDispose {
            app.unregisterComponentCallbacks(callbacks)
            cache.release()
        }
    }
    return cache
}

/**
 * 45° 瓦片缓存与点位图标资源的页面级生命周期：
 *  - 随地图页注册系统低内存回调，按 onTrimMemory 等级释放瓦片缓存（离屏/后台更积极）；
 *  - 点位图标列表变化时预加载；退出页面时注销回调、释放瓦片缓存与点位图标。
 */
@Composable
internal fun rememberObliqueLoaderLifecycle(
    context: Context,
    loader: ObliqueTileLoader,
    pointIcons: PointIconStore,
    points: List<PublicPoint>,
) {
    LaunchedEffect(points) {
        pointIcons.preload(points.flatMap { listOf(it.icon2d, it.icon3d) }.filter(String::isNotBlank))
    }
    DisposableEffect(loader, context) {
        val app = context.applicationContext
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { loader.onTrimMemory(level) }
            override fun onLowMemory() { loader.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
            override fun onConfigurationChanged(newConfig: Configuration) {}
        }
        app.registerComponentCallbacks(callbacks)
        onDispose {
            app.unregisterComponentCallbacks(callbacks)
            loader.close()
            pointIcons.close()
        }
    }
}
