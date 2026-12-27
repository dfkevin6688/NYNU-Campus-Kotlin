package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 授权/设备登记的生命周期接缝；生产由 [HdAuthTokenProvider] 适配，测试可阻塞登记返回。 */
internal interface HdHostAuth {
    fun ensureRegistered(force: Boolean): Boolean
    fun invalidate()
    fun reauthorize()
}

/**
 * 高清管理页的宿主级后台执行器：独占一个后台线程，串行执行清单检查、分片推进与账号/版本/销毁操作。
 * 分片状态与校验安装仍由 [HdDownloadController] 负责；本类只负责工作线程所有权、单一 pumpJob、
 * pumpToken、yield 让步、401 自动登记与 dispose 清理顺序，不依赖 Android/Compose。
 */
internal class HdHostDownloadRunner(
    val controller: HdDownloadController,
    private val auth: HdHostAuth,
    private val gate: MapResourceCoordinator? = null,
    private val onPublish: () -> Unit,
) {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NynuHdDownload").apply { isDaemon = true }
    }
    private val workerScope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())
    private var pumpJob: Job? = null
    private val pumpToken = AtomicInteger(0)
    @Volatile private var disposed = false
    private val leaseLock = Any()
    @Volatile private var lease: MapResourceLease? = gate?.acquire()
    @Volatile var login: HdLocalLogin = HdLocalLogin.Unknown
        private set
    @Volatile private var boundOwner: String? = null
    @Volatile private var accountInitialized = false

    val isDisposed: Boolean get() = disposed

    /** 提交串行后台任务（初始化、刷新、本地导入收尾等）。 */
    fun launch(block: () -> Unit): Job = workerScope.launch { block() }

    internal fun activeLease(): MapResourceLease? = synchronized(leaseLock) { lease }

    /** 新的下载/删除/版本变化会话接管资源目录，旧租约立即失效。 */
    private fun renewLease(): MapResourceLease? {
        val coordinator = gate ?: return null
        val next = coordinator.acquire()
        synchronized(leaseLock) { lease = next }
        return next
    }

    /** 同步本地账号；退出或切号会在当前分片结束后停止旧 pump 并清理临时分片与授权。 */
    fun syncAccount(effective: HdLocalLogin, effectiveOwner: String?) {
        if (disposed) return
        val previous = login
        val resetAccount = accountInitialized &&
            (effectiveOwner != boundOwner || (effective != HdLocalLogin.SignedIn && previous == HdLocalLogin.SignedIn))
        val resetLease = if (resetAccount) {
            pumpToken.incrementAndGet()
            renewLease()
        } else null
        workerScope.launch {
            if (disposed) return@launch
            val operationLease = resetLease ?: activeLease()
            controller.bindLease(operationLease)
            if (accountInitialized && (effectiveOwner != boundOwner || effective != HdLocalLogin.SignedIn && previous == HdLocalLogin.SignedIn)) {
                stopPump()
                controller.cancel(operationLease)
                controller.onAccountChanged(operationLease)
                auth.invalidate()
            }
            if (effective == HdLocalLogin.SignedIn) {
                auth.reauthorize()
                controller.onAuthRefreshed()
            }
            login = effective
            boundOwner = effectiveOwner
            accountInitialized = true
            publish()
        }
    }

    /** 清单检查返回 401 时，独立完成设备登记后重试一次（不依赖用户先进入咪咪模块）。 */
    fun checkForUpdateWithRegistration() {
        controller.checkForUpdate()
        if (controller.state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED && auth.ensureRegistered(force = true)) {
            controller.onAuthRefreshed()
            controller.checkForUpdate(forceRefresh = true)
        }
    }

    /** 同一时刻只允许一个 pump 循环；分片推进期间每个分片后 yield 让出队列处理暂停/切号/版本变化。 */
    fun launchPump(first: () -> HdDownloadState) {
        if (pumpJob?.isActive == true) return
        val operationLease = activeLease()
        pumpJob = workerScope.launch {
            controller.bindLease(operationLease)
            drive(operationLease, first)
        }
    }

    /** 暂停：同步递增 token，再在同一后台线程把下载中状态置为暂停。 */
    fun pause() {
        pumpToken.incrementAndGet()
        workerScope.launch {
            if (controller.state.phase == HdDownloadPhase.DOWNLOADING) controller.pause()
            publish()
        }
    }

    /** 删除已安装高清包：先停 pump，再交给状态机删除并保留基础地图。 */
    fun deleteInstalled() {
        if (disposed) return
        pumpToken.incrementAndGet()
        val deleteLease = renewLease()
        workerScope.launch {
            if (disposed) return@launch
            stopPump()
            controller.bindLease(deleteLease)
            controller.removeInstalled(deleteLease)
            publish()
        }
    }

    /** 基础版本变化：同步递增 token，后台停 pump 并重置旧版本临时分片/可用清单。 */
    fun onBaseVersionChanged(newVersion: String) {
        if (disposed) return
        pumpToken.incrementAndGet()
        val versionLease = renewLease()
        workerScope.launch {
            if (disposed) return@launch
            stopPump()
            controller.bindLease(versionLease)
            controller.onBaseVersionChanged(newVersion, versionLease)
            publish()
        }
    }

    /** 驱动下载状态机；分片请求 401 时自动完成设备登记并从原偏移续传一次。 */
    private suspend fun drive(operationLease: MapResourceLease?, first: () -> HdDownloadState) {
        val token = pumpToken.get()
        controller.bindLease(operationLease)
        var state = try {
            first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            controller.failLocalIo()
        }
        var authRetried = false
        publish()
        while (!disposed && currentCoroutineContext().isActive && pumpToken.get() == token) {
            if (state.phase == HdDownloadPhase.DOWNLOADING) {
                state = try {
                    controller.pump()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    controller.failLocalIo()
                }
                publish()
                yield()
                continue
            }
            if (!authRetried && state.phase == HdDownloadPhase.FAILED && state.denied == HdDeniedReason.DEVICE_TOKEN_REQUIRED &&
                auth.ensureRegistered(force = true) && pumpToken.get() == token) {
                authRetried = true
                controller.onAuthRefreshed()
                controller.bindLease(operationLease)
                state = controller.retry()
                publish()
                continue
            }
            break
        }
    }

    private fun stopPump() {
        pumpToken.incrementAndGet()
        pumpJob?.cancel()
        pumpJob = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopPump()
        val oldLease = synchronized(leaseLock) {
            val current = lease
            lease = null
            current
        }
        gate?.revoke(oldLease)
        if (controller.state.phase == HdDownloadPhase.DOWNLOADING) {
            runCatching { controller.pause() }
        }
        worker.shutdownNow()
        workerScope.cancel()
    }

    private fun publish() {
        if (!disposed) onPublish()
    }

    /** 等待当前 pump 与串行后台队列排空（确定性测试用，不参与生产调用路径）。 */
    internal fun awaitIdle(timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) return false
            if (worker.isShutdown) return worker.awaitTermination(remaining, TimeUnit.NANOSECONDS)
            val job = pumpJob
            if (job != null && job.isActive) {
                val done = CountDownLatch(1)
                job.invokeOnCompletion { done.countDown() }
                if (!done.await(remaining, TimeUnit.NANOSECONDS)) return false
                continue
            }
            val drained = CountDownLatch(1)
            try {
                worker.execute { drained.countDown() }
            } catch (_: RejectedExecutionException) {
                val left = deadline - System.nanoTime()
                return left > 0L && worker.awaitTermination(left, TimeUnit.NANOSECONDS)
            }
            if (!drained.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) return false
            val after = pumpJob
            if (after == null || !after.isActive) return true
        }
    }
}
