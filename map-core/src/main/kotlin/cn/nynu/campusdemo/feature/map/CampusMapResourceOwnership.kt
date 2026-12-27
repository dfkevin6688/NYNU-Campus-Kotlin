package cn.nynu.campusdemo.feature.map

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 同一地图资源目录的写者归属与串行提交边界。
 *
 * 每个下载/安装宿主持有一份 [MapResourceLease]；新宿主接管、销毁、切号或删除时使旧租约失效。
 * 网络请求在锁外执行，本地临时文件写入、校验、安装及最终指针切换都在持有租约的串行区内完成，
 * 避免旧任务的迟到回包覆盖新任务已提交的数据。
 */
class MapResourceLease internal constructor(
    internal val coordinator: MapResourceCoordinator,
    internal val generation: Long,
) {
    fun isActive(): Boolean = coordinator.isActive(this)

    /** 已持有目录锁时，仅将最终原子切换与租约变更互斥。禁止在此做内容校验。 */
    fun publishIfActive(publish: () -> Unit): Boolean = coordinator.publishIfActive(this, publish)

    /** 仅在租约仍有效时持有目录锁执行 [block]；已失效时返回 null 且不执行。 */
    fun <T> runIfActive(block: () -> T): T? = coordinator.runIfActive(this, block)
}

class MapResourceCoordinator internal constructor() {
    private val lock = ReentrantLock()
    private val publication = Any()
    @Volatile private var generation = 0L

    fun acquire(): MapResourceLease = synchronized(publication) {
        generation += 1
        MapResourceLease(this, generation)
    }

    /** 仅当 [lease] 仍是当前租约时使其失效；较早的旧租约不会误伤接管后的新宿主。 */
    fun revoke(lease: MapResourceLease?) {
        if (lease == null) return
        synchronized(publication) {
            if (isActive(lease)) generation += 1
        }
    }

    internal fun isActive(lease: MapResourceLease): Boolean =
        lease.coordinator === this && lease.generation == generation

    internal fun publishIfActive(lease: MapResourceLease, publish: () -> Unit): Boolean {
        check(lock.isHeldByCurrentThread)
        return synchronized(publication) {
            if (!isActive(lease)) return@synchronized false
            publish()
            true
        }
    }

    internal fun <T> runIfActive(lease: MapResourceLease, block: () -> T): T? = lock.withLock {
        if (isActive(lease)) block() else null
    }

    /** 在目录锁内执行本地提交；即使没有有效租约也用于删除后的最终确认。 */
    fun <T> locked(block: () -> T): T = lock.withLock(block)

    companion object {
        private val coordinators = ConcurrentHashMap<String, MapResourceCoordinator>()

        fun forDirectory(dir: File): MapResourceCoordinator {
            val key = try {
                dir.canonicalPath
            } catch (_: Exception) {
                dir.absolutePath
            }
            return coordinators.computeIfAbsent(key) { MapResourceCoordinator() }
        }
    }
}
