package cn.nynu.campusdemo.feature.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.text.font.FontWeight


import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.luminance
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.campusServiceScheme
import cn.nynu.campusdemo.feature.map.mappableRoomTarget
import cn.nynu.campusdemo.feature.map.openCampusMap

@Composable
internal fun TimetableDialog(
    onDismissRequest: () -> Unit,
    title: String,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    val colors = campusServiceScheme(MaterialTheme.colorScheme.background.luminance() < .45f)
    MaterialTheme(colorScheme = colors) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.widthIn(max = 536.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
            shape = RoundedCornerShape(24.dp),
            containerColor = colors.surface,
            tonalElevation = 0.dp,
            title = { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
            textContentColor = colors.onSurface,
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton
        )
    }
}

@Composable
private fun LessonField(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(2f), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SectionLabel(label: String) {
    Text(label, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
}

@Composable
internal fun LessonDialog(rows: List<Occurrence>, all: List<Occurrence>, correct: (String, String) -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    TimetableDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } },
        title = if (rows.size > 1) "课程冲突 (${rows.size})" else "课程详情",
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEachIndexed { i, r ->
                    if (i > 0) HorizontalDivider()
                    Text(r.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    val span = if (r.length == 1) r.start.toString() else r.start.toString() + "–" + (r.start + r.length - 1)
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = .08f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SectionLabel("第 ${r.week} 周 · 周${"一二三四五六日"[r.day - 1]} · 第 $span 节")
                            if (r.time.isNotBlank()) Text(r.time, style = MaterialTheme.typography.titleMedium)
                            if (r.room.isNotBlank()) {
                                val roomTarget = mappableRoomTarget(r.room)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(r.room, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    // 线上课/地点待定没有可定位的教室，不显示入口
                                    if (roomTarget != null) {
                                        TextButton(
                                            onClick = { context.openCampusMap(roomTarget) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                                .semantics { contentDescription = "在地图查看${r.room}" },
                                        ) { Text("看地图") }
                                    }
                                }
                            }
                            if (r.badge.isNotBlank()) Text(r.badge)
                        }
                    }
                    LessonField("考核方式", r.method.ifBlank { "待确认" })
                    LessonField("教师", r.teacher)
                    LessonField("课程代码", r.code)
                    LessonField("开课周次", lessonWeeks(all, r))
                    if (r.meta.lines().isNotEmpty()) {
                        HorizontalDivider()
                        SectionLabel("培养方案")
                        LessonField("课程类别", r.meta.category)
                        LessonField("学分", r.meta.credits)
                        LessonField("总学时", r.meta.hours)
                        if (r.meta.note.isNotBlank()) Text(r.meta.note)
                    } else if (r.method.isBlank()) {
                        Text("暂无匹配信息，可在校园中同步培养方案。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (r.code.matches(Regex("[A-Za-z0-9_-]{1,64}"))) {
                        TextButton({ correct(r.code, r.name) }) { Text("考核方式有误") }
                    }
                }
            }
        }
    )
}

@Composable
internal fun ExamDialog(rows: List<Occurrence>, dismiss: () -> Unit) {
    val exams = rows.filter { it.method == "考试" }
        .distinctBy { if (it.code.isNotBlank()) it.code else it.name }
    val pending = rows.filter { it.method.isBlank() }
        .distinctBy { if (it.code.isNotBlank()) it.code else it.name }
    TimetableDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } },
        title = "考试课程",
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (exams.isEmpty()) Text("暂无已确认的考试课")
                exams.forEachIndexed { index, course ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(.09f))
                    Text(course.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                }
                if (pending.isNotEmpty()) {
                    HorizontalDivider()
                    SectionLabel("考核方式待确认")
                    pending.forEach { Text(it.name) }
                }
            }
        }
    )
}
