package cn.nynu.campusdemo.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun BookRow(o: JSONObject, action: (String) -> Unit) {
    val title = o.optString("title")
    val author = o.optString("author")
    val publisher = o.optString("publisher")
    val year = o.optString("year")
    val stock = if (o.has("stock") && !o.isNull("stock")) o.optInt("stock", -1) else -1
    val act = o.optString("action")
    val cover = o.optString("cover")

    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(22.dp),
        color = colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = .09f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(enabled = act.isNotBlank(), role = Role.Button) { action(act) }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(cover, title)
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title.ifBlank { "未命名" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    if (author.isNotBlank()) add(author)
                    if (publisher.isNotBlank()) add(publisher)
                    if (year.isNotBlank()) add(year)
                }.joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (stock >= 0) {
                    val label = if (o.optBoolean("stockSnapshot")) "检索时在架 $stock 册"
                    else if (stock > 0) "在架 $stock 册" else "暂无在架图书"
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (stock > 0) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}
