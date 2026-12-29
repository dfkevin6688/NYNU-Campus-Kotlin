package cn.nynu.campusdemo.feature.feedback

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.Mark

private const val MAX_LEN = 500
private const val HISTORY_PREVIEW = 3
private const val FEEDBACK_PREVIEW_MAX_PX = 192

internal const val FEEDBACK_PRIVACY_HINT =
    "本次反馈会附带手机型号、应用版本和系统版本，服务端通过本次安装的匿名标识关联历史反馈（卸载或清除应用数据后会重新生成，与校园账号无关）。" +
        "你提交的内容会保存在反馈服务中，仅用于处理反馈；本页可查看自己安装标识下提交过的记录。请勿填写手机号、证件号、地址等个人隐私信息。"
private const val feedbackPlus = "M12 5V19M5 12H19"
private const val feedbackSpark = "M12 3L14.2 8.9L20 11L14.2 13.1L12 19L9.8 13.1L4 11L9.8 8.9Z"
private const val feedbackAlert = "M12 3L22 20H2ZM12 9V14M12 17V17.3"
private const val feedbackShield = "M12 2L21 6V11Q21 18 12 22Q3 18 3 11V6ZM8 12L11 15L16 9"
private const val feedbackCheck = "M4 12L9 17L20 6"
private const val feedbackClose = "M6 6L18 18M18 6L6 18"
private const val feedbackImage = "M3 5H21V19H3ZM3 16L8 11L12 15L15 12L21 18M15.5 9A1.2 1.2 0 1 0 17.9 9A1.2 1.2 0 1 0 15.5 9"

private val feedbackCategories = listOf(
    Triple("feature", "新增功能", feedbackPlus),
    Triple("improvement", "改进建议", feedbackSpark),
    Triple("issue", "问题反馈", feedbackAlert),
)

/** 预览只按目标显示尺寸解码：先读边界，再按 2 的幂降采样，避免为 70dp 缩略图解码整张 1280px 图片。 */
internal fun feedbackPreviewSampleSize(width: Int, height: Int, maxPx: Int = FEEDBACK_PREVIEW_MAX_PX): Int {
    if (width <= 0 || height <= 0 || maxPx <= 0) return 1
    var sample = 1
    while (width / sample > maxPx || height / sample > maxPx) sample *= 2
    return sample
}

private fun decodeFeedbackPreview(dataUrl: String?): ImageBitmap? {
    val raw = dataUrl?.substringAfter("base64,", "")?.takeIf { it.isNotEmpty() && it.length <= 750_000 } ?: return null
    return runCatching {
        val bytes = android.util.Base64.decode(raw, android.util.Base64.DEFAULT)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = feedbackPreviewSampleSize(bounds.outWidth, bounds.outHeight, FEEDBACK_PREVIEW_MAX_PX)
        }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }.getOrNull()
}

