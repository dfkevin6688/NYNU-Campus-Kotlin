package cn.nynu.campusdemo.feature.cats

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Pure panel route resolution shared by the session tap/feature dispatchers. */
internal sealed interface MimiTapAction {
    data class Follow(val action: String, val cat: MimiPanelCat) : MimiTapAction
    data class Open(val target: MimiNativePanelTarget) : MimiTapAction
    data class Upload(val cat: MimiPanelCat) : MimiTapAction
}

internal fun mimiTapAction(
    rendered: String,
    visit: String?,
    cat: () -> MimiPanelCat?,
): MimiTapAction? {
    val action = MimiActionTokens.resolve(rendered, visit) ?: return null
    val resolvedCat = cat()
    if (action.startsWith(MimiActionTokens.FOLLOW_PREFIX))
        return resolvedCat?.let { MimiTapAction.Follow(action, it) }
    return when (action) {
        "ranking" -> MimiTapAction.Open(MimiNativePanelTarget.Ranking)
        "review" -> MimiTapAction.Open(MimiNativePanelTarget.Review)
        "mine" -> MimiTapAction.Open(MimiNativePanelTarget.Submissions)
        "more" -> MimiTapAction.Open(MimiNativePanelTarget.More)
        "native-vote" -> resolvedCat?.let { MimiTapAction.Open(MimiNativePanelTarget.Vote(it)) }
        "native-upload" -> resolvedCat?.let { MimiTapAction.Upload(it) }
        "native-note" -> resolvedCat?.let { MimiTapAction.Open(MimiNativePanelTarget.Note(it)) }
        "native-appeal" -> resolvedCat?.let { MimiTapAction.Open(MimiNativePanelTarget.Appeal(it)) }
        "native-admin" -> resolvedCat?.let { MimiTapAction.Open(MimiNativePanelTarget.AdminMenu(it)) }
        else -> null
    }
}

internal fun mimiViewerFeatureTarget(
    feature: MimiViewerFeature,
    selection: PublicAlbumSelection,
    cat: MimiPanelCat,
    photo: PublicAlbumPhoto,
    isAdmin: Boolean,
    identities: JSONArray?,
): MimiNativePanelTarget? = when (feature) {
    MimiViewerFeature.Tag -> MimiNativePanelTarget.Tag(selection.photoId,
        (0 until (identities?.length() ?: 0)).mapNotNull {
            identities?.optJSONObject(it)?.optString("cat_id")
        }.toSet())
    MimiViewerFeature.Appeal -> MimiNativePanelTarget.Appeal(cat, selection.photoId)
    MimiViewerFeature.Admin -> if (isAdmin) MimiNativePanelTarget.AdminPhoto(
        selection.photoId, selection.album, photo.thumbnail.substringBefore('|'),
    ) else null
}

private fun MimiNativePanelTarget.inAdminTargets(): Boolean =
    this is MimiNativePanelTarget.AdminMenu || this is MimiNativePanelTarget.AdminCat ||
        this is MimiNativePanelTarget.AdminPhoto || this is MimiNativePanelTarget.AdminCover ||
        this is MimiNativePanelTarget.Upload && direct

internal fun mimiPanelTargetAllowed(
    target: MimiNativePanelTarget,
    isAdmin: Boolean,
    communityUploadAllowed: Boolean,
): Boolean = (isAdmin || !target.inAdminTargets()) &&
    (target !is MimiNativePanelTarget.Upload || communityUploadAllowed)

/**
 * Owns the active panel target/state and executes panel operations with the minimum session
 * callbacks: readiness/admin/upload gates, current panel ownership, registration, current album
 * photo ids for private covers, and the scoped request. The session still owns lifecycle and the
 * other session state commits.
 */
internal class MimiNativePanelActions(
    private val actionsReady: () -> Boolean,
    private val active: () -> Boolean,
    private val isAdmin: () -> Boolean,
    private val communityUploadAllowed: Boolean,
    private val registered: () -> Boolean,
    private val currentPhotoIds: () -> List<String>?,
    private val request: suspend (MimiNativeOperation, JSONObject, () -> Boolean) -> MimiNativeReply,
) {
    var panel by mutableStateOf<MimiNativePanelTarget?>(null)
        private set
    private var activePanel: MimiNativePanelTarget? = null

    fun open(target: MimiNativePanelTarget) {
        if (!actionsReady()) return
        if (!mimiPanelTargetAllowed(target, isAdmin(), communityUploadAllowed)) return
        activePanel = target
        panel = target
    }

    fun close() {
        activePanel = null
        panel = null
    }

    fun retireActive() {
        activePanel = null
    }

    fun current(target: MimiNativePanelTarget): Boolean = active() && activePanel === target
    fun isActiveTarget(target: MimiNativePanelTarget): Boolean = activePanel === target

    private val panelOperations = mapOf(
        "device" to MimiNativeOperation.Device, "catRanking" to MimiNativeOperation.Ranking,
        "catVote" to MimiNativeOperation.Vote, "catSubmissions" to MimiNativeOperation.Submissions,
        "catCancelSubmission" to MimiNativeOperation.CancelSubmission, "catUpload" to MimiNativeOperation.Upload,
        "catAppeal" to MimiNativeOperation.Appeal, "catAppealCancel" to MimiNativeOperation.CancelAppeal,
        "catNote" to MimiNativeOperation.Note, "reviewNext" to MimiNativeOperation.ReviewNext,
        "reviewReferences" to MimiNativeOperation.ReviewReferences, "reviewVote" to MimiNativeOperation.ReviewVote,
        "catAdmin" to MimiNativeOperation.AdminCat, "catManageIdentities" to MimiNativeOperation.AdminIdentities,
        "catDelete" to MimiNativeOperation.AdminDelete, "catCover" to MimiNativeOperation.AdminCover,
        "catTag" to MimiNativeOperation.Tag, "catPhoto" to MimiNativeOperation.Original,
    )

    suspend fun request(target: MimiNativePanelTarget, operation: String, body: JSONObject): JSONObject {
        val op = panelOperations[operation] ?: error("此操作暂不可用")
        val privateCover = if (op == MimiNativeOperation.Original)
            (target as? MimiNativePanelTarget.AdminCover)?.source?.takeIf { it == body.opt("photo_id") } else null
        if (op == MimiNativeOperation.Original && (privateCover == null ||
            currentPhotoIds()?.none { it == privateCover } != false)) error("原图不在当前档案中")
        val reply = request(op, body) { current(target) && registered() }
        if (!current(target)) throw CancellationException("Mimi panel retired")
        return when (reply) {
            is MimiNativeReply.Json -> reply.data
            is MimiNativeReply.Media -> if (privateCover != null) {
                val encoded = withContext(Dispatchers.Default) {
                    android.util.Base64.encodeToString(reply.bytes, android.util.Base64.NO_WRAP)
                }
                if (!current(target)) throw CancellationException("Mimi panel retired")
                JSONObject().put("image", "data:${reply.mimeType};base64,$encoded")
            } else error("图片不属于当前操作")
            is MimiNativeReply.Failure -> error(reply.message)
        }
    }
}
