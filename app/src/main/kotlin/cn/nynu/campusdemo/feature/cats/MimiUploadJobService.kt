package cn.nynu.campusdemo

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.feature.cats.MimiUploadQueue
import cn.nynu.campusdemo.feature.cats.MimiUploadQueueGate
import cn.nynu.campusdemo.feature.cats.MimiUploadScheduler
import cn.nynu.campusdemo.feature.cats.MimiUploadV2Adapter
import cn.nynu.campusdemo.feature.cats.MimiUploadWorker
import cn.nynu.campusdemo.feature.cats.mimiUploadScopeKeys

internal class MimiUploadJobService : JobService() {
    private var serviceScope: CoroutineScope? = null
    private var workerMarker: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        serviceScope?.cancel()
        val owner = params.extras?.getString("owner").orEmpty()
        val scopeKey = params.extras?.getString("scope_key").orEmpty()
        val epoch = params.extras?.getString("epoch").orEmpty()
        // 本任务所属退出代次：退出清理后旧任务不能重建队列或重新提交系统调度。
        val gateToken = MimiUploadQueueGate.shared.currentToken()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serviceScope = scope
        val marker = Job()
        workerMarker = marker
        var probeRetryAt: Long? = null
        scope.launch {
            val app = applicationContext
            var queue: MimiUploadQueue? = null
            try {
                if (owner.isBlank() || scopeKey !in mimiUploadScopeKeys || epoch.isBlank()) return@launch
                if (!MimiUploadQueueGate.shared.isActive(gateToken)) return@launch
                if (!MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch)) return@launch
                if (MimiUploadV2Adapter.origin(app) == null) return@launch
                val activeQueue = MimiUploadQueue(app, owner, scopeKey, epoch, gateToken)
                queue = activeQueue
                probeRetryAt = MimiUploadWorker.runQueue(
                    queue = activeQueue,
                    identityCurrent = { MimiUploadWorker.identityCurrent(app, owner, scopeKey, epoch) },
                    origin = { MimiUploadV2Adapter.origin(app) },
                    probe = { MimiUploadV2Adapter.probeIdempotency(app) },
                    send = { item, bytes -> MimiUploadV2Adapter.send(app, item, bytes) },
                    schedule = { at ->
                        MimiUploadQueueGate.shared.active(gateToken, { false }) {
                            MimiUploadScheduler.schedule(app, owner, scopeKey, epoch, at)
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Transient failure leaves the persisted rows for the next job start to recover.
            } finally {
                withContext(NonCancellable) { runCatching { queue?.close() } }
                if (workerMarker === marker) {
                    workerMarker = null
                    serviceScope = null
                    runCatching { jobFinished(params, false) }
                    // Schedule after jobFinished so the retry target is a fresh job invocation.
                    probeRetryAt?.let { at ->
                        runCatching {
                            MimiUploadQueueGate.shared.active(gateToken, { false }) {
                                MimiUploadScheduler.schedule(app, owner, scopeKey, epoch, at)
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        serviceScope?.cancel()
        serviceScope = null
        workerMarker = null
        return true
    }
}
