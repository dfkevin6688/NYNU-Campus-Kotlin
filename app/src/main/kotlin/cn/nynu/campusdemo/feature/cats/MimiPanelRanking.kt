package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import cn.nynu.campusdemo.designsystem.CatImage
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark

@Composable
internal fun PanelRanking(
    focused: MimiPanelCat?, cats: List<MimiPanelCat>, state: PanelWork,
    request: MimiPanelRequest, changed: (MimiPanelReceipt) -> Unit,
) {
    var result by remember { mutableStateOf(state.cache.rankingPreview()) }
    var personalReady by remember { mutableStateOf(false) }
    var uncertain by remember { mutableStateOf(false) }
    suspend fun loadRanking() {
        val data = request.execute("catRanking", JSONObject())
        check(data.opt("remaining") is Number && data.optJSONArray("voted") != null) { "服务器没有返回有效票数。" }
        data.mimiRequireRows("cats")
        state.cache.rememberRanking(data)
        result = data
        personalReady = true
        uncertain = false
    }
    LaunchedEffect(Unit) { state.run(quiet = true, keepVisibleOnFailure = result != null) { loadRanking() } }
    val data = result
    val ranking = data?.mimiRows("cats").orEmpty()
    val list = if (data == null) emptyList() else focused?.let {
        listOf(ranking.firstOrNull { item -> item.mimiStr("id") == it.id }
            ?: JSONObject().put("id", it.id).put("name", it.name))
    } ?: ranking
    val voted = data?.takeIf { personalReady }?.mimiStrings("voted").orEmpty().toSet()
    val remaining = data?.takeIf { personalReady }?.let { mimiCount(it.opt("remaining")) }
    val colors = MaterialTheme.colorScheme
    val directory = remember(cats) { cats.associateBy { it.id } }
    val podium = focused == null && list.size >= 3
    val entries = list.mapIndexed { index, row ->
        val id = row.mimiStr("id")
        val cat = directory[id] ?: focused
        val name = cat?.name ?: row.mimiStr("name").ifBlank { "猫咪" }
        val cancel = id in voted
        val onCampus = focused == null || focused.status in setOf("", "campus", "在校")
        val canVote = panelCatId.matches(id) && (cancel || (remaining ?: 0) > 0 && onCampus)
        RankEntry(index + 1, name, cat?.photoKey.orEmpty(), mimiReportedCount(row, "votes"),
            cancel, !state.busy && canVote && personalReady && !uncertain) {
            state.run {
                uncertain = true
                personalReady = false
                state.cache.invalidate()
                val reply = request.execute("catVote", JSONObject().put("cat_id", id).put("cat_name", name.take(60))
                    .put("votes", 1).put("cancel", cancel))
                check(reply.optBoolean("accepted")) { "没有确认投票结果，请先刷新票数。" }
                val message = if (cancel) "已取消投票" else "已投 1 票"
                changed(MimiPanelReceipt(name, "投票", message, catId = id))
                loadRanking()
                state.message = message
            }
        }
    }
    val rest = if (podium) entries.drop(3) else entries
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(lerp(colors.surface, colors.primary, .08f)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Mark(Glyph.cats, 21.dp, colors.primary)
                        PanelHeading(remaining?.let { "今日剩余 $it 票" } ?: "今日票数")
                    }
                    TextButton(onClick = { state.run { loadRanking() } }, enabled = !state.busy) {
                        Mark("M20 11A8 8 0 0 0 6 6L4 8M4 3V8H9M4 13A8 8 0 0 0 18 18L20 16M20 21V16H15", 16.dp)
                        Text(" 刷新")
                    }
                }
                Text("仅限在校猫 · 每天 5 票 · 每只限 1 票",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (uncertain) PanelHint("上次投票结果尚未确认，刷新后再操作。")
            }
        }
        if (data != null && list.isEmpty()) item {
            PanelEmpty(panelRankMark, "还没有猫收到票", "有新的投票后，名次和票数会显示在这里。")
        }
        if (podium) item {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (i in listOf(1, 0, 2)) {
                    RankWinner(entries[i], Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
        items(rest) { entry ->
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                color = colors.surface.copy(alpha = .84f), contentColor = colors.onSurface) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (focused == null) Text(entry.rank.toString(), Modifier.widthIn(min = 20.dp),
                        color = colors.onSurfaceVariant, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                    key(entry.photo) { CatImage(entry.photo, Modifier.size(44.dp).clip(CircleShape)) }
                    Column(Modifier.weight(1f)) {
                        PanelHeading(entry.name)
                        entry.votes?.let { Text("$it 票", color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall) }
                    }
                    RankVote(entry, false)
                }
            }
        }
    }
}

private class RankEntry(val rank: Int, val name: String, val photo: String, val votes: String?,
    val voted: Boolean, val enabled: Boolean, val vote: () -> Unit)

@Composable
private fun RankVote(entry: RankEntry, winner: Boolean) {
    val colors = MaterialTheme.colorScheme
    val solid = winner && !entry.voted
    Button(onClick = entry.vote, enabled = entry.enabled,
        modifier = Modifier.heightIn(min = 40.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (solid) colors.primary else lerp(colors.surface, colors.primary, if (entry.voted) .04f else .12f),
            contentColor = if (solid) colors.onPrimary else if (entry.voted) colors.onSurfaceVariant else colors.primary)) {
        Text(if (entry.voted) "撤票" else "投 1 票", style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun RankWinner(entry: RankEntry, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val first = entry.rank == 1
    val metal = when (entry.rank) {
        1 -> Color(0xFFFFC451)
        2 -> Color(0xFFB2CCEA)
        else -> Color(0xFFF1AC86)
    }
    Column(modifier.padding(top = if (first) 0.dp else 25.dp)
        .clip(RoundedCornerShape(22.dp))
        .background(Brush.verticalGradient(listOf(lerp(colors.surface, metal, .36f), colors.surface)))
        .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (first) Canvas(Modifier.size(27.dp, 17.dp)) {
            val w = size.width
            val h = size.height
            drawPath(Path().apply {
                moveTo(0f, h*.18f); lineTo(w*.29f, h*.43f); lineTo(w*.5f, 0f)
                lineTo(w*.71f, h*.43f); lineTo(w, h*.18f); lineTo(w*.86f, h*.9f)
                lineTo(w*.14f, h*.9f); close()
            }, Color(0xFFEB9B17))
            drawCircle(Color.White, h*.1f, Offset(w*.5f, h*.55f))
        }
        Box(contentAlignment = Alignment.BottomCenter) {
            key(entry.photo) {
                CatImage(entry.photo, Modifier.padding(bottom = 10.dp).size(if (first) 76.dp else 62.dp)
                    .border(3.dp, metal, CircleShape).padding(4.dp).clip(CircleShape))
            }
            Text(entry.rank.toString(), Modifier.background(metal, CircleShape).padding(horizontal = 9.dp, vertical = 1.dp),
                color = Color(0xFF293443), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(5.dp))
        Text(entry.name, color = colors.onSurface, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(entry.votes?.let { "$it 票" } ?: "—", style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        RankVote(entry, true)
    }
}
