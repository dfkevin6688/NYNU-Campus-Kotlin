package cn.nynu.campusdemo.feature.timetable

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.nynu.campusdemo.feature.learning.TimetableDialog
import cn.nynu.campusdemo.show

@Composable
internal fun CourseCorrection(
    term: String,
    code: String,
    name: String,
    vm: CorrectionViewModel,
    post: suspend (String, String, String, String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var method by remember { mutableStateOf<String?>(null) }

    val close: () -> Unit = {
        if (!state.busy) {
            vm.reset()
            onDismiss()
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(state.sent) {
        if (state.sent) {
            android.widget.Toast.makeText(context, "已提交，等待审核", android.widget.Toast.LENGTH_SHORT).show()
            vm.reset()
            onDismiss()
        }
    }

    TimetableDialog(
        onDismissRequest = close,
        title = "考核方式有误",
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (name.isNotBlank()) {
                    Text("课程：$name")
                    Text("课程代码：$code")
                } else {
                    Text("课程代码：$code")
                }
                Text("学期：$term")
                Spacer(Modifier.height(8.dp))
                Text("提交后需审核，审核通过后生效。")
                Spacer(Modifier.height(12.dp))
                Text("请选择正确的考核方式：")
                Spacer(Modifier.height(4.dp))
                MethodOption(
                    text = "考试",
                    selected = method == "考试",
                    enabled = !state.busy,
                    onSelect = { method = "考试" },
                )
                MethodOption(
                    text = "考查",
                    selected = method == "考查",
                    enabled = !state.busy,
                    onSelect = { method = "考查" },
                )
                if (state.issue.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = state.issue,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = method != null && !state.busy,
                onClick = {
                    method?.let { vm.submit(term, code, it, name, post) }
                },
            ) {
                Text(
                    when {
                        state.busy -> "提交中…"
                        state.issue.isNotBlank() -> "重试"
                        else -> "确认提交"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !state.busy,
                onClick = close,
            ) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun MethodOption(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            enabled = enabled,
        )
        Text(text)
    }
}
