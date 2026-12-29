package cn.nynu.campusdemo.feature.cats

import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * 一次性旁听：既有已批准的 `catDelete` 管理员动作（整图删除 / 从当前相册移除）。
 *
 * 只观察原请求与回包，不发送、不授权、不改旧账本/持久层、不建第二份图库、不做权限判断。
 * 真实调用形状（`app/src/main/assets/cats-viewer.js` 的 `deleteViewerPhoto(detach)`）：
 *  - operation = "catDelete"；
 *  - body = `{token, photo_id}`（整图删除）或 `{token, photo_id, cat_id}`（从当前相册移除）；
 *    `photo_id` 是查看器**当前滑到的那张照片**（`view.items[view.index]`），不是最初打开的照片；
 *    detach 由 body 是否带 `cat_id` 推断，且 `cat_id` 必须等于当前打开的档案；
 *  - 成功：原 promise 解析后 `detach ? reply?.removed : reply?.deleted` 为 truthy；随后 JS 还要求
 *    `state.cacheGeneration` 未变。原代码判 truthy，不假定严格布尔；本类按 JS 真值语义判定，
 *    不擅自收紧成 boolean 合同。
 *
 * 宿主接线契约（由 lead 统一接，本文件不碰宿主）：
 *  1. `MainActivity.serviceRequest`：在原有分派链里，对 `catDelete` 且当前 `mainBridge == this && source == screen`
 *     时，调用新增的受保护钩子 `observeMimiAdminActionReply(source, operation, body)`（形如
 *     `observeMimiViewerLikeReply`），非空则走已有 `CampusNetwork.request(id, operation, body, observer)`
 *     （不新增请求、不改传输/授权/投递）。异常要与 like 旁听一样吞掉，不能影响原分派。
 *  2. `ServiceActivity`：覆盖该钩子，`catCachePage?.takeIf { it.source === source }?.witnessExistingAdminAction(operation, body)`。
 *  3. 内层 `CatCachePage` 持有一个 `MimiAdminActionObservation<WebView>`；在 UI 线程派发时用**已确认的现有状态**组装
 *     `Target`：`catAlbum`（档案 + 照片 + visit）、`mimiOldViewer.current(source, catalogueRevision, album.id)`（viewer）、
 *     `catalogueRevision`、`observedGalleryGeneration()`；调用 `prepare(operation, body, target)`，返回 null 就不观察。
 *     返回的 `BiConsumer` 在传输 worker 线程只做 `request.receive(data, error)`；非空则 `runOnUiThread` 重新组装
 *     同一 `Target`（仍须 `web && !verifying && ownsMimiFullReadPage()`，重新读取 album/visit/viewer/代次）并
 *     `confirm(confirmed, current)`。查看器关闭/整页清除/换档案时调用 `retire()`。
 *  4. `confirm` 返回 true 只代表“一次已批准动作被真实确认”，事件字段见 [Confirmed]；本地效果（减项/刷新/缓存/提示）
 *     仍由现有 JS 路径持有，后续切换单一 owner 时才由宿主消费该事件。
 *
 * 保留旧路径的阻点（不作推断、不编造关联）：
 *  - `catAdmin`（`{token, action:"update", cat_id, note}`，介绍保存）在详情页 sheet 弹窗发起；弹窗期间旧页快照只有
 *    `{list:false}` 且无 `viewerPaging`，宿主会清掉原生档案，没有当次已确认的 album/visit/viewer/代次；同一 operation
 *    还混着改状态/新建/封面等动作，无法只靠 operation/输入绑定。保留 JS 成功路径。
 *  - `catNote` 是普通用户提交公审（`{token, cat_id, cat_name, text}`），不是管理员直发成功，也没有同一归属。
 *  - 上传、原图、封面、关联编辑、公审、申诉、排行等管理与媒体动作，以及没有 `photo_id`/档案/照片/代次可核的回包，一律不观察。
 *  - 旧查看器自行续页后才出现、原生快照从未观察的照片，或 `catDelete` 不在旧查看器（非 `web`/无 viewer 关联）时发出，
 *    都拿不到已确认目标，保持原路径。
 */
internal class MimiAdminActionObservation<Source : Any> {
    enum class Kind { DELETE_PHOTO, DETACH_FROM_ALBUM }

    /**
     * 宿主在派发时提供的已确认目标；只能来自现有已批准入口与已确认的 native 状态，不能由 JS 字符串拼出。
     * 目标照片不在这里：它来自原请求 body 的 `photo_id`，并须唯一存在于 [album] 的快照里。
     */
    data class Target<Source : Any>(
        val source: Source,
        val revision: Long,
        val generation: Long,
        val album: PublicAlbum,
        val viewer: MimiOldViewerPaging.Visit,
    )

    /** 仅含公开结果字段；不含请求体里的 token/凭据，也不持有可写账本。 */
    data class Confirmed<Source : Any> internal constructor(
        val serial: Long,
        val kind: Kind,
        val source: Source,
        val revision: Long,
        val generation: Long,
        val album: String,
        val visit: String,
        val viewer: String,
        val photoId: String,
        internal val origin: Request<Source>,
    )

