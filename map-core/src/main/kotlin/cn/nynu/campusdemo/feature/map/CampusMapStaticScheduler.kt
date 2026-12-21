package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * 单次静态底图构建任务的工作快照（只含不可变值/引用，供后台线程读取）。
 */
class StaticBaseWork(
    val request: StaticBaseRequest,
    val key: StaticBaseKey,
    val size: StaticBaseSize,
    val coarseBounds: MapBounds,
    val coarseDims: IntArray?,
    /** 手势期间的低频预览构建：允许把仍完整覆盖当前视口的中间结果发布并复用。 */
    val allowCover: Boolean = false,
)

class StaticBaseBaseEntry<B : Any>(val payload: B, val key: StaticBaseKey, val size: StaticBaseSize)

class StaticBaseCoarseEntry<C : Any>(
    val payload: C,
    val bounds: MapBounds,
    val dataVersion: String,
    val palette: MapPalette,
    val dims: IntArray,
)

/**
 * 静态底图渲染驱动（生产实现为独立线程上的位图绘制；测试可注入带闸门的假实现）。
 * render* 在后台渲染线程/可挂起上下文中调用；[cancelled] 仅读取调度器代次与生命周期标记。
 */
interface StaticBaseRenderDriver<C : Any, B : Any> {
    fun coarseMatches(entry: StaticBaseCoarseEntry<C>, work: StaticBaseWork): Boolean
    suspend fun renderCoarse(work: StaticBaseWork, cancelled: () -> Boolean): C?
    suspend fun renderBase(work: StaticBaseWork, cancelled: () -> Boolean): B?
    fun onGeometryReleased() {}
    fun onBaseCompleted(work: StaticBaseWork, elapsedMs: Long, published: Boolean) {}
}

/**
 * 2.5D 静态底图调度器（与 Android 位图类型解耦，便于用闸门确定性测试）。
 *
 * 约定：
 *  - [observe] 立即记录最新相机/环境意图，并让不匹配的待发布任务失效（包括直接命中当前底图的
 *    路径）；不启动构建。
 *  - [request] 在相机稳定防抖后调用：先 [observe]，再仅在仍需要且无同目标工作时安排构建。
 *  - 每个调度器实例最多一个后台构建循环；新请求只保留最新“已安排”工作，旧渲染通过代次标记
 *    在检查点退出，绝不在旧任务退出前再开第二个分配/绘制任务。
 *  - 粗图/精图在发布前都校验各自环境、请求代次、当前意图与发布生命周期；[trim]/[release]
 *    之后晚到结果一律丢弃。旧任务清理只在身份匹配时清理 worker 引用，不会清掉新任务状态。
 *  - UI 可继续用旧图随手势变换：相机变化只使不匹配的待发布任务失效，不清除仍可用的旧底图；
 *    仅环境（数据版本/主题/尺寸/密度）改变或 [trim] 时清空底图引用（不主动 recycle）。
 */
