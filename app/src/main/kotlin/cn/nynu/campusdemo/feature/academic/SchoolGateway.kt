package cn.nynu.campusdemo.feature.academic

import android.app.Activity
import android.os.SystemClock
import androidx.core.content.edit
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONObject
import cn.nynu.campusdemo.host.WebViewSyncBase
import cn.nynu.campusdemo.AccountSync
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.feature.trajectory.TrajectoryReader
import cn.nynu.campusdemo.services

/** Boundary for the host's school request lifecycle. */
internal interface SchoolSyncGateway {
    fun close()
    fun sync(
        owner: String,
        secret: String,
        remember: Boolean,
        kind: String = "account",
        query: String = "",
        stage: (String) -> Unit,
        done: (SyncReply) -> Unit,
    )
}

// One adapter per Activity. Service readers own their hidden WebView, not the Compose tree.
internal class SchoolGateway(private val activity: Activity, private val root: FrameLayout) : SchoolSyncGateway {
    private var running: WebViewSyncBase<*>? = null
    val isSyncing: Boolean get() = running != null

    override fun close() {
        val current = running
        running = null
        current?.close()
    }

    override fun sync(
        owner: String,
        secret: String,
        remember: Boolean,
        kind: String,
        query: String,
        stage: (String) -> Unit,
        done: (SyncReply) -> Unit,
    ) {
        check(running == null)
        val timing = SchoolTiming(kind, SystemClock.elapsedRealtime())
        start(owner, secret, remember, kind, timing, query, { label ->
            stage(label)
        }) { result ->
            if (result.owner.equals(owner, true) && result.data != null && !result.auth) {
                val prefs = activity.services()
                val records = timing.finish(prefs.getString("schoolTimings", "").orEmpty(),
                    SystemClock.elapsedRealtime(), System.currentTimeMillis())
                prefs.edit { putString("schoolTimings", records) }
            }
            done(result)
        }
    }

    private fun start(owner: String, secret: String, remember: Boolean, kind: String,
                      timing: SchoolTiming,
                      query: String, stage: (String) -> Unit, done: (SyncReply) -> Unit) {
        val vault = LearningVault(activity.applicationContext, "school")
        if (kind == "trajectory") {
            try {
                lateinit var trace: TrajectoryReader
                trace = TrajectoryReader(activity, root, vault, owner) { raw, error ->
                    if (running === trace) {
                        running = null
                        val data = raw?.takeIf { it.length <= 120_000 }?.let { JSONObject().put("rows", it) }
                        val issue = when {
                            data != null -> ""
                            error.orEmpty().contains("不一致") -> "门户账号不一致，已停止读取。"
                            error.orEmpty().contains("登录") || error.orEmpty().contains("认证") ->
                                "请在我的页面重新登录后再试。"
                            else -> "门户未返回有效轨迹，请稍后再试。"
                        }
                        done(SyncReply(owner, "", data, false, issue))
                    }
                }
                running = trace
                trace.start()
            } catch (_: Exception) {
                close()
                done(SyncReply("", "", null, false, "暂时无法读取门户轨迹。"))
            }
            return
        }
        val credentialRevision = vault.revision()
        var lastStageCode = ""
        val events = object : AccountSync.Host {
            lateinit var request: AccountSync
            private var confirmed = ""
            private var name = ""
            private var transport: SchoolTransportFailure? = null
            override fun schoolTransportIssue(host: String?, httpStatus: Int, timeout: Boolean) {
                if (request === running) transport = SchoolTransportFailure(host, httpStatus, timeout)
            }
            override fun schoolVault() = vault
            override fun clearSchoolPassword() = request === running && vault.forgetPasswordAt(credentialRevision)
            override fun syncStage(stage: String) {
                val value = stage
                if (request !== running) return
                if (value == lastStageCode) return
                lastStageCode = value
                timing.step(value, SystemClock.elapsedRealtime())
                stage(when (value) {
                    "open" -> "正在打开教务系统"
                    "read" -> if (kind == "account") "已核对身份，正在读取课表" else "已核对身份，正在读取教务数据"
                    "verify" -> "正在核对学号"
                    else -> "正在验证校园账号"
                })
            }
            override fun syncAuthenticated(identity: JSONObject?) {
                        if (identity == null) return
                if (request !== running) return
                confirmed = identity.optString("schoolAccount")
                name = identity.optString("schoolName")
            }
            override fun syncRendererGone(sender: AccountSync, kind: String, message: String) {
                if (sender === running) syncComplete(null, message, false)
            }
            override fun syncComplete(data: JSONObject?, issue: String?, auth: Boolean) {
                if (running !== request) return
                running = null
                val safeMessage = schoolSyncMessage(data != null, issue, auth, transport)
                done(SyncReply(confirmed, name, data, auth, safeMessage))
            }
        }
        try {
            WebView.setWebContentsDebuggingEnabled(false)
            events.request = if (kind == "account") AccountSync.timetable(activity, root, events, owner, secret, remember)
                else AccountSync.academic(activity, root, events, owner, kind, query)
            running = events.request
            events.request.start()
        } catch (_: Exception) {
            close()
            done(SyncReply("", "", null, false, "暂时无法启动教务同步。"))
        }
    }
}


