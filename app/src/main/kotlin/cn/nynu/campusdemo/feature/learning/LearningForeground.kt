package cn.nynu.campusdemo.feature.learning

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.CampusActivity
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.CampusViewModel
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.core.model.campusDay

private object AppLearningWindow : DefaultLifecycleObserver {
    val gate = LearningWindow()
    init { ProcessLifecycleOwner.get().lifecycle.addObserver(this) }
    override fun onStop(owner: LifecycleOwner) { gate.background() }
}

// Only the two official readers are mounted; never create the old app WebView here.
private class OfficialLearningReader(
    val activity: CampusActivity, val root: FrameLayout, scope: String, val expired: () -> Unit
) : LearningReader {
    private val vault = LearningVault(activity.applicationContext)
    private val links = NativeLearningLinks.handle(activity.applicationContext, scope)

    override suspend fun assignments(scope: String): JSONObject? {
        var reader: AccountSync? = null
        return try {
            suspendCancellableCoroutine { next ->
                val host = object : AccountSync.Host {
                    override fun learningVault() = vault
                    override fun learningWorkUrls() = links
                    override fun schoolVault(): LearningVault = error("Not a school sync")
                    override fun clearSchoolPassword() = false
                    override fun syncStage(stage: String) = Unit
                    override fun syncStep(detail: String) = Unit
                    override fun syncAuthenticated(identity: JSONObject?) = Unit
                    override fun showLearningVerification(visible: Boolean) {
                        if (visible && next.isActive) {
                            expired()
                            next.resume(null)
                        }
                    }
                    override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                        if (next.isActive) next.resume(null)
                    }
                    override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                        if (!next.isActive) return
                        if (auth) expired()
                        next.resume(data.takeUnless { auth || !issue.isNullOrBlank() })
                    }
                }
                reader = AccountSync.learning(activity, root, host, scope)
                reader!!.start()
            }
        } finally { reader?.close() }
    }
}

internal class LearningForeground(
    private val activity: CampusActivity, private val root: FrameLayout, private val vm: CampusViewModel
) {
    private val prefs = activity.services()
    private var job: Job? = null

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    vm.state.collect { state ->
                        if (eligible(state)) checkNow() else job?.cancel()
                    }
                } finally { job?.cancel() }
            }
        }
    }

    private fun online(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.let { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } == true
    }

    private fun eligible(state: CampusState) = state.login == LoginState.SignedIn && !state.busy &&
        validOwner(state.session.owner) && state.schedule?.owner == state.session.owner &&
        state.schedule.weekAt(campusDay()) != null

    fun checkNow() {
        if (job?.isActive == true || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        job = activity.lifecycleScope.launch {
            try {
                delay(350) // let the cached screen render and explicit service launches win
                val state = vm.state.value
                if (!eligible(state)) return@launch
                val schedule = state.schedule ?: return@launch
                val term = schedule.termStart.toString()
                val scope = prefs.getString("scope", null) ?: return@launch
                val raw = prefs.getString(LEARNING_CACHE, null) ?: return@launch
                val identity = prefs.getString(LEARNING_IDENTITY_LEASE, null)
                if (learningLoginPending(identity)) return@launch
                val principal = prefs.getString(LEARNING_PRINCIPAL, null)
                var lease = LearningCacheLease(scope, NativeExit.gate.revision, raw, identity)
                val cache = withContext(Dispatchers.Default) { JSONObject(raw) }
                if (!learningCachePrincipalMatches(cache, principal)) return@launch
                fun current(): Boolean {
                    val live = vm.state.value
                    return isActive && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        live.schedule === schedule && eligible(live) &&
                        prefs.getString("scope", null) == scope && prefs.getString("auto", "") == "true" &&
                        prefs.getString(LEARNING_CACHE, null) == lease.raw &&
                        prefs.getString(LEARNING_IDENTITY_LEASE, null) == lease.identity &&
                        prefs.getString(LEARNING_PRINCIPAL, null) == principal &&
                        NativeExit.gate.revision == lease.revision && !NativeExit.blocked(activity)
                }
                if (cache.optString("scope") != scope || !current()) return@launch
                val plan = learningPlan(cache, term, System.currentTimeMillis(), true, online(), state.busy)
                    ?: return@launch
                suspend fun save(value: JSONObject) {
                    if (!current()) return
                    val stateJson = withContext(Dispatchers.Default) {
                        value.toString()
                    }
                    // A manual login or logout could have superseded this result during serialization.
                    if (!current()) return
                    if (activity.publishLearningCache(lease, "scope", stateJson, null))
                        lease = lease.copy(raw = stateJson)
                }
                appLearningReads.optional {
                    if (!current() || !AppLearningWindow.gate.claim(scope, term)) return@optional
                    var authRequired = false
                    val reader = OfficialLearningReader(activity, root, scope) { authRequired = true }
                    runLearningRefresh(cache, schedule.termStart, schedule.rows.map { it.name }.distinct(), plan,
                        reader, System::currentTimeMillis, ::current) { value, _ -> save(value) }
                    if (authRequired && current()) save(cache.put("authRequired", true))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Optional refresh: do not replace the last confirmed data on reader or parsing errors.
            }
        }
    }
}
