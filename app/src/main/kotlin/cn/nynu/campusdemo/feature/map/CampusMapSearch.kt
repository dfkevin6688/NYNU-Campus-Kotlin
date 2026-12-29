package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.show

internal const val mapSearchLimit = 24

@Composable
internal fun CampusSearchOverlay(
    state: CampusMapUiState,
    vm: CampusMapViewModel,
    suggestionsScroll: LazyListState,
    resultsScroll: LazyListState,
) {
    val colors = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Reopening a result list keeps the content visible. The field is always available to resume editing.
    LaunchedEffect(Unit) {
        if (state.query.isBlank()) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    val choose: (PlaceHit) -> Unit = { hit ->
        keyboard?.hide()
        vm.chooseHit(hit)
    }
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                color = colors.surface, shape = RoundedCornerShape(24.dp), shadowElevation = 2.dp,
            ) {
                Row(
                    Modifier.padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { keyboard?.hide(); vm.closeSearch() },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" },
                    ) { Mark(mapBackIcon, 21.dp, colors.onSurface) }
                    TextField(
                        value = state.query,
                        onValueChange = vm::setQuery,
                        modifier = Modifier.weight(1f).focusRequester(focusRequester)
                            .semantics { contentDescription = "搜索校园地点" },
                        placeholder = { Text("搜楼名、教室或地点", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surface,
                            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    )
                    if (state.query.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                vm.setQuery("")
                                focusRequester.requestFocus()
                                keyboard?.show()
                            },
                            modifier = Modifier.size(48.dp).semantics { contentDescription = "清空输入" },
                        ) { Mark(mapCloseIcon, 18.dp, colors.onSurfaceVariant) }
                    } else {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            Mark(mapSearchIcon, 18.dp, colors.primary)
                        }
                    }
                }
            }
            if (state.query.isBlank()) {
                SearchSuggestions(state, vm, suggestionsScroll, choose)
            } else {
                val onRoute: ((PlaceHit) -> Unit)? = if (state.navPrototypeEnabled) {
                    { hit -> keyboard?.hide(); vm.setNavEndForHit(hit) }
                } else null
                SearchResults(state, resultsScroll, choose, onRoute)
            }
        }
    }
}

@Composable
private fun SearchSuggestions(
    state: CampusMapUiState,
    vm: CampusMapViewModel,
    scroll: LazyListState,
    choose: (PlaceHit) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val manifest = state.manifest ?: return
    val buildings = state.outdoor?.buildings.orEmpty()
    val shortcuts = remember(state.outdoor, state.points) {
        state.outdoor?.let { mapBrowseCategories(it, state.points) }?.take(8).orEmpty()
    }
    val featured = remember(manifest, buildings) {
        buildings.asSequence().filter { it.name.isNotBlank() && manifest.buildingById[it.pkg]?.floors?.isNotEmpty() == true }
            .filter { it.category in setOf("library", "teaching") }
            .distinctBy { it.category to it.zone }.take(6)
            .map { b ->
                PlaceHit.OutdoorHit(b, b.name, listOf(manifest.zoneName(b.zone), "可查看楼层")
                    .filter(String::isNotBlank).joinToString(" · "))
            }.toList()
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = scroll,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (state.searchHistory.isNotEmpty()) item(key = "history") { SearchHistorySection(state.searchHistory, vm) }
        if (shortcuts.isNotEmpty()) item(key = "categories") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SearchSection("常用分类")
                shortcuts.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { category ->
                            MapCategoryTile(category.title, category.icon, onClick = {
                                keyboard?.hide()
                                vm.openBrowseCategory(category)
                            }, modifier = Modifier.weight(1f))
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (featured.isNotEmpty()) {
            item(key = "featured") { SearchSection("常用地点") }
            items(featured, key = { it.building.id }) { hit ->
                MapPlaceRow(hit.title, hit.subtitle, hit.mapIcon(), onClick = { choose(hit) })
            }
        }
    }
}

@Composable
private fun SearchHistorySection(entries: List<String>, vm: CampusMapViewModel) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SearchSection("最近搜索") }
            TextButton(onClick = vm::clearSearchHistory, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("清除记录")
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(entries, key = { it }) { query ->
                Surface(shape = RoundedCornerShape(14.dp), color = colors.secondaryContainer) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.heightIn(min = 48.dp).widthIn(max = 180.dp)
                                .clickable(role = Role.Button) { vm.applyHistoryQuery(query) }.padding(start = 12.dp, end = 4.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(query, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(
                            onClick = { vm.removeHistoryQuery(query) },
                            modifier = Modifier.size(48.dp).semantics { contentDescription = "移除最近搜索 $query" },
                        ) { Mark(mapCloseIcon, 15.dp, colors.onSecondaryContainer) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResults(
    state: CampusMapUiState,
    scroll: LazyListState,
    choose: (PlaceHit) -> Unit,
    onRoute: ((PlaceHit) -> Unit)?,
) {
    val r = state.searchResults
    val query = state.query
    if (state.searchPending) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .semantics { contentDescription = "正在搜索校园地点" })
        return
    }
    if (r.isEmpty) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("没有找到「${query.trim()}」", style = MaterialTheme.typography.titleMedium)
            Text(
                "试试完整楼名、别名或房号。",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(), state = scroll,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val buildings = r.buildings.take(mapSearchLimit).map { "b-${it.building.id}" to it } +
            r.otherBuildings.take(mapSearchLimit).map { "ob-${it.building.id}" to it }
        searchRows("楼栋", buildings, query, choose, onRoute, r.buildings.size > mapSearchLimit || r.otherBuildings.size > mapSearchLimit, limit = 2 * mapSearchLimit)
        searchRows("教室", r.rooms.map { "r-${it.building.id}-${it.level}-${it.roomKey.ifBlank { it.roomName }}" to it },
            query, choose, onRoute, r.rooms.size > mapSearchLimit)
        searchRows("公共点位与校园服务", r.points.map { "p-${it.point.id}" to it },
            query, choose, onRoute, r.points.size > mapSearchLimit)
    }
}

private fun LazyListScope.searchRows(
    title: String, hits: List<Pair<String, PlaceHit>>, query: String, choose: (PlaceHit) -> Unit,
    onRoute: ((PlaceHit) -> Unit)?, truncated: Boolean, limit: Int = mapSearchLimit,
) {
    if (hits.isEmpty()) return
    val visible = hits.take(limit)
    item(key = title) {
        SearchSection(if (truncated || hits.size > visible.size) "$title · 前 ${visible.size} 条，可缩小关键词" else "$title · ${visible.size}")
    }
    items(visible, key = { it.first }) { (_, hit) ->
        MapPlaceRow(
            hit.title, hit.subtitle, hit.mapIcon(), onClick = { choose(hit) }, query = query,
            action = onRoute?.let { route ->
                {
                    TextButton(
                        onClick = { route(hit) }, contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "到这里 ${hit.title}" },
                    ) { Text("到这里", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                }
            },
        )
    }
}

@Composable
private fun SearchSection(title: String) {
    Text(
        title, Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
