package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetPayload

import androidx.core.content.edit

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.academic.AcademicDataSource
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.timetable.CampusRecovery
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.home.Desktop
import cn.nynu.campusdemo.common.ExitWrites
import cn.nynu.campusdemo.feature.home.HomePreferences
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.academic.RoomFilter
import cn.nynu.campusdemo.feature.timetable.ScheduleRepository
import cn.nynu.campusdemo.feature.academic.SchoolGateway
import cn.nynu.campusdemo.feature.academic.SchoolSyncGateway
import cn.nynu.campusdemo.host.AppDependencies
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.common.clearNativeIdentity
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.feature.learning.refreshAssessmentRules
import cn.nynu.campusdemo.core.model.termKey
import cn.nynu.campusdemo.feature.academic.academicPage
import cn.nynu.campusdemo.feature.academic.roomQuery
import cn.nynu.campusdemo.feature.timetable.withStudyPlan
import cn.nynu.campusdemo.feature.timetable.dispatchCampusRecovery

internal class CampusViewModel(
    app: Application,
    private val repository: ScheduleRepository,
    private val academics: AcademicDataSource,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
    private val persistAccountHistory: suspend (active: String, remove: String) -> List<String> =
        { active, remove -> EncryptedAccountHistory.update(app, active, remove) },
) : AndroidViewModel(app) {
    companion object {
        /** Explicit factory: keeps reflection-based AndroidViewModel construction out of the host. */
        fun factory(deps: AppDependencies): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CampusViewModel(
                    deps.application,
                    deps.scheduleRepository,
                    deps.academicDataSource,
                    deps.ioDispatcher,
                    deps.computationDispatcher,
                )
            }
        }
    }
    private val mutable = MutableStateFlow(CampusState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    /** Page-local generation: opening/leaving an academic page must not cancel account restore. */
    private var pageGeneration = 0L
    private var pageLoad: Job? = null
    private var reading = false
    private val pendingWrites = ExitWrites()

    private fun launchWrite(block: suspend CoroutineScope.() -> Unit) {
        pendingWrites.track(viewModelScope.launch(start = CoroutineStart.LAZY, block = block)).start()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val widgets = io.limitedParallelism(1)
    private fun publishWidget(state: CampusState) {
        if (state.login == LoginState.ReadFailure || state.login == LoginState.Restoring) return
        val revision = NativeExit.gate.revision
        viewModelScope.launch(widgets) {
            runCatching {
                val app = getApplication<Application>()
                NativeExit.gate.write({ app.identityPrefs().getBoolean("pendingLogout", false) }) {
                    if (revision != NativeExit.gate.revision) false else {
                        CampusWidget.save(app, widgetPayload(state.schedule))
                        true
                    }
                }
            }
        }
    }

    var loginHint by mutableStateOf("")
        private set
    var accounts by mutableStateOf(emptyList<String>())
        private set

    private suspend fun updateHistory(owner: String, remove: String = ""): Boolean = try {
        accounts = persistAccountHistory(owner, remove)
        true
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) {
        mutable.update { it.copy(message = "账号历史未能安全保存，请稍后重试。") }
        false
    }

    fun selectAccount(gateway: SchoolGateway, target: String, remove: Boolean = false) {
        val current = mutable.value
        if (current.busy || target.isNotEmpty() && target !in accounts) return
        if (remove) {
            viewModelScope.launch {
                if (!updateHistory(current.session.owner, target)) return@launch
                if (loginHint == target) loginHint = ""
                if (mutable.value.session.owner.equals(target, true)) logout(gateway)
            }
        } else if (current.session.owner.isEmpty()) loginHint = target
        else logout(gateway, target)
    }

    init { restore() }

    fun restore() {
        pageLoad?.cancel()
        val id = ++generation
        mutable.value = CampusState()
        viewModelScope.launch {
            if (withContext(io) { NativeExit.blocked(getApplication<Application>()) }) {
                if (id == generation) mutable.value = CampusState(LoginState.ReadFailure,
                    message = "退出未完成，请重试清理本机登录信息。", recovery = CampusRecovery.RetryLogout)
                return@launch
            }
            val restored = repository.restoreFast()
            if (id != generation) return@launch
            // Same DataStore read as weekly settings; keeps one source of truth (no mirror prefs)
            // while still giving the first Home composition the saved scene and card layout.
            val home = try { HomePreferences(getApplication()).load() } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (id != generation) return@launch
            if (home != null) homeDesktop = home
            // Publish session + schedule immediately so the home composes; vault status, account
            // history, the study-plan parse and the widget snapshot are not needed for the first
            // frame and run afterwards.
            mutable.value = restored
            if (restored.login == LoginState.ReadFailure) return@launch
            restored.schedule?.let { base ->
                launch {
                    val attached = try { repository.withCachedPlan(base) } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { null }
                    if (attached != null && attached !== base && id == generation) {
                        mutable.update { current ->
                            if (current.session.owner == restored.session.owner && current.schedule === base)
                                current.copy(schedule = attached)
                            else current
                        }
                    }
                }
            }
            val status = if (restored.session.owner.isEmpty()) null else readStatus()
            if (id != generation) return@launch
            schoolStatus = status
            if (!updateHistory(restored.session.owner) && id == generation) {
                mutable.update { it.copy(message = "账号历史未能安全读取，请稍后重试。") }
            }
            if (id == generation) publishWidget(restored)
        }
    }

    var schoolStatus by mutableStateOf<Int?>(null)
        private set

    /** Saved home scene/layout loaded during startup restore before the shell first composes. */
    var homeDesktop by mutableStateOf<Desktop?>(null)
        private set

    private suspend fun readStatus() = withContext(io) {
        LearningVault(getApplication<Application>(), "school").status()
    }

    fun setSchoolRemember(enable: Boolean) {
        val old = mutable.value
        if (old.busy || !validOwner(old.session.owner)) return
        val id = ++generation
        mutable.value = old.copy(progress = "正在更新本机登录设置", message = "")
        viewModelScope.launch {
            val ok = withContext(io) {
                val vault = LearningVault(getApplication<Application>(), "school")
                if (enable) vault.enableRemember() else vault.forget()
            }
            val status = readStatus()
            if (id == generation) {
                schoolStatus = status
                mutable.value = old.copy(message = if (ok) "" else "登录设置更新失败，请重试。")
            }
        }
    }

    fun sync(gateway: SchoolSyncGateway, owner: String, secret: String, remember: Boolean, sessionOnly: Boolean = false) {
        val old = mutable.value
        if (old.busy || NativeExit.blocked(getApplication<Application>()) || !validOwner(owner) ||
            (old.session.owner.isNotEmpty() && !owner.equals(old.session.owner, true))) return
        val id = ++generation
        reading = true
        mutable.value = old.copy(progress = "正在连接学校", message = "")
        gateway.sync(owner, secret, remember, if (sessionOnly) "school-cookie" else "account", stage = { stage ->
            if (id == generation) mutable.update { it.copy(progress = stage) }
        }) finished@{ result ->
            if (id != generation) return@finished
            reading = false
            mutable.update { it.copy(progress = if (sessionOnly) "正在核对学校会话" else "正在保存课表") }
            launchWrite {
                val reply = if (!sessionOnly || result.data == null) result else {
                    val ok = result.data.optBoolean("session") && result.owner.equals(owner, true) &&
                        result.data.optString("schoolAccount").equals(owner, true)
                    if (ok) result.copy(data = null, issue = "学校会话已更新。")
                    else SyncReply("", "", null, false, "学校会话核对失败。")
                }
                val next = repository.finish(old, owner, reply)
                val status = readStatus()
                if (id == generation) {
                    schoolStatus = status
                    if (!sessionOnly && next.schedule != null && next.schedule !== old.schedule) {
                        viewModelScope.launch { refreshAssessmentRules(getApplication(), termKey(next.schedule.termStart)) }
                    }
                    if (next.session.owner.isNotEmpty()) {
                        loginHint = ""
                        val saved = updateHistory(next.session.owner)
                        if (id != generation) return@launchWrite
                        if (!saved) {
                            mutable.update { next.copy(weekly = it.weekly, message = "账号历史未能安全保存，请稍后重试。") }
                            publishWidget(next)
                            return@launchWrite
                        }
                    }
                    mutable.update { next.copy(weekly = it.weekly) }
                    publishWidget(next)
                }
            }
        }
    }

    fun open(topic: Academic) {
        val state = mutable.value
        if (state.busy || !validOwner(state.session.owner)) return
        loadPage(state, academicPage(topic, state.schedule))
    }

    private fun loadPage(state: CampusState, page: AcademicPage) {
        val pageId = ++pageGeneration
        val accountId = generation
        pageLoad?.cancel()
        mutable.value = state.copy(page = page, progress = "正在读取本地记录")
        pageLoad = viewModelScope.launch {
            val cached = try { academics.load(state.session.owner, page) }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                page.copy(issue = if (page.topic == Academic.Rooms) "内置教室目录读取失败。" else "本地记录读取失败，请重新同步。")
            }
            if (pageId == pageGeneration && accountId == generation) {
                mutable.update { it.copy(page = cached, progress = "") }
            }
        }
    }

    fun leave(gateway: SchoolGateway) {
        if (mutable.value.page == null) return
        val closeRead = reading
        reading = false
        pageGeneration++
        pageLoad?.cancel()
        mutable.update { it.copy(page = null, progress = "") }
        if (closeRead) gateway.close()
    }

    fun changeRoom(filter: RoomFilter) {
        val state = mutable.value
        val page = state.page ?: return
        if (state.busy || page.topic != Academic.Rooms) return
        if (filter.term != page.filter.term) {
            if (page.terms.none { it.first == filter.term }) return
            loadPage(state, AcademicPage(Academic.Rooms, terms = page.terms, filter = RoomFilter(filter.term)))
        } else mutable.value = state.copy(page = page.copy(filter = filter, answer = null, issue = ""))
    }

    fun refresh(gateway: SchoolGateway, search: Boolean = false) {
        val state = mutable.value
        if (state.busy) return
        val page = state.page?.copy(issue = "", answer = null) ?: return
        if (search != (page.topic == Academic.Rooms)) return
        val owner = state.session.owner
        val query = try {
            if (search) roomQuery(page.filter, requireNotNull(page.catalog), page.catalogTerm).toString() else ""
        } catch (_: Exception) {
            mutable.value = state.copy(page = page.copy(issue = "请核对校区、楼栋、教室和时间范围。"))
            return
        }
        val pageId = ++pageGeneration
        val accountId = generation
        reading = true
        mutable.value = state.copy(page = page, progress = if (page.topic == Academic.Trace) "正在读取学校门户" else "正在连接教务系统")
        gateway.sync(owner, "", false, page.topic.kind, query, { progress ->
            if (pageId == pageGeneration && accountId == generation) mutable.update { it.copy(progress = progress) }
        }) finished@{ reply ->
            if (pageId != pageGeneration || accountId != generation) return@finished
            reading = false
            launchWrite {
                val next = if (reply.data == null) page.copy(issue = reply.issue) else try {
                    academics.accept(owner, page, reply, search)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    page.copy(issue = "无法核验或保存返回数据，请稍后重试。")
                }
                if (pageId != pageGeneration || accountId != generation) return@launchWrite
                val base = mutable.value.schedule
                val updated = if (next.plan != null && next.issue.isEmpty() && base != null) {
                    withContext(computation) { base.withStudyPlan(next.plan, next.synced) }
                        .takeUnless { it === base }
                } else null
                if (pageId == pageGeneration && accountId == generation) {
                    mutable.update { it.copy(progress = "", page = next, schedule = updated ?: it.schedule) }
                }
            }
        }
    }

    fun interrupted() {
        if (!reading) return
        generation++
        reading = false
        mutable.update { it.copy(progress = "", message = "同步已中断，可再次尝试。",
            page = it.page?.copy(issue = "同步已中断，可再次尝试。")) }
    }

    fun setWeekly(weekly: Boolean) {
        mutable.update { it.copy(weekly = weekly) }
        viewModelScope.launch {
            try { repository.weekly(weekly) } catch (_: java.io.IOException) {
                mutable.update { it.copy(message = "本次视图偏好未保存。") }
            }
        }
    }

    /** 两个 UI 共用的显式恢复入口：只按状态里的类型化原因分派，不解析提示文案。 */
    fun retryRecovery(gateway: SchoolGateway) {
        dispatchCampusRecovery(mutable.value, { logout(gateway) }, { restore() })
    }

    fun logout(gateway: SchoolSyncGateway, nextLogin: String = "") {
        val ticket = NativeExit.gate.begin() ?: return
        pageLoad?.cancel()
        val writes = pendingWrites.snapshot()
        reading = false
        val id = ++generation
        mutable.value = CampusState(progress = "正在退出校园账号")
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var cleared = false
            try {
                gateway.close()
                val app = getApplication<Application>()
                clearNativeIdentity(app, writes, repository::logout) {
                    withContext(widgets) { CampusWidget.clear(app) }
                }
                cleared = true
                schoolStatus = null
                loginHint = nextLogin
                val signedOut = repository.restore()
                if (id == generation) mutable.value = signedOut
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                mutable.value = CampusState(LoginState.ReadFailure, message = "退出未完成，请重试清理本机登录信息。", recovery = CampusRecovery.RetryLogout)
            } finally {
                NativeExit.gate.finish(ticket, cleared)
            }
        }
    }
}
