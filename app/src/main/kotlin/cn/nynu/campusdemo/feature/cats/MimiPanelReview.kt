package cn.nynu.campusdemo.feature.cats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import cn.nynu.campusdemo.Mark

private data class PanelReviewReferences(val rows: List<JSONObject>, val offset: Int, val total: Int)

@Composable
internal fun PanelReviewOverview(groups: JSONObject?, reading: Boolean, failed: Boolean, retry: () -> Unit,
                                help: () -> Unit, choose: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("先看证据，再表态。", Modifier.weight(1f), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = help, modifier = Modifier.heightIn(min = 48.dp)) { Text("审阅说明") }
    }
    if (reading && groups == null) PanelReviewFeedback("正在读取公审分类…")
    else if (failed) {
        PanelReviewFeedback(if (groups == null) "未能读取公审分类。" else "暂未更新，显示上次读取的数量。",
            error = groups == null)
        if (groups == null) TextButton(onClick = retry, enabled = !reading,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("重新读取") }
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column {
            panelReviewKinds.entries.forEachIndexed { index, (code, label) ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 60.dp, end = 14.dp),
                    color = colors.outlineVariant)
                PanelReviewCategory(label, when (code) {
                    "photo" -> panelPhotoMark
                    "note" -> panelNoteMark
                    else -> panelReviewMark
                }, mimiReportedCount(groups?.optJSONObject(code), "count"),
                    enabled = groups != null && !reading) { choose(code) }
            }
        }
    }
}

