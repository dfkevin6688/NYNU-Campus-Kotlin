package cn.nynu.campusdemo.common

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import cn.nynu.campusdemo.CampusWidget
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.cats.MimiUploadQueue
import cn.nynu.campusdemo.feature.learning.NativeLearningLinks
import cn.nynu.campusdemo.services

internal fun Context.identityPrefs() = getSharedPreferences("native_accounts", 0)

internal object NativeExit {
    val gate = ExitFence()
    fun blocked(context: Context) = gate.blocked { context.identityPrefs().getBoolean("pendingLogout", false) }
}

/** Process gate closes before the durable marker is written, and only reopens after cleanup. */
internal class ExitFence {
    class Ticket
    private var active: Ticket? = null
    private var frozen = false
    @Volatile var revision = 0L
        private set

    @Synchronized fun begin(): Ticket? {
        if (active != null) return null
        revision++
        frozen = true
        return Ticket().also { active = it }
    }

    @Synchronized fun finish(ticket: Ticket, success: Boolean) {
        if (active !== ticket) return
        active = null
        frozen = !success
    }

    @Synchronized fun blocked(pending: () -> Boolean): Boolean = frozen || pending()

    // Called only for the local launcher view. No asynchronous publication can continue after this decision.
    @Synchronized fun <T> publishWidgetView(pending: () -> Boolean, render: (Boolean) -> T): T =
        render(!frozen && runCatching { !pending() }.getOrDefault(false))

    @Synchronized fun write(pending: () -> Boolean, action: () -> Boolean): Boolean =
        if (frozen || pending()) false else action()

    @Synchronized fun <T> use(scope: Long, pending: () -> Boolean, fallback: T, action: () -> T): T =
        if (revision != scope || frozen || pending()) fallback else action()
}

/** A closed screen can still have a DB commit in progress. Track all, not just the newest. */
internal class ExitWrites {
    private val outstanding = ConcurrentHashMap.newKeySet<Job>()

    fun track(job: Job): Job {
        outstanding.add(job)
        job.invokeOnCompletion { outstanding.remove(job) }
        return job
    }

    fun snapshot(): List<Job> = buildList { outstanding.forEach { add(it) } }
}

/** Keep the journal on disk if any step fails or is cancelled; restoring an old identity is unsafe. */
internal suspend fun clearIdentity(
    writes: List<Job>,
    mark: suspend (Boolean) -> Boolean,
    clearRoom: suspend () -> Unit,
    clearWidgets: suspend () -> Unit,
    clearLocal: suspend () -> Boolean,
    clearCookies: suspend () -> Unit,
    revokeViews: suspend () -> Boolean = { true }
) {
    for (job in writes) job.cancel()
    check(mark(true))
    val viewsSubmitted = revokeViews()
    for (job in writes) job.cancelAndJoin()
    clearRoom()
    clearWidgets()
    val cleared = clearLocal()
    clearCookies()
    check(cleared)
    check(viewsSubmitted) { "Launcher did not accept the redacted views" }
    check(mark(false))
}

internal suspend fun clearNativeIdentity(
    app: Application, writes: List<Job>, clearRoom: suspend () -> Unit,
    clearWidgets: suspend () -> Unit
) {
    clearIdentity(writes, mark = { pending ->
        withContext(Dispatchers.IO) {
            val stored = app.identityPrefs().edit().run {
                if (pending) putBoolean("pendingLogout", true) else remove("pendingLogout")
                commit()
            }
            stored
        }
    }, clearRoom = clearRoom, clearWidgets = clearWidgets,
        clearLocal = { withContext(Dispatchers.IO) { clearLocal(app) } },
        clearCookies = { clearCookies() },
        revokeViews = { CampusWidget.revokeSensitiveViews(app) })
}

private fun clearLocal(app: Application): Boolean {
    NativeLearningLinks.clear()
    val vaults = listOf("school", "learning", "ilife", "ujing").map { LearningVault(app, it).forgetForExit() }
    val services = app.services()
    val retained = listOf("stats", "appearance", "launch", "scale", "scheduleStyle")
        .mapNotNull { key -> services.getString(key, null)?.let { key to it } }
    val edit = services.edit().clear()
    for ((key, value) in retained) edit.putString(key, value)
    val cleared = edit.commit()
    val laundryCleared = cn.nynu.campusdemo.feature.laundry.clearLaundrySessionPrefs(app)
    val uploadCleared = try {
        MimiUploadQueue.clearAll(app).ok
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
    return vaults.all { it } && cleared && laundryCleared && uploadCleared
}

private val cookieRemoval = CallbackCleanup()

/** Call from the main thread. A retry must await an old pending platform clear, not race it. */
internal class CallbackCleanup {
    private var pending: CompletableDeferred<Unit>? = null

    suspend fun await(start: (() -> Unit) -> Unit) {
        val worker = pending ?: CompletableDeferred<Unit>().also { result ->
            pending = result
            try {
                start { result.complete(Unit) }
            } catch (error: Exception) {
                result.completeExceptionally(error)
            }
        }
        try {
            worker.await()
        } finally {
            if (worker.isCompleted && pending === worker) pending = null
        }
    }
}

private suspend fun clearCookies() = withTimeout(10_000) {
    // Full native sign-out already removes all cookies. false means none existed, not failure.
    val manager = CookieManager.getInstance()
    cookieRemoval.await { complete ->
        manager.removeAllCookies { complete() }
    }
    manager.flush()
}
