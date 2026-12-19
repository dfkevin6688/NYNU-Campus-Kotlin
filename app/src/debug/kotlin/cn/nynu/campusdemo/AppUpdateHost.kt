package cn.nynu.campusdemo

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * 「我的 → 关于南师一览」的更新检查入口。
 * 复用既有校园服务传输：检查 /v1/kotlin/update 元数据、下载并校验签名后拉起系统安装器，
 * 不新增服务端接口，不在本进程内安装 APK。
 */
internal class AppUpdateHost(activity: CampusActivity) {
    private val main = Handler(Looper.getMainLooper())
    private val network = CampusNetwork(activity, CampusNetwork.Reply { id, data, error ->
        main.post { deliver(id, data, error) }
    })
    private var checkId = ""
    private var installId = ""

    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var available by mutableStateOf(false)
        private set
    var targetVersion by mutableStateOf("")
        private set

    private fun nextId(): String = (System.currentTimeMillis() % 1_000_000_000_000L).toString()

    fun check() {
        if (!network.configured()) {
            message = "当前构建未配置更新服务"
            return
        }
        if (busy) return
        busy = true
        available = false
        targetVersion = ""
        message = "正在检查更新…"
        checkId = nextId()
        network.request(checkId, "update", "{}")
    }

    fun install() {
        if (!network.configured() || busy || !available) {
            message = "请先检查可用更新"
            return
        }
        busy = true
        message = "正在下载更新…"
        installId = nextId()
        network.install(installId)
    }

    private fun deliver(id: String, data: JSONObject?, error: String?) {
        if (id == checkId) {
            checkId = ""
            busy = false
            if (!error.isNullOrEmpty()) {
                message = if (error == "upgrade_required") "当前版本过低，请重新安装最新版" else "检查失败：$error"
                return
            }
            if (data?.optBoolean("available") == true) {
                available = true
                targetVersion = data.optString("versionName")
                message = "发现新版本 $targetVersion${if (data.optBoolean("required")) "（建议更新）" else ""}"
            } else {
                message = "当前已是最新版本"
            }
        } else if (id == installId) {
            installId = ""
            busy = false
            message = if (error.isNullOrEmpty()) "已打开系统安装程序，请确认安装" else "安装失败：$error"
        }
    }

    fun close() = network.close()
}
