package cn.nynu.campusdemo.feature.map

import org.json.JSONObject

/** 模拟/真实 HTTP 响应（只包含本状态机用到的字段）。 */
internal data class HdHttpResponse(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val etag: String? = null,
    val contentRangeStart: Long? = null,
    val contentRangeTotal: Long? = null,
)

/** G14 契约错误体 `{ "error": "..." }` 中的错误码（仅读取小体积元数据响应体）。 */
internal fun hdErrorCode(resp: HdHttpResponse): String = runCatching {
    val code = JSONObject(resp.body.toString(Charsets.UTF_8)).optString("error", "").trim()
    code.takeIf { it.length in 1..64 } ?: ""
}.getOrDefault("")

/** 426 upgrade_required 响应体中的最低 versionCode；缺失/非法返回 null。 */
internal fun hdErrorMinVersion(resp: HdHttpResponse): Int? = runCatching {
    JSONObject(resp.body.toString(Charsets.UTF_8)).optInt("minVersionCode", -1).takeIf { it >= 0 }
}.getOrNull()

internal interface HdDownloadTransport {
    /** GET latest.json；无权限/无基础包时调用方不应调用。 */
    fun fetchLatest(ifNoneMatch: String?): HdHttpResponse
    /** GET 分片；offset 为已下载字节数，totalBytes 为清单声明的整包大小，ifRange 仅在强 ETag 时传入。 */
    fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse
}

internal interface HdDownloadSink {
    fun availableBytes(): Long
    fun tempLength(): Long
    fun writeTemp(offset: Long, data: ByteArray, append: Boolean)
    fun truncateTemp()
    fun tempSha256(): String
    /** 复用现有 validateHdPackZip：通过返回 null，否则返回原因。 */
    fun validateTemp(): String?
    /** 复用现有 atomic import：成功才替换旧包；失败必须保留旧包。 */
    fun installTemp(meta: HdPackMetadata, lease: MapResourceLease? = null): HdImportResult
    fun discardTemp()
    fun removeInstalled(): Boolean
}

/** 跨进程重启保留的未完成下载绑定：仅在同一 version + sha256 + 强 ETag 时允许 Range 续传。 */
internal data class HdBinding(val version: String, val sha256: String, val etag: String)

internal interface HdBindingStore {
    fun load(): HdBinding?
    fun save(binding: HdBinding?)
}
