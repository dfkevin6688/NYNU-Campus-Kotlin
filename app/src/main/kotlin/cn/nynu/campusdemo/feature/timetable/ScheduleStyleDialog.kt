package cn.nynu.campusdemo.feature.timetable

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import cn.nynu.campusdemo.feature.learning.TimetableDialog

@Composable
internal fun ScheduleStyleDialog(
    initial: ScheduleStyle,
    onSave: (ScheduleStyle) -> Unit,
    onDismiss: () -> Unit
) {
    var percent by remember(initial) {
        mutableIntStateOf(initial.percent.coerceIn(80, 125))
    }
    var radius by remember(initial) {
        mutableIntStateOf(initial.normalized().radius)
    }

    TimetableDialog(
        onDismissRequest = onDismiss,
        title = "课表设置",
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text("课表显示大小  $percent%")
                Text("只调整课表内容，整周和全部节次始终保留。",
                    style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = percent.toFloat(),
                    onValueChange = { percent = it.roundToInt().coerceIn(80, 125) },
                    valueRange = 80f..125f,
                    steps = 44
                )

                Text("卡片圆角  ${radius}dp")
                Slider(
                    value = radius.toFloat(),
                    onValueChange = { radius = it.roundToInt().coerceIn(0, ScheduleStyle.MAX_RADIUS) },
                    valueRange = 0f..ScheduleStyle.MAX_RADIUS.toFloat(),
                    steps = ScheduleStyle.MAX_RADIUS - 1
                )

                Text("短边较窄时，圆角会随卡片尺寸缩小。", style = MaterialTheme.typography.bodySmall)
                Text("预览", Modifier.padding(top = 8.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    shape = RoundedCornerShape(radius.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = (14 + radius / 4).dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = "示例课程",
                            fontSize = (16f * percent / 100f).sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "周一 1-2节 · 教室 A101",
                            fontSize = (13f * percent / 100f).sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = {
                        val defaults = ScheduleStyle()
                        percent = defaults.percent.coerceIn(80, 125)
                        radius = defaults.radius
                    }
                ) {
                    Text("恢复默认")
                }
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
                TextButton(
                    onClick = {
                        onSave(ScheduleStyle(percent = percent, radius = radius))
                    }
                ) {
                    Text("保存")
                }
            }
        }
    )
}