class StaticBaseScheduler<C : Any, B : Any>(
    private val scope: CoroutineScope,
    private val policy: StaticBasePolicy,
    private val driver: StaticBaseRenderDriver<C, B>,
    private val clock: () -> Long = { 0L },
    private val onChanged: () -> Unit = {},
    private val onPerf: (String) -> Unit = {},
) {
    private val lock = Any()
    private var generation = 0L

    /** 后台渲染的取消检查只原子读取这两个易失字段，不获取锁。 */
    @Volatile
    private var generationSignal = 0L
    @Volatile
    private var released = false

    private var intent: StaticBaseWork? = null
    private var scheduled: StaticBaseWork? = null
    private var active: StaticBaseWork? = null
    private var activeToken = 0L
    private var workerJob: Job? = null

    var baseEntry: StaticBaseBaseEntry<B>? = null
        private set
    var coarseEntry: StaticBaseCoarseEntry<C>? = null
        private set

    val isReleased: Boolean get() = released

    private fun bumpLocked() {
        generation++
        generationSignal = generation
    }

    private fun coarseDimsFor(req: StaticBaseRequest): IntArray? =
        coarseBitmapSize(req.coarseBounds, policy.coarseMaxDim)

    private fun sizeFor(req: StaticBaseRequest, coarseDims: IntArray?): StaticBaseSize? {
        val coarseBytes = coarseDims?.let { it[0].toLong() * it[1] * 4L } ?: 0L
        return staticBaseSize(req.viewW, req.viewH, policy, coarseBytes)
    }

    private fun keyFor(req: StaticBaseRequest, size: StaticBaseSize): StaticBaseKey = StaticBaseKey(
        dataVersion = req.dataVersion, palette = req.palette, viewW = req.viewW, viewH = req.viewH,
        density = req.density, cx = req.cam.cx, cy = req.cam.cy, scale = req.cam.scale,
        marginX = size.marginX, marginY = size.marginY,
    )

    private fun coarseEnvironmentMatches(entry: StaticBaseCoarseEntry<C>, work: StaticBaseWork): Boolean =
        entry.dataVersion == work.request.dataVersion && entry.palette == work.request.palette &&
            entry.bounds == work.coarseBounds &&
            (work.coarseDims == null || entry.dims.contentEquals(work.coarseDims))

    /**
     * 立即记录最新意图并失效不匹配的待发布任务。相机移动时每帧可安全调用（不启动绘制）。
     */
    fun observe(req: StaticBaseRequest) {
        if (released || !policy.enabled) return
        val coarseDims = coarseDimsFor(req)
        val size = sizeFor(req, coarseDims)
        var changed = false
        synchronized(lock) {
            if (released || !policy.enabled) return
            if (size == null) {
                val hadImages = baseEntry != null || coarseEntry != null
                if (hadImages) {
                    baseEntry = null
                    coarseEntry = null
                    changed = true
                }
                intent = null
                scheduled = null
                if (active != null) bumpLocked()
            } else {
                val key = keyFor(req, size)
                val work = StaticBaseWork(req, key, size, req.coarseBounds, coarseDims)
                val oldBase = baseEntry
                if (oldBase != null && !oldBase.key.sameEnvironment(key)) {
                    baseEntry = null
                    changed = true
                }
                val oldCoarse = coarseEntry
                if (oldCoarse != null && !coarseEnvironmentMatches(oldCoarse, work)) {
                    coarseEntry = null
                    changed = true
                }
                val activeCurrentKey = if (active != null && activeToken == generation) active?.key else null
                var invalidate = false
                if (baseEntry?.key == key) {
                    // 直接命中当前底图：也必须失效还在构建/排队的其他目标。
                    if (scheduled != null) {
                        scheduled = null
                        invalidate = true
                    }
                    if (activeCurrentKey != null) invalidate = true
                    intent = null
                } else {
                    if (scheduled != null && scheduled?.key != key) {
                        scheduled = null
                        invalidate = true
                    }
                    if (activeCurrentKey != null && activeCurrentKey != key) invalidate = true
                    intent = work
                }
                if (invalidate) bumpLocked()
            }
        }
        if (changed) onChanged()
    }

    /**
     * 防抖结束后安排构建。会先调用 [observe] 记录意图；若当前底图已命中、同目标正在构建/已排队，
     * 则不做重复工作。
     */
    fun request(req: StaticBaseRequest) {
        if (released || !policy.enabled) return
        observe(req)
        var startJob: Job? = null
        synchronized(lock) {
            if (released || !policy.enabled) return
            val work = intent ?: return
            if (baseEntry?.key == work.key) return
            if (active != null && activeToken == generation && active?.key == work.key) return
            if (scheduled?.key == work.key) return
            scheduled = work
            if (workerJob?.isActive != true) {
                val job = scope.launch(start = CoroutineStart.LAZY) { workerLoop() }
                workerJob = job
                startJob = job
            }
        }
        startJob?.start()
    }

    /**
     * 手势期间的低频意图更新（节流由调用方控制）：
     *  - 只更新最新相机意图，不因相机平移/缩放变化取消正在构建的唯一后台任务（避免永远无法发布）；
     *  - 环境（数据/主题/尺寸/密度/边距）变化仍立即失效并清空不匹配底图；
     *  - 当前底图已完整覆盖新视口时无需新任务；否则在空闲时只排一个最新目标，由 worker 完成旧任务后
     *    立即接续最新目标，始终单实例单后台任务。
     */
    fun requestGesture(req: StaticBaseRequest) {
        if (released || !policy.enabled) return
        val coarseDims = coarseDimsFor(req)
        val size = sizeFor(req, coarseDims) ?: run { observe(req); return }
        val key = keyFor(req, size)
        val work = StaticBaseWork(req, key, size, req.coarseBounds, coarseDims, allowCover = true)
        var changed = false
        var startJob: Job? = null
        synchronized(lock) {
            if (released || !policy.enabled) return
            val oldBase = baseEntry
            if (oldBase != null && !oldBase.key.sameEnvironment(key)) {
                baseEntry = null
                changed = true
            }
            val oldCoarse = coarseEntry
            if (oldCoarse != null && !coarseEnvironmentMatches(oldCoarse, work)) {
                coarseEntry = null
                changed = true
            }
            val current = baseEntry
            val covered = current != null && current.key.sameEnvironment(key) &&
                staticBaseCovers(current.key, current.size.bitmapW, current.size.bitmapH,
                    req.cam, key.viewW, key.viewH, key)
            if (covered) {
                // 当前底图仍完整覆盖视口（含安全边）：无需重建，但若相机继续移出边界，下一次 requestGesture 会重新排程。
                intent = null
                scheduled = null
            } else {
                intent = work
                val activeSameEnvironment = active != null && activeToken == generation && active?.key?.sameEnvironment(key) == true
                if (active != null && !activeSameEnvironment) {
                    // 环境切换（主题/数据版本/尺寸/密度/边距）：旧任务不可复用，立即失效并排最新目标。
                    scheduled = work
                    bumpLocked()
                    if (workerJob?.isActive != true) {
                        val job = scope.launch(start = CoroutineStart.LAZY) { workerLoop() }
                        workerJob = job
                        startJob = job
                    }
                } else if (active == null) {
                    if (scheduled?.key != key && baseEntry?.key != key) scheduled = work
                    if (scheduled != null && workerJob?.isActive != true) {
                        val job = scope.launch(start = CoroutineStart.LAZY) { workerLoop() }
                        workerJob = job
                        startJob = job
                    }
                } else {
                    // 已有同环境任务在途：只保留最新意图，等它完成后由 worker 校验覆盖或接续最新目标。
                    if (scheduled != null && scheduled?.key != key) scheduled = null
                }
            }
        }
        if (changed) onChanged()
        startJob?.start()
    }

    /** 释放底图与任务（切模式、退出页面、低内存）。不主动 recycle 仍被 UI 引用的位图。 */
    fun trim() {
        var changed = false
        synchronized(lock) {
            if (released) return
            val hadImages = baseEntry != null || coarseEntry != null
            val hadWork = active != null || scheduled != null
            baseEntry = null
            coarseEntry = null
            intent = null
            scheduled = null
            if (hadWork) bumpLocked()
            changed = hadImages
        }
        driver.onGeometryReleased()
        if (changed) onChanged()
    }

    /** 页面退出：永久拒绝后续请求与晚到结果。 */
    fun release() {
        var changed = false
        var job: Job? = null
        synchronized(lock) {
            if (released) return
            released = true
            bumpLocked()
            val hadImages = baseEntry != null || coarseEntry != null
            baseEntry = null
            coarseEntry = null
            intent = null
            scheduled = null
            job = workerJob
            changed = hadImages
        }
        job?.cancel()
        driver.onGeometryReleased()
        if (changed) onChanged()
    }

    private suspend fun workerLoop() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val work: StaticBaseWork
                val token: Long
                synchronized(lock) {
                    if (released) return
                    val next = scheduled
                    if (next == null) return
                    scheduled = null
                    work = next
                    token = generation
                    active = work
                    activeToken = token
                }
                val cancelled = { released || generationSignal != token }
                try {
                    // 粗图：独立校验环境、代次与生命周期后再发布。
                    val existingCoarse = synchronized(lock) { if (cancelled()) null else coarseEntry }
                    val needCoarse = existingCoarse == null || !driver.coarseMatches(existingCoarse, work)
                    if (needCoarse) {
                        val dims = work.coarseDims
                        if (dims != null) {
                            val payload = driver.renderCoarse(work, cancelled)
                            if (payload != null && !cancelled()) {
                                var coarsePublished = false
                                synchronized(lock) {
                                    val candidate = StaticBaseCoarseEntry(
                                        payload, work.coarseBounds, work.request.dataVersion,
                                        work.request.palette, dims,
                                    )
                                    if (!released && generation == token && active === work &&
                                        intent?.key == work.key && coarseEnvironmentMatches(candidate, work)
                                    ) {
                                        coarseEntry = candidate
                                        coarsePublished = true
                                    }
                                }
                                if (coarsePublished) onChanged()
                            }
                        }
                    }
                    if (cancelled()) {
                        clearActive(work)
                        continue
                    }

                    val startedAt = clock()
                    val (oldBaseBytes, coarseBytes) = synchronized(lock) {
                        val old = baseEntry?.size?.bytes ?: 0L
                        val coarseBytesNow = coarseEntry?.let { it.dims[0].toLong() * it.dims[1] * 4L } ?: 0L
                        old to coarseBytesNow
                    }
                    onPerf(
                        "renderStart peakManagedBytes=${oldBaseBytes + work.size.bytes + coarseBytes} " +
                            "oldBaseBytes=$oldBaseBytes newBaseBytes=${work.size.bytes} coarseBytes=$coarseBytes",
                    )
                    val payload = driver.renderBase(work, cancelled)
                    val elapsed = clock() - startedAt
                    if (cancelled()) {
                        clearActive(work)
                        driver.onBaseCompleted(work, elapsed, false)
                        continue
                    }
                    var published = false
                    var publishMode = ""
                    var startFollowUp: Job? = null
                    synchronized(lock) {
                        val wanted = intent
                        val exact = wanted?.key == work.key
                        val covers = work.allowCover && wanted != null && payload != null &&
                            wanted.key.sameEnvironment(work.key) &&
                            staticBaseCovers(work.key, work.size.bitmapW, work.size.bitmapH,
                                wanted.request.cam, wanted.key.viewW, wanted.key.viewH, wanted.key)
                        // 手势连续缩放/快速平移时相机每帧都在变化：只要本次结果比当前显示底图更接近
                        // 最新相机（比例优先、其次中心），就发布为中间帧，避免在途任务全部因不满足
                        // 0.2% 严格比例匹配被丢弃、整段手势停留在旧底图上发糊。
                        val improves = work.allowCover && wanted != null && payload != null &&
                            wanted.key.sameEnvironment(work.key) &&
                            staticBaseImproves(work.key, baseEntry?.key, wanted.request.cam,
                                wanted.key.viewW, wanted.key.viewH, wanted.key)
                        if (payload != null && !released && generation == token && active === work &&
                            wanted != null && wanted.key.sameEnvironment(work.key) && (exact || covers || improves)
                        ) {
                            baseEntry = StaticBaseBaseEntry(payload, work.key, work.size)
                            // 精确命中/完整覆盖/更优中间帧都已完成本轮意图；下一次手势节流或停手去抖
                            // 会再请求新底图，绝不在这里立即自旋重绘。
                            intent = null
                            published = true
                            publishMode = when {
                                exact -> "exact"
                                covers -> "covers"
                                else -> "stale"
                            }
                        } else if (exact || (work.allowCover && payload == null)) {
                            // 渲染失败/未发布时丢弃当前意图，避免无相机变化时循环重试（下次相机变化/
                            // 停手去抖会再次请求）；未覆盖且成功但不够优的结果保留意图立即接续最新目标。
                            intent = null
                        }
                        if (active === work) {
                            active = null
                            activeToken = 0
                        }
                        // 手势期间旧任务未覆盖最新意图（或仍停在旧目标）：立即由同一 worker 接续最新目标。
                        val follow = intent
                        if (!released && follow != null && baseEntry?.key != follow.key &&
                            (scheduled == null || scheduled?.key != follow.key)
                        ) {
                            scheduled = follow
                            if (workerJob?.isActive != true) {
                                val job = scope.launch(start = CoroutineStart.LAZY) { workerLoop() }
                                workerJob = job
                                startFollowUp = job
                            }
                        }
                    }
                    startFollowUp?.start()
                    driver.onBaseCompleted(work, elapsed, published)
                    if (published) {
                        onPerf(
                            "baseMs=$elapsed view=${work.key.viewW}x${work.key.viewH} " +
                                "scale=${"%.3f".format(work.key.scale)} " +
                                "bitmap=${work.size.bitmapW}x${work.size.bitmapH} bytes=${work.size.bytes} mode=$publishMode",
                        )
                        onChanged()
                    } else if (payload == null) {
                        onPerf("baseFailed view=${work.key.viewW}x${work.key.viewH}")
                    }
                } catch (_: CancellationException) {
                    clearActive(work)
                    if (released) return
                } catch (e: Throwable) {
                    synchronized(lock) {
                        if (active === work) {
                            active = null
                            activeToken = 0
                        }
                        if (generation == token && intent?.key == work.key) intent = null
                    }
                    onPerf("error ${e.javaClass.simpleName}")
                }
            }
        } finally {
            synchronized(lock) {
                if (workerJob === myJob) workerJob = null
                // Worker 退出时只能清理自己仍持有的过期 active，避免误触新任务。
                if (active != null && (activeToken != generation || released)) {
                    active = null
                    activeToken = 0
                }
            }
        }
    }

    private fun clearActive(work: StaticBaseWork) {
        synchronized(lock) {
            if (active === work) {
                active = null
                activeToken = 0
            }
        }
    }
}
