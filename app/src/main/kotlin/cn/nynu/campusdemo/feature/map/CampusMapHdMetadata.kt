package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.util.Locale

internal enum class HdDistribution { LOCAL, RESTRICTED, PUBLIC }

internal data class HdPackMetadata(
    val version: String,
    val baseVersion: String,
    val minAppVersionCode: Int,
    val file: String,
    val bytes: Long,
    val sha256: String,
    val minZoom: Int,
    val maxZoom: Int,
    val tileCount: Int,
    val builtAt: String,
    val publishedAt: String,
    val downloadUrl: String,
    val distribution: HdDistribution,
)

internal sealed interface HdMetaResult {
    data class Valid(val meta: HdPackMetadata) : HdMetaResult
    /** 缺少分发许可/未知分发方式：关闭下载（保留已安装版本）。 */
    data class Disabled(val reason: String) : HdMetaResult
    data class Invalid(val reason: String) : HdMetaResult
}

internal object HdMetadataParser {
    /** 允许基础包复用同一元数据解析约定（仅校验路径前缀不同）。 */
    const val HD_PATH_PREFIX = "/v1/campus-map/oblique-hd"
    private val shaRegex = Regex("^[0-9a-fA-F]{64}$")
    private val fileRegex = Regex("^[A-Za-z0-9._-]{1,96}$")
    private val versionRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val downloadPathRegex = Regex("^/v1/campus-map/[a-z][a-z-]{1,31}/[A-Za-z0-9._-]{1,64}/[A-Za-z0-9._-]{1,96}$")

    fun parse(text: String, expectedPathPrefix: String = HD_PATH_PREFIX): HdMetaResult {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return HdMetaResult.Invalid("不是有效 JSON")
        if (root.optInt("schema", 0) != 1) return HdMetaResult.Invalid("schema 不受支持")
        if (root.optString("kind") != "nynu-45deg-hd-pack") return HdMetaResult.Invalid("kind 不受支持")
        fun str(name: String): String? = root.optString(name).trim().takeIf { it.isNotEmpty() }
        val distributionRaw = str("distribution")
            ?: return HdMetaResult.Disabled("高清扩展包未声明分发方式，已关闭下载")
        val distribution = when (distributionRaw.lowercase(Locale.US)) {
            "local" -> HdDistribution.LOCAL
            "restricted" -> HdDistribution.RESTRICTED
            "public" -> HdDistribution.PUBLIC
            else -> return HdMetaResult.Disabled("高清扩展包分发方式不受支持，已关闭下载")
        }
        val version = str("version") ?: return HdMetaResult.Invalid("缺少 version")
        if (!versionRegex.matches(version)) return HdMetaResult.Invalid("version 不安全")
        val baseVersion = str("baseVersion") ?: return HdMetaResult.Invalid("缺少 baseVersion")
        if (!versionRegex.matches(baseVersion)) return HdMetaResult.Invalid("baseVersion 不安全")
        val file = str("file") ?: return HdMetaResult.Invalid("缺少 file")
        if (!fileRegex.matches(file)) return HdMetaResult.Invalid("file 不安全")
        val sha = str("sha256") ?: return HdMetaResult.Invalid("缺少 sha256")
        if (!shaRegex.matches(sha)) return HdMetaResult.Invalid("sha256 格式错误")
        val bytes = root.optLong("bytes", -1L)
        if (bytes <= 0L || bytes > MAX_HD_PACK_BYTES) return HdMetaResult.Invalid("bytes 超出范围")
        val minApp = root.optInt("minAppVersionCode", -1)
        if (minApp < 0) return HdMetaResult.Invalid("minAppVersionCode 无效")
        val minZoom = root.optInt("minZoom", -1)
        val maxZoom = root.optInt("maxZoom", -1)
        if (minZoom !in 1..24 || maxZoom !in 1..24 || maxZoom < minZoom) return HdMetaResult.Invalid("缩放层级无效")
        val tileCount = root.optInt("tileCount", -1)
        if (tileCount <= 0) return HdMetaResult.Invalid("tileCount 无效")
        val builtAt = str("builtAt") ?: return HdMetaResult.Invalid("缺少 builtAt")
        val publishedAt = str("publishedAt") ?: return HdMetaResult.Invalid("缺少 publishedAt")
        val downloadUrl = str("downloadUrl") ?: return HdMetaResult.Invalid("缺少 downloadUrl")
        // 只允许自有服务的同源受控相对路径；绝不跟随响应里给出的任意主机或跨域地址。
        if (!downloadPathRegex.matches(downloadUrl) || downloadUrl != "$expectedPathPrefix/$version/$file") {
            return HdMetaResult.Invalid("downloadUrl 必须是同源受控路径")
        }
        return HdMetaResult.Valid(
            HdPackMetadata(
                version, baseVersion, minApp, file, bytes, sha.lowercase(Locale.US),
                minZoom, maxZoom, tileCount, builtAt, publishedAt, downloadUrl, distribution,
            ),
        )
    }
}
