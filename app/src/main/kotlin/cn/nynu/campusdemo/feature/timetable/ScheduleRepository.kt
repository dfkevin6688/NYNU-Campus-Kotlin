package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.validOwner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.ScheduleStore
import cn.nynu.campusdemo.Session
import cn.nynu.campusdemo.core.model.keepKnownLessonDetails
import cn.nynu.campusdemo.feature.academic.parsePlan
import cn.nynu.campusdemo.feature.academic.StudyPlan

internal enum class LoginState { Restoring, SignedOut, SignedIn, ReadFailure, Expired }
internal enum class CampusRecovery { None, RetryLogout, RetryRestore }
internal data class CampusState(
    val login: LoginState = LoginState.Restoring,
    val session: Session = Session(),
    val schedule: Schedule? = null,
    val weekly: Boolean = false,
    val progress: String = "",
    val message: String = "",
    val page: AcademicPage? = null,
    /** 显式恢复动作，不依赖文案/语言/异常文本推断。 */
    val recovery: CampusRecovery = CampusRecovery.None
) {
    val busy get() = progress.isNotEmpty() || login == LoginState.Restoring
    val recoveryAction: CampusRecovery
        get() = if (login == LoginState.ReadFailure && !busy) recovery else CampusRecovery.None
    val recoveryButtonLabel: String
        get() = when (recoveryAction) {
            CampusRecovery.RetryLogout -> "重试退出"
            CampusRecovery.RetryRestore -> "重新读取"
            CampusRecovery.None -> ""
        }
}

/** 类型化恢复分派：调用方只执行这里选出的动作，不使用任何文案判断。 */
internal fun dispatchCampusRecovery(state: CampusState, logout: () -> Unit, restore: () -> Unit) {
    when (state.recoveryAction) {
        CampusRecovery.RetryLogout -> logout()
        CampusRecovery.RetryRestore -> restore()
        CampusRecovery.None -> Unit
    }
}

internal data class SyncReply(
    val owner: String, val name: String, val data: JSONObject?, val auth: Boolean, val issue: String
)

internal class ScheduleRepository(
    private val store: ScheduleStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Instant = Instant::now,
) {
    // A missing or unreadable optional plan must never make the offline timetable unavailable.
    private suspend fun attachPlan(schedule: Schedule): Schedule {
        return try {
            val cache = store.planCache(schedule.owner) ?: return schedule
            if (cache.owner != schedule.owner || cache.topic != Academic.Plan.kind) return schedule
            schedule.withStudyPlan(parsePlan(JSONObject(cache.payload)), cache.synced)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { schedule }
    }

    suspend fun restore(): CampusState = restore(includePlan = true)

    /** First-frame restore: skips the optional study-plan parse; [withCachedPlan] attaches it later. */
    suspend fun restoreFast(): CampusState = restore(includePlan = false)

    private suspend fun restore(includePlan: Boolean): CampusState = withContext(io) {
        val session = try { store.restore() } catch (e: Exception) {
            if (e is CancellationException) throw e
            return@withContext CampusState(LoginState.ReadFailure, message = "无法读取校园账号，请重试。", recovery = CampusRecovery.RetryRestore)
        }
        val weekly = try { store.isWeekly() } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
        if (session.owner.isEmpty()) return@withContext CampusState(LoginState.SignedOut, weekly = weekly)
        val state = CampusState(if (session.expired) LoginState.Expired else LoginState.SignedIn, session, weekly = weekly)
        try {
            state.copy(schedule = store.cached(session.owner)?.let { if (includePlan) attachPlan(it) else it })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            state.copy(login = LoginState.ReadFailure, message = "课表缓存读取失败，可重试或重新同步。", recovery = CampusRecovery.RetryRestore)
        }
    }

    /** Parse/attach the cached study plan off the first-frame path. */
    suspend fun withCachedPlan(schedule: Schedule): Schedule =
        withContext(computation) { attachPlan(schedule) }

    suspend fun finish(previous: CampusState, requested: String, reply: SyncReply): CampusState =
        withContext(io) {
            val owner = requested.lowercase()
            val old = previous.session
            val base = previous.copy(progress = "", message = reply.issue)
            if (!validOwner(owner) || (old.owner.isNotEmpty() && old.owner != owner) ||
                (reply.owner.isNotEmpty() && !reply.owner.equals(owner, true)))
                return@withContext base.copy(message = "教务账号不一致，已拒绝本次更新。")

            val session = when {
                reply.owner.isNotBlank() -> Session(owner = owner, expired = reply.auth,
                    name = reply.name.trim().takeIf { it.isNotBlank() && it.length <= 60 } ?: old.name)
                reply.auth && owner == old.owner -> old.copy(expired = true)
                else -> return@withContext base.copy(message = reply.issue.ifBlank { "无法核对教务账号，请重试。" })
            }
            var assessmentFailed = reply.data?.has("assessmentError") == true
            val fresh = if (reply.data == null || reply.auth || reply.owner.isEmpty()) null else try {
                val nativeAssessment = if (reply.data.has("assessmentSource") || assessmentFailed) {
                    if (assessmentFailed) emptyMap() else try {
                        matchNativeTimetableAssessment(reply.data)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        assessmentFailed = true
                        emptyMap()
                    }
                } else null
                ScheduleDecoder.decode(reply.data, owner, clock(), nativeAssessment)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            // A failed study-plan query must not delete known classifications on the same term.
            val resolved = if (fresh != null && assessmentFailed)
                keepKnownLessonDetails(fresh, previous.schedule) else fresh
            val committed = resolved?.let { attachPlan(it) }
            try {
                store.commit(session, committed)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return@withContext base.copy(message = "本机保存失败，请检查剩余空间后重试。")
            }
            base.copy(
                login = if (session.expired) LoginState.Expired else LoginState.SignedIn,
                session = session,
                schedule = committed ?: previous.schedule?.takeIf { it.owner == owner },
                message = when {
                    fresh != null && reply.data?.optBoolean("remembered", true) == false ->
                        "课表已更新，密码未能保存。"
                    fresh != null && assessmentFailed -> "课表已更新，考核方式暂未刷新。"
                    fresh != null -> ""
                    reply.issue.isNotEmpty() -> reply.issue
                    else -> "课表校验失败，未更新本机数据。"
                }
            )
        }

    suspend fun weekly(value: Boolean) = store.setWeekly(value)
    suspend fun logout() = store.logout()
}

/** Host adapter: never feed reference-cohort courses into this schedule. */
internal fun Schedule.withStudyPlan(plan: StudyPlan, planSynced: Long) = withPlanCourses(plan.courses, planSynced)
