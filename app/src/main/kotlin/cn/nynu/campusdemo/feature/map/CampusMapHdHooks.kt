package cn.nynu.campusdemo.feature.map

import android.content.Context

/**
 * 生产接口：仅为本地 Debug 验证预留的可选注入点。
 * 正式版与 Perf 包只包含本文件中的空实现，不包含任何模拟身份、模拟下载或测试凭据读取逻辑；
 * 调试源码集通过清单中的 ContentProvider 在启动时注入实现（见 app/src/debug）。
 */
internal interface HdTestHooks {
    /** 新版图层面板保留高清实景入口（正式版可见）；是否开放下载由服务端 503 hd_download_disabled 等实际响应判定。 */
    fun onlineHdDownloadEntryEnabled(): Boolean = true
    /** 正式版使用本机设备绑定 token（Authorization: Bearer bind-...）；仅 Debug 夹具可覆盖测试令牌。 */
    fun bearerToken(app: Context): String? = null
    fun loginOverride(app: Context): HdLocalLogin? = null
    fun fixtureTransport(app: Context, baseVersion: String): HdDownloadTransport? = null
}

internal object HdProductionTestHooks : HdTestHooks

internal object HdHooks {
    @Volatile
    var test: HdTestHooks = HdProductionTestHooks
}