@Composable
internal fun PanelReview(state: PanelWork, request: MimiPanelRequest, changed: (MimiPanelReceipt) -> Unit,
    zoom: (PanelDisplayImage) -> Unit, loadPublicPhoto: suspend (String) -> ImageBitmap?,
    close: () -> Unit,
) {
    var kind by remember { mutableStateOf("overview") }
    var groups by remember { mutableStateOf(state.cache.reviewPreview()) }
    var overviewFailed by remember { mutableStateOf(false) }
    var trail by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var index by remember { mutableIntStateOf(-1) }
    var finished by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(emptySet<String>()) }
    var referencePages by remember { mutableStateOf(emptyMap<String, PanelReviewReferences>()) }
    var showHelp by remember { mutableStateOf(false) }
    var cancelTicket by remember { mutableStateOf("") }

    suspend fun overview() {
        try {
            val response = request.execute("reviewNext", JSONObject().put("kind", "overview"))
            groups = response.optJSONObject("groups")?.also(state.cache::rememberReview)
                ?: error("没有收到公审分类。")
            overviewFailed = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep the last real summary; network failure is never equivalent to zero.
            overviewFailed = true
        }
    }
    suspend fun readNext(reset: Boolean = false) {
        val seen = if (reset) emptyList() else trail.map { it.mimiStr("task_id") }
        val payload = mimiPanelReviewRequest(kind, seen) ?: error("本轮已浏览 100 条，请返回分类后重新进入。")
        val result = request.execute("reviewNext", payload)
        check(result.has("task")) { "没有收到公审内容，请重试读取。" }
        val task = result.optJSONObject("task")
        if (task == null) {
            finished = true
            return
        }
        val id = task.mimiStr("task_id")
        check(panelPhotoId.matches(id) && task.mimiStr("kind") == kind && id !in seen) { "服务器返回了无效的公审条目。" }
        trail = (if (reset) emptyList() else trail) + task
        index = trail.lastIndex
        finished = false
    }

    LaunchedEffect(Unit) { state.run(quiet = true) { overview() } }
    val row = trail.getOrNull(index)
    val taskId = row?.mimiStr("task_id").orEmpty()
    val isOverview = kind == "overview"
    val navigateBack: () -> Unit = {
        if (!state.busy || state.silent) {
            if (isOverview) close()
            else {
                kind = "overview"
                trail = emptyList()
                referencePages = emptyMap()
                index = -1
                finished = false
                cancelTicket = ""
                state.run(quiet = true) { overview() }
            }
        }
    }
    BackHandler(onBack = navigateBack)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(MimiBackground()).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = navigateBack, enabled = !state.busy || state.silent,
                modifier = Modifier.size(48.dp).background(colors.primaryContainer.copy(alpha = .65f), CircleShape)
                    .semantics { contentDescription = if (isOverview) "返回咪咪" else "返回分类" }) {
                Mark("M15 5L8 12L15 19", 20.dp, colors.primary)
            }
            Text(if (isOverview) "公审" else panelReviewKinds[kind].orEmpty(), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (isOverview) {
                IconButton(onClick = { state.run { overview() } }, enabled = !state.busy,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "刷新公审" }) {
                    if (state.busy && !state.silent) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Mark("M20 11A8 8 0 0 0 6 6L4 8M4 3V8H9M4 13A8 8 0 0 0 18 18L20 16M20 21V16H15",
                        21.dp, colors.primary)
                }
            } else TextButton(onClick = { showHelp = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("说明") }
        }
        key(kind, taskId) {
            PanelForm(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
                if (isOverview) {
                    PanelReviewOverview(groups, state.busy, overviewFailed,
                        retry = { state.run { overview() } }, help = { showHelp = true }) { code ->
                        kind = code
                        trail = emptyList()
                        referencePages = emptyMap()
                        index = -1
                        finished = false
                        state.run { readNext(reset = true) }
                    }
                } else {
                    if (row == null) {
                        if (state.message.isNotBlank()) PanelReviewFeedback(state.message, state.failed)
                        if (state.busy) PanelHint("正在读取待审内容…")
                        else if (finished) PanelEmpty(panelInboxMark, "暂无待审内容", "可以返回分类查看其他公审。")
                        else TextButton(onClick = { state.run { readNext(reset = true) } },
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("重试读取") }
                    } else {
                        val own = row.optBoolean("own")
                        val catName = row.mimiStr("cat_name")
                        val mark = row.optJSONObject("mark")?.let { m ->
                            val x = m.optDouble("x", Double.NaN).toFloat()
                            val y = m.optDouble("y", Double.NaN).toFloat()
                            if (x in 0f..1f && y in 0f..1f) x to y else null
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(catName.ifBlank { "待审条目" }, Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("本轮第 ${index + 1} 条", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium)
                        }
                        if (kind == "note" && row.optBoolean("recheck"))
                            PanelReviewFeedback("审核基线已变更，请对照当前介绍重新审核。")
                        MimiCard {
                            if (kind == "note") {
                                PanelHeading("当前介绍")
                                Text(row.mimiStr("old_text").ifBlank { "暂无介绍" })
                                HorizontalDivider(color = colors.outlineVariant)
                                PanelHeading("建议修改")
                                Text(row.mimiStr("text"))
                            } else {
                                if (kind == "appeal") {
                                    PanelHint("问题类型：" + (panelReasons[row.mimiStr("reason_type")] ?: "信息有误"))
                                    if (row.mimiStr("suggest_name").isNotBlank()) Text("建议名称：" + row.mimiStr("suggest_name"))
                                    if (row.mimiStr("suggest_status").isNotBlank()) {
                                        val old = row.mimiStr("old_status")
                                        PanelHint("当前状态：" + (panelStatuses[old] ?: old.ifBlank { "未提供" }))
                                        PanelHint("建议状态：" + (panelStatuses[row.mimiStr("suggest_status")] ?: row.mimiStr("suggest_status")))
                                    }
                                    Text(row.mimiStr("detail").ifBlank { "未填写说明。" })
                                }
                                val thumb = row.mimiStr("thumb")
                                if (thumb.isNotBlank()) {
                                    val image = PanelDisplayImage(thumb, if (mark != null) "带定位标记的待审照片" else "待审照片", mark)
                                    PanelHeading(if (kind == "photo") "待审照片" else "随附照片")
                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                        PanelPhoto(image, Modifier.fillMaxWidth().height((maxWidth * .68f).coerceIn(158.dp, 250.dp))
                                            .clickable(onClickLabel = "放大照片") { zoom(image) }, loadPublicPhoto, true)
                                    }
                                } else if (kind == "photo") PanelHint("没有随附照片。")
                                val initial = row.mimiRows("references")
                                val refs = referencePages[taskId] ?: PanelReviewReferences(initial, initial.size, row.optInt("reference_total"))
                                if (kind == "photo" || row.mimiStr("target_type") == "photo") {
                                    if (thumb.isNotBlank()) HorizontalDivider(color = colors.outlineVariant)
                                    PanelHeading("档案参考照")
                                    if (refs.rows.isEmpty()) PanelHint("暂无参考照片。")
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(refs.rows) { value ->
                                            val path = value.mimiStr("thumb")
                                            if (path.isNotBlank()) {
                                                val image = PanelDisplayImage(path, "档案参考照片")
                                                PanelPhoto(image, Modifier.size(82.dp).clickable { zoom(image) }, loadPublicPhoto)
                                            }
                                        }
                                    }
                                    if (refs.offset < refs.total) TextButton(onClick = {
                                        state.run {
                                            val result = request.execute("reviewReferences", JSONObject().put("task_id", taskId).put("offset", refs.offset))
                                            val next = result.optInt("offset", -1)
                                            check(next >= refs.offset) { "参考照页码无效，请重试。" }
                                            val merged = (refs.rows + result.mimiRequireRows("references")).distinctBy { it.mimiStr("photo_id") }
                                            referencePages = referencePages + (taskId to PanelReviewReferences(
                                                merged, next, if (next > refs.offset) result.optInt("total", next) else next,
                                            ))
                                        }
                                    }, enabled = !state.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("更多参考照") }
                                }
                            }
                        }
                        if (state.busy && !state.silent) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (state.message.isNotBlank()) PanelReviewFeedback(state.message, state.failed)
                        if (own) {
                            PanelHint("这是你提交的内容，可以查看，不能投票。")
                            val ticket = row.mimiStr("appeal_id")
                            if (kind == "appeal" && panelTicket.matches(ticket) && taskId !in attempted)
                                PanelButton("撤销这条纠错", { cancelTicket = ticket }, !state.busy, true)
                        } else if (taskId in attempted) PanelHint("本条已处理或结果待核对；不会重复发起投票。")
                        else {
                            fun vote(choice: String) = state.run {
                                attempted = attempted + taskId
                                val reply = request.execute("reviewVote", JSONObject().put("task_id", taskId).put("vote", choice))
                                check(reply.has("decision")) { "未确认审核结果，请回到公审分类重新核对。" }
                                if (reply.optBoolean("requeued")) {
                                    state.message = "原介绍已变更，本票未计入；建议已保留，请重新审核。"
                                    readNext(reset = true)
                                    return@run
                                }
                                state.message = "已提交审核意见。"
                                changed(MimiPanelReceipt(catName, "审核", state.message, catId = row.mimiStr("cat_id"), photoId = row.mimiStr("photo_id"),
                                    effects = setOf(MimiReceiptEffect.ArchiveMutation)))
                            }
                            PanelReviewDecisions(
                                yesLabel = when (kind) {
                                    "note" -> "同意修改"; "appeal" -> "同意更正"; else -> if (mark != null) "身份正确" else "有这只猫"
                                },
                                noLabel = when (kind) {
                                    "note" -> "保留原文"; "appeal" -> "保留原信息"; else -> if (mark != null) "身份有误" else "没有这只猫"
                                },
                                enabled = !state.busy, vote = ::vote,
                            )
                        }
                        if (index > 0) TextButton(onClick = { state.message = ""; index-- },
                            enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("上一条") }
                        TextButton(onClick = {
                            if (index < trail.lastIndex) { state.message = ""; index++ } else state.run { readNext() }
                        }, enabled = !state.busy && (index < trail.lastIndex || !finished && trail.size < 100),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(if (taskId in attempted) "下一条" else "下一条 · 不投票")
                        }
                        if (finished && index == trail.lastIndex) PanelHint("已到当前队列末尾。")
                        if (trail.size >= 100) PanelHint("本轮已浏览 100 条；返回分类可以再次查看队列。")
                    }
                }
            }
        }
    }
    if (showHelp) AlertDialog(onDismissRequest = { showHelp = false }, title = { Text("公审说明") },
        text = { Text("对照档案和参考照再判断。你不能审核自己的投稿；切换到下一条不会投票。是否通过取决于服务端现有审核规则。") },
        confirmButton = { TextButton(onClick = { showHelp = false }) { Text("知道了") } })
    if (cancelTicket.isNotBlank() && row != null) {
        PanelConfirm("撤销纠错？", "撤销后该内容不再出现在公审队列。", "确认撤销",
            onDismiss = { cancelTicket = "" }, onConfirm = {
                val ticket = cancelTicket
                cancelTicket = ""
                state.run {
                    attempted = attempted + taskId
                    val reply = request.execute("catAppealCancel", JSONObject().put("ticket", ticket))
                    check(reply.optBoolean("cancelled")) { "未确认撤销，请先核对公审。" }
                    state.message = "已撤销纠错。"
                    changed(MimiPanelReceipt(row.mimiStr("cat_name"), "撤销纠错", state.message, ticket, catId = row.mimiStr("cat_id"),
                        effects = setOf(MimiReceiptEffect.RevokeTicket)))
                }
            })
    }
}
