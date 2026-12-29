package cn.nynu.campusdemo.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

@Composable
internal fun CampusSyncActions(
    connected: Boolean,
    busy: Boolean,
    opening: Boolean,
    onSchedule: () -> Unit,
    onTasks: (String) -> Unit,
    onRecords: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Shortcut("同步课表", Glyph.grid, MaterialTheme.colorScheme.primary, !busy, onSchedule)
        Shortcut("同步作业", Glyph.tasks, if (dark) Color(0xffc9b6ff) else Color(0xff7652b9), !busy && !opening) {
            onTasks(if (connected) "sync" else "login")
        }
        Shortcut("同步记录", Glyph.clock, if (dark) Color(0xff82dfdb) else Color(0xff007a73), true, onRecords)
    }
}

@Composable
private fun RowScope.Shortcut(title: String, path: String, accent: Color, enabled: Boolean, click: () -> Unit) {
    Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 80.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 2.dp, vertical = 12.dp).alpha(if (enabled) 1f else .52f),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Mark(path, 24.dp, accent)
        Spacer(Modifier.height(6.dp))
        Text(title, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
    }
}
