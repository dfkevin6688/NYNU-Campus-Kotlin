@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package cn.nynu.campusdemo.feature.library

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.nynu.campusdemo.feature.library.ReadingHero
import cn.nynu.campusdemo.feature.library.ReadingCard
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.openService
import cn.nynu.campusdemo.show

internal fun openCataloguePersonal(context: Context) {
    context.openService("library","personal")
}

private const val catalogueSearchGlyph = "M10.5 3.5A7 7 0 1 0 10.5 17.5A7 7 0 1 0 10.5 3.5M16 16L21 21"

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun CatalogueScreen(controller: CatalogueController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf(state.query.keyword) }
    var chooseLocation by remember { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(state.query.sort) }
    var years by rememberSaveable { mutableIntStateOf(state.query.years) }
    var code by rememberSaveable { mutableStateOf(state.query.location) }
    var branch by rememberSaveable { mutableStateOf(state.locationName) }
    val focus = LocalFocusManager.current
    BackHandler(enabled = state.book != null) { controller.back() }
    state.book?.let {
        BookDetail(it, state, controller::copies)
        return
    }
    fun submit() {
        if (input.isBlank()) return
        focus.clearFocus()
        controller.search(BookQuery(input.trim(), sort, years, code), branch)
    }
    val sorts = listOf("relevance" to "相关度", "publishYear" to "出版年", "title" to "题名")
    val order = sorts.indexOfFirst { it.first == sort }.coerceAtLeast(0)
    val result = state.results
    LaunchedEffect(state.query) {
        if (list.firstVisibleItemIndex > 0 && result == null) list.scrollToItem(0)
    }
    // Infinite scroll: when the last few rows become visible, fetch the next page automatically.
    val nearEnd by remember {
        derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, state.pending, result?.rows?.size, result?.more) {
        if (nearEnd && result?.more == true && !state.pending && state.problem.isBlank()) controller.more()
    }
    LazyColumn(Modifier.fillMaxWidth(), state = list, contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (result == null && !state.pending && state.problem.isBlank()) item {
            ReadingHero(personal = false)
        }
        stickyHeader {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(256) },
                    modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = .18f),
                    ),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    leadingIcon = { Mark(catalogueSearchGlyph, size = 20.dp) },
                    placeholder = {
                        Text("书名、作者或 ISBN", maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (input.isNotEmpty()) {
                                IconButton(onClick = { input = "" },
                                    modifier = Modifier.size(48.dp).semantics { contentDescription = "清空搜索内容" }) {
                                    Mark("M6 6L18 18M18 6L6 18", size = 17.dp)
                                }
                            }
                            TextButton(::submit, enabled = input.isNotBlank(),
                                modifier = Modifier.heightIn(min = 48.dp)) { Text("检索") }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                )
            }
        }
        item {
            Row(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CatalogueFilter(branch.ifBlank { "全部馆藏地" }, Modifier.weight(1f),
                    active = code.isNotEmpty()) { controller.locations(); chooseLocation = true }
                CatalogueFilter(if (years == 0) "全部年份" else "近 $years 年", Modifier.weight(1f),
                    active = years != 0) { years = when (years) { 0 -> 5; 5 -> 10; else -> 0 }; submit() }
                CatalogueFilter(sorts[order].second, Modifier.weight(1f), active = order != 0) {
                    sort = sorts[(order + 1) % sorts.size].first
                    submit()
                }
            }
        }
        if (state.cached) item {
            Text("上次检索结果，馆藏状态以实时查询为准",
                Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (result != null) {
            item(key = "catalogue-results-heading") {
                Row(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("检索结果", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface)
                    Text("共 ${result.total} 条", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(result.rows.size) { i ->
                val row = result.rows[i]
                val verifiedStock = state.confirmedStock[row.optString("recordId")]
                val item = JSONObject().put("title", row.optString("title", "")).put("author", row.optString("author",""))
                    .put("publisher", row.optString("publisher","")).put("year", row.optString("publishYear",""))
                    .put("stock", verifiedStock ?: row.opt("onShelfCountI")).put("stockSnapshot", verifiedStock == null)
                    .put("action", "open")
                    .put("cover", row.optString("duxiuImageUrl", ""))
                BookRow(item) { controller.open(row) }
            }
            if (result.rows.isEmpty() && !state.pending && state.problem.isBlank()) item {
                Text("未找到相关图书", Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (state.pending) item {
            LinearProgressIndicator(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp))
        }
        if (state.problem.isNotEmpty()) item {
            Text(state.problem, Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.error)
        }
        if (result?.more == true && !state.pending) item {
            OutlinedButton(controller::more) { Text("加载更多 · 已显示 ${result.rows.size} 条") }
        }
    }
    if (chooseLocation) {
        AlertDialog(onDismissRequest = { chooseLocation = false }, title = { Text("馆藏地") },
            confirmButton = { TextButton({ chooseLocation = false }) { Text("取消") } },
            text = {
                val choices = listOf(LibraryLocation("", "全部馆藏地")) + state.locations.orEmpty()
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    if (state.loadingLocations) item { LinearProgressIndicator() }
                    if (state.locationError) item { TextButton(controller::locations) { Text("加载失败，重新获取") } }
                    items(choices.size) { index ->
                        val place = choices[index]
                        TextButton({
                            code = place.code
                            branch = place.name
                            chooseLocation = false
                            submit()
                        }, Modifier.fillMaxWidth()) { Text(place.name) }
                    }
                }
            })
    }
}

@Composable
private fun CatalogueFilter(label: String, modifier: Modifier, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) colors.primary.copy(alpha = .10f) else colors.surface,
            contentColor = if (active) colors.primary else colors.onSurfaceVariant,
        ),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = if (active) .32f else .12f)),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun BookDetail(book: JSONObject, state: CatalogueState, more: () -> Unit) {
    val context = LocalContext.current
    fun field(key: String) = when (val value = book.opt(key)) {
        is JSONArray -> (0 until value.length()).joinToString(" / ") { value.optString(it) }
        else -> book.optString(key, "")
    }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            ReadingCard {
                val cover = field("duxiuImageUrl")
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                // 封面在左、书目信息在右，避免封面单独占一行留下大片空白。
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top) {
                    BookCover(cover, field("title"), width = 92.dp, height = 130.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(field("title").ifBlank { "未命名" }, style = MaterialTheme.typography.titleLarge)
                        val author = field("author")
                        if (author.isNotBlank()) Text(author, style = MaterialTheme.typography.bodyMedium)
                        val publish = listOf(field("publisher"), field("publishYear"))
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        if (publish.isNotBlank()) Text(publish, style = MaterialTheme.typography.bodySmall, color = muted)
                        val isbn = field("isbns").ifBlank { field("isbn") }
                        if (isbn.isNotBlank()) Text("ISBN $isbn", style = MaterialTheme.typography.bodySmall, color = muted)
                        val classification = field("chiClassNo")
                        if (classification.isNotBlank())
                            Text("中图分类 $classification", style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
                Text("馆藏分布", style = MaterialTheme.typography.titleMedium)
                if (state.holdings?.rows?.isEmpty() == true) Text("未查到馆藏副本")
            }
        }
        items(state.groups.size, key = { index ->
            val g = state.groups[index]
            "${g.location.length}:${g.location}${g.callNo}"
        }) { index ->
            val group = state.groups[index]
            var expanded by rememberSaveable { mutableStateOf(false) }
            ReadingCard {
                Text(group.location.ifBlank { "馆藏地未提供" }, style = MaterialTheme.typography.titleMedium)
                if (group.callNo.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("索书号  ${group.callNo}", Modifier.weight(1f))
                    TextButton({
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("索书号", group.callNo))
                        if (android.os.Build.VERSION.SDK_INT < 33)
                            Toast.makeText(context, "索书号已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制") }
                }
                Text("在架可借 ${group.available} 册 · 已借出 ${group.loaned} 册")
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "查看 ${group.copies.size} 册状态") }
                if (expanded) {
                    val orderedCopies = remember(group) { group.copiesAvailableFirst() }
                    Column(Modifier.fillMaxWidth()) {
                        orderedCopies.forEachIndexed { index, copy ->
                            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                            CatalogueCopyStatus(copy)
                        }
                    }
                }
            }
        }
        if (state.loadingCopies) item { LinearProgressIndicator() }
        else if (state.copiesError || state.holdings?.more == true) item {
            OutlinedButton(more) { Text(if (state.copiesError) "馆藏加载失败，重试" else "更多馆藏") }
        }
        item {
            ReadingCard {
                Text("书目信息", style = MaterialTheme.typography.titleMedium)
                val fields = listOf("ISBN" to field("isbns").ifBlank { field("isbn") },
                    "中图分类" to field("chiClassNo"), "主题" to field("subjectWord"), "定价" to field("price"),
                    "页数" to field("pagesNum").ifBlank { field("bookPage") })
                for ((name,value) in fields) if (value.isNotBlank()) Text("$name  $value")
                val summary = field("adstract").ifBlank { field("abstract") }
                if (summary.isNotBlank()) Text(summary)
            }
        }
    }
}


@Composable
private fun CatalogueCopyStatus(copy: ShelfCopy) {
    val colors = MaterialTheme.colorScheme
    val due = copy.dueDate
    val status: @Composable () -> Unit = {
        Surface(shape = RoundedCornerShape(8.dp),
            color = if (copy.kind == "available") colors.primaryContainer else colors.surfaceContainer,
            contentColor = if (copy.kind == "available") colors.onPrimaryContainer else colors.onSurfaceVariant) {
            Text(copy.label, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(3.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            status()
            if (due != null) {
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        append("应还日期 ")
                        pushStyle(androidx.compose.ui.text.SpanStyle(color = colors.primary, fontWeight = FontWeight.Bold))
                        append(due)
                        pop()
                    },
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                )
            }
        }
        if (due == null && copy.note.isNotBlank()) Text(copy.note, style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
    }
}