/** 「意见反馈」页：反馈类型、本人提交记录、正文、可选图片、隐私提示与发送结果，统一的圆角卡片版式。 */
@Composable
internal fun NativeFeedback(vm: FeedbackViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val history by vm.historyState.collectAsStateWithLifecycle()
    val busy = state.busy
    val text = vm.text
    val duplicate = vm.duplicateOf(text)
    val canSubmit = vm.configured && !busy && !vm.imageBusy && text.isNotBlank() && duplicate == null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { vm.attachImage(it) }
    if (state.sent) {
        FeedbackSentCard(state.message, busy) { vm.cancel() }
        return
    }
    val message = if (vm.configured) state.message else "此开发包未配置反馈服务。"
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 2.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (history.records.isNotEmpty() || history.notice.isNotBlank()) {
            item { FeedbackHistoryCard(history) }
        }
        item {
            FeedbackCard {
                FeedbackSectionTitle("反馈类型")
                Row(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((key, title, icon) in feedbackCategories) {
                        val selected = vm.category == key
                        val tint = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                        Column(
                            Modifier.weight(1f).heightIn(min = 68.dp).clip(RoundedCornerShape(16.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .12f)
                                else Color.Transparent)
                                .selectable(selected = selected, enabled = !busy, role = Role.RadioButton,
                                    onClick = { vm.category = key })
                                .padding(vertical = 11.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
                        ) {
                            Mark(icon, 22.dp, tint)
                            Text(title, color = tint, fontSize = 13.sp, lineHeight = 17.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }
        item {
            FeedbackCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FeedbackSectionTitle("反馈内容")
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${text.length} / $MAX_LEN",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (text.length >= MAX_LEN) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= MAX_LEN) vm.text = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    minLines = 5,
                    maxLines = 10,
                    placeholder = { Text("详细描述你遇到的问题或想要的改进…", color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .74f)) },
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f),
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
                if (duplicate != null) {
                    Text(
                        "你已在 ${formatFeedbackTime(duplicate.received)} 提交过相同内容（${feedbackStatusLabel(duplicate.status)}），无需重复提交。",
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        item { FeedbackImageCard(vm, busy) { picker.launch("image/*") } }
        item { FeedbackPrivacyHint() }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { vm.submit() },
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (busy) "发送中…" else "发送反馈", fontWeight = FontWeight.SemiBold)
                }
                if (message.isNotBlank()) Text(
                    message,
                    Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun FeedbackCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .06f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
    }
}

@Composable
private fun FeedbackSectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FeedbackImageCard(vm: FeedbackViewModel, busy: Boolean, pickImage: () -> Unit) {
    val color = MaterialTheme.colorScheme
    FeedbackCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FeedbackSectionTitle("图片（可选）")
            Text("最多 $MAX_FEEDBACK_IMAGES 张（${vm.images.size}/$MAX_FEEDBACK_IMAGES），自动压缩后随反馈发送",
                style = MaterialTheme.typography.bodySmall, color = color.onSurfaceVariant)
        }
        if (vm.images.isEmpty() && !vm.imageBusy) {
            OutlinedButton(
                onClick = pickImage,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Mark(feedbackImage, 20.dp, color.primary)
                Spacer(Modifier.width(8.dp))
                Text("添加图片", color = color.primary)
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                vm.images.forEachIndexed { index, dataUrl ->
                    FeedbackImageThumb(dataUrl, index, enabled = !busy && !vm.imageBusy) {
                        vm.removeImage(index)
                    }
                }
                if (vm.imageBusy) {
                    Box(Modifier.size(70.dp).clip(RoundedCornerShape(14.dp))
                        .background(color.primary.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                } else if (vm.images.size < MAX_FEEDBACK_IMAGES) {
                    OutlinedButton(
                        onClick = pickImage,
                        enabled = !busy,
                        modifier = Modifier.size(70.dp),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(0.dp),
                        border = BorderStroke(1.dp, color.primary.copy(alpha = .32f)),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Mark(feedbackPlus, 20.dp, color.primary)
                            Text("添加", fontSize = 11.sp, lineHeight = 14.sp, color = color.primary)
                        }
                    }
                }
            }
            Text(
                if (vm.imageBusy) "正在压缩图片…" else "将以高压缩 JPEG 随反馈发送，可点右上角移除",
                style = MaterialTheme.typography.bodySmall,
                color = color.onSurfaceVariant,
            )
        }
        if (vm.imageNotice.isNotBlank()) Text(
            vm.imageNotice,
            style = MaterialTheme.typography.bodySmall,
            color = color.error,
        )
    }
}

@Composable
private fun FeedbackImageThumb(dataUrl: String, index: Int, enabled: Boolean, onRemove: () -> Unit) {
    val color = MaterialTheme.colorScheme
    val preview by produceState<ImageBitmap?>(initialValue = null, key1 = dataUrl) {
        value = withContext(Dispatchers.Default) { decodeFeedbackPreview(dataUrl) }
    }
    val picture = preview
    Box(Modifier.size(70.dp)) {
        if (picture != null) {
            Image(picture, contentDescription = "反馈图片 ${index + 1}",
                modifier = Modifier.matchParentSize().clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(14.dp))
                .background(color.primary.copy(alpha = .10f)), contentAlignment = Alignment.Center) {
                Mark(feedbackImage, 24.dp, color.primary)
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(3.dp).size(24.dp).clip(CircleShape)
                .background(color.surface.copy(alpha = .94f))
                .clickable(enabled = enabled, role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = "移除第 ${index + 1} 张图片" },
            contentAlignment = Alignment.Center,
        ) {
            Mark(feedbackClose, 12.dp, color.error)
        }
    }
}

@Composable
private fun FeedbackPrivacyHint() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = .06f),
    ) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Mark(feedbackShield, 18.dp, MaterialTheme.colorScheme.primary)
            Text(
                FEEDBACK_PRIVACY_HINT,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FeedbackHistoryCard(history: FeedbackHistoryState) {
    val color = MaterialTheme.colorScheme
    FeedbackCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FeedbackSectionTitle("我提交过的反馈")
            Spacer(Modifier.weight(1f))
            if (history.busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else if (history.records.isNotEmpty()) {
                Text("${history.records.size} 条", style = MaterialTheme.typography.bodySmall, color = color.onSurfaceVariant)
            }
        }
        if (history.records.isEmpty()) {
            Text(history.notice, style = MaterialTheme.typography.bodySmall, color = color.onSurfaceVariant)
        } else {
            history.records.take(HISTORY_PREVIEW).forEachIndexed { index, record ->
                if (index > 0) HorizontalDivider(color = color.onSurface.copy(alpha = .06f))
                FeedbackHistoryRow(record)
            }
            if (history.records.size > HISTORY_PREVIEW) {
                Text("仅显示最近 $HISTORY_PREVIEW 条，共 ${history.records.size} 条", style = MaterialTheme.typography.bodySmall,
                    color = color.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FeedbackHistoryRow(record: FeedbackRecord) {
    val color = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(feedbackCategoryLabel(record.category), style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold, color = color.primary)
            Spacer(Modifier.width(6.dp))
            Text(feedbackStatusLabel(record.status), style = MaterialTheme.typography.labelSmall,
                color = if (record.status == "pending") color.primary else color.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(formatFeedbackTime(record.received), style = MaterialTheme.typography.labelSmall,
                color = color.onSurfaceVariant)
        }
        Text(if (record.status == "cancelled") "已撤销该反馈" else record.message,
            style = MaterialTheme.typography.bodySmall, color = color.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (record.images > 0 && record.status != "cancelled") {
            Text("附图 ${record.images} 张", style = MaterialTheme.typography.labelSmall, color = color.onSurfaceVariant)
        }
    }
}

@Composable
private fun FeedbackSentCard(message: String, busy: Boolean, cancel: () -> Unit) {
    val color = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        FeedbackCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(56.dp).background(color.primary.copy(alpha = .12f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Mark(feedbackCheck, 28.dp, color.primary)
                }
                Text(message.ifBlank { "反馈已发送" }, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text("离开此页后无法在本机撤销反馈。", style = MaterialTheme.typography.bodySmall,
                    color = color.onSurfaceVariant, textAlign = TextAlign.Center)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = cancel,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (busy) "正在撤销…" else "撤销本次反馈") }
            }
        }
    }
}
