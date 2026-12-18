package cn.nynu.campusdemo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.unit.dp

private const val MAX_LEN = 500

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NativeFeedback(vm: FeedbackViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy = state.busy
    val text = vm.text
    val category = vm.category
    val canSubmit = vm.configured && !busy && !vm.imageBusy && text.isNotBlank()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { vm.attachImage(it) }
    if (state.sent) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.message.ifEmpty { "正在撤销…" })
            Text("离开此页后无法在本机撤销反馈。", style = MaterialTheme.typography.bodySmall)
            Button({ vm.cancel() }, enabled = !busy) { Text("撤销本次反馈") }
        }
        return
    }
    val message = if (vm.configured) state.message else "此开发包未配置反馈服务。"
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((key, title) in listOf("feature" to "新增功能", "improvement" to "改进建议", "issue" to "问题反馈"))
                    FilterChip(category == key, { vm.category = key }, { Text(title) }, enabled = !busy)
            }
        }
        item { FeedbackInput(text, busy) { if (it.length <= MAX_LEN) vm.text = it } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { picker.launch("image/*") },
                        enabled = !busy && !vm.imageBusy,
                    ) { Text(if (vm.imageBusy) "压缩中…" else if (vm.image != null) "更换图片" else "添加图片（可选）") }
                    if (vm.image != null) {
                        TextButton(onClick = { vm.removeImage() }, enabled = !busy) { Text("移除图片") }
                    }
                }
                if (vm.imageBusy) Text("正在压缩图片…", style = MaterialTheme.typography.bodySmall)
                else if (vm.image != null) Text("已添加图片，将以高压缩 JPEG 随反馈发送", style = MaterialTheme.typography.bodySmall)
                if (vm.imageNotice.isNotBlank()) Text(vm.imageNotice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        item { PrivacyHint() }
        item { SubmitRow(busy, canSubmit) { vm.submit() } }
        if (message.isNotBlank()) item { Text(message) }
    }
}

@Composable
private fun FeedbackInput(
    value: String,
    busy: Boolean,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        minLines = 4,
        maxLines = 8,
        label = { Text("输入反馈内容") },
        placeholder = { Text("描述你遇到的问题或建议") },
        supportingText = {
            Text(
                text = "${value.length} / $MAX_LEN",
                color = if (value.length >= MAX_LEN) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        },
        isError = false
    )
}

@Composable
private fun PrivacyHint() {
    Text(
        text = "本页输入内容不会被持久化保存。请勿填写手机号、证件号、地址等个人隐私信息。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SubmitRow(busy: Boolean, canSubmit: Boolean, onSubmit: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(
            onClick = onSubmit,
            enabled = canSubmit
        ) {
            Text(if (busy) "提交中…" else "发送")
        }
    }
}
