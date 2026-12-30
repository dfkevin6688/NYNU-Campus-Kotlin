package cn.nynu.campusdemo.feature.cats

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.function.Supplier
import cn.nynu.campusdemo.LegacyCatCache

/** The local compatibility cover cache. Source admission and HTTP are exclusively caller-owned. */
internal class HostLegacyCatFiles @JvmOverloads constructor(
    private val directory: Supplier<File>,
    private val makeWorker: Supplier<ExecutorService> = Supplier { Executors.newFixedThreadPool(3) },
) {
    private val monitor = Any()
    private var worker: ExecutorService? = null
    @Volatile private var closed = false

    fun interface BodySink {
        @Throws(IOException::class)
        fun accept(body: InputStream)
    }

    fun interface Download {
        @Throws(IOException::class)
        fun read(approvedSource: String, consume: BodySink)
    }

    fun cachedPath(key: String, origin: String): String = try {
        val name = LegacyCatCache.fileName(key)
        if (File(directory.get(), name).isUsableCover()) origin + name else ""
    } catch (_: Exception) {
        ""
    }

    @Throws(IOException::class)
    fun openCached(name: String): InputStream? {
        if (!CACHE_NAME.matches(name)) return null
        val file = File(directory.get(), name)
        return if (file.isUsableCover()) file.inputStream() else null
    }

    fun prefetch(approvedSources: List<String>, download: Download) {
        if (approvedSources.isEmpty()) return
        val batch = approvedSources.toList()
        synchronized(monitor) {
            if (closed) return
            val pool = worker ?: makeWorker.get().also { worker = it }
            pool.execute {
                for (source in batch) {
                    if (closed || Thread.currentThread().isInterrupted) return@execute
                    try {
                        val target = File(directory.get(), LegacyCatCache.fileName(source))
                        if (!target.isUsableCover()) {
                            download.read(source, BodySink { body -> publishBody(target, body) })
                        }
                    } catch (_: Exception) {
                        // Individual failures were already best-effort; continue with another cover.
                    }
                }
            }
        }
    }

    /** The Activity's existing close order invokes this before shutting down the returned worker. */
    fun workerForShutdown(): ExecutorService? = synchronized(monitor) {
        closed = true
        worker
    }

    @Throws(IOException::class)
    private fun publishBody(target: File, body: InputStream) {
        if (closed || Thread.currentThread().isInterrupted || target.isUsableCover()) return
        val parent = target.parentFile ?: return
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return
        val temp = File.createTempFile(".cat-", ".part", parent)
        try {
            temp.outputStream().use { LegacyCatCache.copyBody(body, it) }
            synchronized(monitor) {
                if (!closed && !Thread.currentThread().isInterrupted && temp.length() > 0 && !target.isUsableCover()) {
                    // A same-directory rename never exposes the unfinished temporary stream.
                    temp.renameTo(target)
                }
            }
        } finally {
            temp.delete()
        }
    }

    private fun File.isUsableCover(): Boolean = isFile && length() > 0

    private companion object {
        val CACHE_NAME = Regex("[0-9a-f]{64}\\.webp")
    }
}
