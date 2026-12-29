package cn.nynu.campusdemo.core.network

import android.content.Context

/**
 * 统一的本应用自有服务客户端标识头（X-NYNU-Package / X-NYNU-Version / X-NYNU-Channel）。
 * 仅用于 nynuServiceOrigin 指向的自有服务；不得附加到学校域名请求，也不改变服务端版本门槛。
 */
object ClientHeaders {
    fun channel(packageName: String): String = when {
        packageName.endsWith(".dev.auditproof") -> "auditproof"
        packageName.endsWith(".dev") -> "dev"
        packageName.endsWith(".mimicandidate") -> "mimicandidate"
        packageName.endsWith(".nativepreview") -> "nativepreview"
        else -> "release"
    }

    @Suppress("DEPRECATION")
    fun versionCode(context: Context): Int =
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode

    private val IDENTITY_HEADERS = setOf("x-nynu-package", "x-nynu-version", "x-nynu-channel")

    /**
     * 标识头始终取运行时真值：extra 中任何大小写变体的同名键先按大小写不敏感过滤，再注入
     * 规范键，避免同一请求出现重复/伪造的 X-NYNU-* 头；其他头（含空值/可空值）原样保留。
     */
    fun headers(packageName: String, versionCode: Int, extra: Map<String, String?> = emptyMap()): Map<String, String?> {
        val out = LinkedHashMap<String, String?>(extra.size + 3)
        for ((key, value) in extra) {
            if (key.lowercase() in IDENTITY_HEADERS) continue
            out[key] = value
        }
        out["X-NYNU-Package"] = packageName
        out["X-NYNU-Version"] = versionCode.toString()
        out["X-NYNU-Channel"] = channel(packageName)
        return out
    }

    fun headers(context: Context, extra: Map<String, String?> = emptyMap()): Map<String, String?> =
        headers(context.packageName, versionCode(context), extra)
}