    /** 单次请求的观察票：一次传输回包即消耗；重复、失败、空回包、告警回包都不产出确认。 */
    class Request<Source : Any> internal constructor(
        val serial: Long,
        val kind: Kind,
        val photoId: String,
        internal val source: Source,
        internal val revision: Long,
        internal val generation: Long,
        internal val album: PublicAlbum,
        internal val viewer: MimiOldViewerPaging.Visit,
        internal val thumbnail: String,
        internal val derivative: String,
    ) {
        private val consumed = AtomicBoolean(false)
        internal var issued: Confirmed<Source>? = null

        fun receive(data: JSONObject?, error: String): Confirmed<Source>? {
            if (!consumed.compareAndSet(false, true)) return null
            if (error.isNotEmpty() || data == null) return null
            val success = when (kind) {
                Kind.DELETE_PHOTO -> truthy(data.opt("deleted"))
                Kind.DETACH_FROM_ALBUM -> truthy(data.opt("removed"))
            }
            if (!success) return null
            return Confirmed(serial, kind, source, revision, generation,
                album.id, viewer.visit, viewer.viewer, photoId, this).also { issued = it }
        }
    }

    private var serial = 0L
    private var lastConfirmed = 0L
    private var pending: Request<Source>? = null

    /**
     * 派发时登记一次观察。仅当操作是 `catDelete`、body 形状与长度合法、目标完整且照片在已确认档案快照里
     * 唯一存在、detach 的 `cat_id` 就是当前档案时才返回观察票；否则返回 null（不观察，走原路径）。
     * 新票会取代尚未确认的旧票：更早的在途回包不能确认。
     */
    @Synchronized
    fun prepare(operation: String, body: String, target: Target<Source>?): Request<Source>? {
        if (target == null || !validTarget(target)) return null
        if (operation != OPERATION || body.length !in 1..MAX_BODY) return null
        val payload = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val photoId = (payload.opt("photo_id") as? String)?.takeIf(::validPublicAlbumId) ?: return null
        val album = target.album
        val row = album.photos.singleOrNull { it.id == photoId } ?: return null
        val kind = if (payload.has("cat_id")) {
            val cat = payload.opt("cat_id") as? String ?: return null
            if (cat != album.id) return null
            Kind.DETACH_FROM_ALBUM
        } else Kind.DELETE_PHOTO
        val next = Request(++serial, kind, photoId, target.source, target.revision, target.generation,
            album, target.viewer, row.thumbnail, row.browse)
        pending = next
        return next
    }

    /**
     * UI 线程回包复核：只有最新一张票、尚未确认过，且宿主重新读取的当前目标与派发时完全一致
     * （source 同一实例、revision、缓存代次、档案 id/visit、viewer、目标照片缩略图/大图未替换）才成立。
     * 切档、换 visit、清缓存、换 viewer、退出、照片被替换/移除、迟到旧票、重复回包都返回 false。
     */
    @Synchronized
    fun confirm(confirmed: Confirmed<Source>, current: Target<Source>?): Boolean {
        val request = pending ?: return false
        if (confirmed.origin !== request || request.issued !== confirmed) return false
        if (confirmed.serial != request.serial || request.serial <= lastConfirmed) return false
        if (confirmed.kind != request.kind || confirmed.source !== request.source ||
            confirmed.revision != request.revision || confirmed.generation != request.generation ||
            confirmed.album != request.album.id || confirmed.visit != request.viewer.visit ||
            confirmed.viewer != request.viewer.viewer || confirmed.photoId != request.photoId) return false
        if (current == null || !sameTarget(request, current)) return false
        val row = current.album.photos.singleOrNull { it.id == request.photoId } ?: return false
        if (row.thumbnail != request.thumbnail || row.browse != request.derivative) return false
        lastConfirmed = request.serial
        pending = null
        return true
    }

    /** 旧查看器关闭、整页清除或换档案时丢弃当前票；之后旧回包不能确认。 */
    @Synchronized
    fun retire() {
        pending = null
    }

    private fun sameTarget(request: Request<Source>, current: Target<Source>): Boolean {
        if (request.source !== current.source || request.revision != current.revision ||
            request.generation != current.generation) return false
        if (request.album.id != current.album.id || request.album.visit != current.album.visit ||
            request.viewer != current.viewer) return false
        return validTarget(current)
    }

    private fun validTarget(target: Target<Source>): Boolean {
        val album = target.album
        val viewer = target.viewer
        if (!validPublicAlbumId(album.id) || !validPublicAlbumVisit(viewer.viewer)) return false
        val visit = album.visit ?: return false
        if (!validPublicAlbumVisit(visit) || viewer.album != album.id || viewer.visit != visit) return false
        if (album.photos.size > MAX_PHOTOS) return false
        val ids = HashSet<String>(album.photos.size)
        for (row in album.photos) {
            if (!validPublicAlbumId(row.id) || !ids.add(row.id)) return false
        }
        return true
    }

    companion object {
        const val OPERATION = "catDelete"
        private const val MAX_BODY = 4096
        private const val MAX_PHOTOS = 4096

        // JS truthiness of the original `detach ? reply?.removed : reply?.deleted` check.
        private fun truthy(value: Any?): Boolean {
            if (value === null || value === JSONObject.NULL) return false
            return when (value) {
                is Boolean -> value
                is Number -> {
                    val number = value.toDouble()
                    number != 0.0 && !number.isNaN()
                }
                is String -> value.isNotEmpty()
                else -> true
            }
        }
    }
}
