package cn.nynu.campusdemo.feature.academic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.json.JSONObject
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.RoomStore
import cn.nynu.campusdemo.feature.home.Scene

internal data class FitnessToolbarAction(
    val label: String,
    val enabled: Boolean,
    val onClick: () -> Unit,
)

/**
 * In-memory fitness results for the current page session. Persistence across page exits and
 * app restarts is handled by [FitnessGradesCache]; this holder only keeps results visible
 * while the page stays open.
 */
internal class FitnessWindowResult(currentYear: Int) {
    private val snapshots = mutableMapOf<Int, FitnessResult>()
    var year by mutableIntStateOf(currentYear)
        private set

    fun selectYear(selected: Int) {
        if (year == selected) return
        year = selected
    }

    fun recent(): FitnessResult? = recent(year)

    fun recent(selectedYear: Int): FitnessResult? = snapshots[selectedYear]

    fun records(years: List<Int>): Map<Int, FitnessResult> = buildMap {
        years.distinct().forEach { selectedYear -> recent(selectedYear)?.let { put(selectedYear, it) } }
    }

    /** Seeds results loaded from disk without replacing fresher results already in memory. */
    fun seed(results: Map<Int, FitnessResult>) {
        for ((selectedYear, result) in results) {
            if (result !is FitnessResult.Failure) snapshots.putIfAbsent(selectedYear, result)
        }
    }

    fun record(result: FitnessResult) = record(year, result)

    fun record(selectedYear: Int, result: FitnessResult) {
        check(result !is FitnessResult.Failure)
        snapshots[selectedYear] = result
    }

    fun clear() { snapshots.clear() }
}

internal class FitnessGradesHost(
    owner: String,
    private val window: FitnessWindowResult,
    private val selected: () -> Boolean,
    private val readBlock: () -> FitnessResult.Failure?,
) {
    private var active = false
    private val fence = FitnessRequestFence(owner) { active && selected() }
    private var years = listOf(window.year)
    private var pendingYears = mutableListOf<Int>()
    private var failedYear: Int? = null
    val year get() = years.lastOrNull() ?: window.year
    var content by mutableStateOf(window.recent())
        private set
    var results by mutableStateOf(window.records(years))
        private set
    var failure by mutableStateOf<FitnessResult.Failure?>(null)
        private set
    var request by mutableStateOf<FitnessRequestFence.Request?>(null)
        private set

    fun setYears(selectedYears: List<Int>) {
        val next = selectedYears.distinct().sorted()
        if (next.isEmpty() || years == next) return
        cancelRequest()
        pendingYears.clear()
        years = next
        window.selectYear(next.last())
        content = window.recent()
        results = window.records(years)
        failure = null
        failedYear = null
        if (active) queueMissingYears()
    }

    fun selectYear(selectedYear: Int) {
        setYears(listOf(selectedYear))
    }

    fun refresh() {
        if (request != null) return
        failure = null
        failedYear = null
        pendingYears = years.toMutableList()
        startNext()
    }

    fun verifyWithSchool() {
        if (failure != FitnessResult.Failure.Login) return
        pendingYears = mutableListOf(failedYear ?: year)
        failure = null
        startNext(allowSchoolVerification = true)
    }

    private fun queueMissingYears() {
        if (blocked() || request != null) return
        pendingYears = years.filter { window.recent(it) == null }.toMutableList()
        startNext()
    }

    private fun startNext(allowSchoolVerification: Boolean = false) {
        if (!active || !selected() || request != null || blocked()) return
        if (!allowSchoolVerification && failure?.requiresSchoolAccount == true) return
        val nextYear = pendingYears.firstOrNull() ?: return
        pendingYears.removeAt(0)
        failedYear = nextYear
        request = fence.start(nextYear, allowSchoolVerification)
    }

    fun resume() {
        active = true
        if (blocked() || request != null) return
        content = window.recent()
        results = window.records(years)
        pendingYears = years.filter { window.recent(it) == null }.toMutableList()
        startNext()
    }

    fun pause() {
        active = false
        pendingYears.clear()
        cancelRequest()
    }

    fun cancelRead() {
        pendingYears.clear()
        cancelRequest()
        clearContent()
        failure = FitnessResult.Failure.Cancelled
    }

    fun invalidate(block: FitnessResult.Failure) {
        pendingYears.clear()
        cancelRequest()
        clearContent()
        failure = block
    }

    /** Returns true when the reply belonged to the active request and was applied to the host. */
    fun finish(started: FitnessRequestFence.Request, reply: FitnessResult): Boolean {
        if (!fence.permits(started)) return false
        cancelRequest()
        if (reply is FitnessResult.Failure && reply.invalidatesFitnessResult) clearContent()
        if (blocked()) return false
        if (reply is FitnessResult.Failure) {
            failure = reply
            failedYear = started.year
            pendingYears.clear()
            return true
        }
        window.record(started.year, reply)
        results = window.records(years)
        if (started.year == year) content = reply
        failure = null
        if (pendingYears.isNotEmpty()) startNext()
        return true
    }

    private fun blocked(): Boolean {
        val block = readBlock() ?: return false
        if (block.invalidatesFitnessResult) clearContent()
        failure = block
        return true
    }

    private fun clearContent() {
        window.clear()
        content = null
        results = emptyMap()
    }

    private fun cancelRequest() {
        fence.clear()
        request = null
    }
}

@Composable
internal fun ColumnScope.FitnessGrades(
    owner: String,
    window: FitnessWindowResult,
    currentYear: Int,
    selected: () -> Boolean,
    readBlock: () -> FitnessResult.Failure?,
    refreshSchoolAccount: () -> Unit,
    preview: (suspend (Int) -> FitnessResult)?,
    publishToolbarAction: (FitnessToolbarAction?) -> Unit,
    verifiedAdmissionYear: Int? = null,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestSelected by rememberUpdatedState(selected)
    val latestReadBlock by rememberUpdatedState(readBlock)
    val admissionYear = rememberFitnessAdmissionYear(owner, verifiedAdmissionYear)
    val queryYears = remember(currentYear, admissionYear) { fitnessQueryYears(currentYear, admissionYear) }
    val host = remember(owner, window, preview) {
        FitnessGradesHost(owner, window, { latestSelected() }, { latestReadBlock() })
    }
    val appContext = LocalContext.current.applicationContext
    val cache = remember(appContext, owner) { FitnessGradesCache(appContext) }
    var cacheLoaded by remember(host, cache) { mutableStateOf(false) }
    // Show the saved scores first; the school is only queried for years that have no cache yet
    // or when the user explicitly taps refresh.
    LaunchedEffect(host, cache) {
        val stored = withContext(Dispatchers.IO) {
            runCatching { cache.load(owner) }.getOrDefault(emptyMap())
        }
        window.seed(stored)
        cacheLoaded = true
    }
    SideEffect { host.setYears(queryYears) }
    DisposableEffect(host) { onDispose { host.pause() } }
    LaunchedEffect(host, lifecycle, cacheLoaded) {
        if (!cacheLoaded) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            host.resume()
            try {
                awaitCancellation()
            } finally {
                host.pause()
            }
        }
    }

    val accountBlock = readBlock()?.takeIf { it.invalidatesFitnessResult }
    LaunchedEffect(host, accountBlock) { accountBlock?.let(host::invalidate) }
    val request = host.request.takeUnless { accountBlock != null }
    val loading = request != null
    val browser = remember(request, preview) {
        if (request != null && preview == null) FitnessOfficialBrowser(request.allowSchoolVerification) else null
    }
    LaunchedEffect(host, request, browser) {
        if (request == null) return@LaunchedEffect
        val reply = try {
            latestReadBlock() ?: if (preview != null) preview(request.year)
            else requireNotNull(browser).read(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            FitnessResult.Failure.Format
        }
        val accepted = host.finish(request, reply)
        if (accepted) {
            // Keep the durable cache in step with accepted replies. NonCancellable makes sure a
            // follow-up year request cannot cancel the write mid-flight.
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    if (reply is FitnessResult.Failure) {
                        if (reply.invalidatesFitnessResult) cache.clear(owner)
                    } else {
                        cache.save(owner, request.year, reply)
                    }
                }
            }
        }
    }
    val results = host.results.takeUnless { accountBlock != null }.orEmpty()
    val failure = accountBlock ?: host.failure
    val showingVerification = browser?.showingVerification == true
    val toolbarAction = remember(host, loading, showingVerification, accountBlock, failure, host.results.size) {
        when {
            loading -> FitnessToolbarAction(
                if (showingVerification) "取消验证" else "取消查询", true, host::cancelRead,
            )
            failure?.requiresSchoolAccount == true -> FitnessToolbarAction("刷新校园登录", true, refreshSchoolAccount)
            else -> FitnessToolbarAction(
                if (failure != null) "重试" else "刷新",
                accountBlock == null && (host.results.isNotEmpty() || failure != null),
                host::refresh,
            )
        }
    }
    SideEffect { publishToolbarAction(toolbarAction) }
    DisposableEffect(host, publishToolbarAction) {
        onDispose { publishToolbarAction(null) }
    }
    val scoreRows = results.entries.sortedByDescending { it.key }
        .mapNotNull { (recordYear, yearResult) -> (yearResult as? FitnessResult.Scores)?.let { recordYear to it } }
    var expandedYears by rememberSaveable(owner) { mutableStateOf<List<Int>>(arrayListOf()) }
    val scroll = rememberLazyListState()
    Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f)) {
        if (showingVerification) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("学校统一认证 · 校方额外验证", style = MaterialTheme.typography.titleSmall)
                Text(FitnessBrowserRules.SCHOOL, Modifier.padding(bottom = 8.dp), color = academicMuted(),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (results.isNotEmpty() && (loading || failure != null)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (loading) {
                    Text("正在刷新体测成绩", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (failure != null) {
                    Text(failure.detail(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (!showingVerification) LazyColumn(
                Modifier.fillMaxSize(),
                state = scroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "fitness-cover") {
                    AcademicCover(Scene.Library, "体测成绩", "${scoreRows.size} 个学年", Glyph.chart)
                }
                if (cacheLoaded && results.isEmpty() && failure == null) {
                    item(key = "fitness-progress") {
                        AcademicPanel(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            Text("正在查询历年体测成绩")
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                if (results.isEmpty() && failure != null) item(key = "fitness-error") {
                    AcademicEmpty(Glyph.chart, "体测成绩查询未完成", failure.detail())
                    if (failure == FitnessResult.Failure.Login) {
                        TextButton(onClick = host::verifyWithSchool,
                            enabled = readBlock() == null) { Text("打开校方额外验证") }
                    }
                }
                for ((recordYear, scores) in scoreRows) {
                    val expanded = recordYear in expandedYears
                    item(key = "fitness-head-$recordYear") {
                        Box(academicListMotion()) {
                            AcademicTermSummary(
                                title = fitnessGradeYearTitle(recordYear, admissionYear),
                                metrics = fitnessSummaryMetrics(scores),
                                expanded = expanded,
                                metricColors = mapOf(
                                    "总分" to (fitnessTotalScoreColor(scores.total, scores.grade)
                                        ?: MaterialTheme.colorScheme.primary),
                                ),
                            ) {
                                scroll.retainAcademicViewport()
                                expandedYears = ArrayList(expandedYears).apply {
                                    if (!remove(recordYear)) add(recordYear)
                                }
                            }
                        }
                    }
                    if (expanded) {
                        if (scores.incomplete) item(key = "fitness-incomplete-$recordYear") {
                            Box(academicListMotion()) {
                                Text("有项目尚未完成，校方暂未给出总分。",
                                    Modifier.padding(horizontal = 4.dp),
                                    style = MaterialTheme.typography.bodySmall, color = academicMuted())
                            }
                        }
                        itemsIndexed(scores.items, key = { index, _ -> "fitness-item-$recordYear-$index" }) { _, item ->
                            Box(academicListMotion()) { FitnessItemCard(item, scores.incomplete) }
                        }
                    }
                }
                if (results.isNotEmpty() && scoreRows.isEmpty() && failure == null) item(key = "fitness-empty") {
                    AcademicEmpty(Glyph.chart, "暂无体测成绩", "校方暂未返回可展示的体测记录。")
                }
            }
            if (browser != null) key(browser) {
                AndroidView(
                    factory = browser::create,
                    modifier = if (showingVerification) Modifier.matchParentSize()
                    else Modifier.size(1.dp).alpha(0f),
                    onRelease = browser::release,
                    update = { browser.display(it, showingVerification) },
                )
            }
        }
    }
}

@Composable
private fun rememberFitnessAdmissionYear(owner: String, explicit: Int?): Int? {
    val context = LocalContext.current.applicationContext
    var admissionYear by remember(owner, explicit) { mutableStateOf(explicit) }
    LaunchedEffect(owner, explicit) {
        if (explicit != null) {
            admissionYear = explicit
            return@LaunchedEffect
        }
        admissionYear = withContext(Dispatchers.IO) {
            runCatching {
                RoomStore(context).planCache(owner)?.let { fitnessAdmissionYearFromCachedPlan(it.payload) }
            }.getOrNull()
        }
    }
    return admissionYear
}

internal fun fitnessAdmissionYearFromCachedPlan(payload: String): Int? = runCatching {
    parsePlan(JSONObject(payload)).year
}.getOrNull()

internal fun fitnessSummaryMetrics(result: FitnessResult.Scores): List<Pair<String, String>> {
    val total = if (result.incomplete) "缺项" else result.total ?: "暂无成绩"
    return listOf(
        total to "总分",
        (result.grade ?: "—") to "等级",
        result.items.count { it.hasResult }.toString() to "已评项目",
    )
}

// Same card geometry as the history grade rows: 17dp corners, 13x12 padding, 52dp score pill.
@Composable
private fun FitnessItemCard(item: FitnessItem, incomplete: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    val detail = fitnessVisibleItemDetail(item.measurement, item.grade)
    val scoreText = item.score ?: when {
        item.hasResult -> "暂无分数"
        incomplete -> "缺项"
        else -> "暂无成绩"
    }
    val scoreColor = if (item.score == null && item.grade.isNullOrBlank()) null
        else fitnessGradeColor(item.grade) ?: fitnessResultColorToken(item.measurement, item.grade)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface)
            .padding(horizontal = 13.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.name, color = colors.onSurface, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge)
                if (detail.isNotEmpty()) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = academicMuted())
                }
            }
            Text(
                scoreText,
                Modifier.widthIn(min = 52.dp).background(academicTint(.08f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 7.dp, vertical = 7.dp),
                textAlign = TextAlign.Center,
                color = scoreColor ?: colors.primary,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

internal fun fitnessQueryYears(currentYear: Int, admissionYear: Int?): List<Int> {
    if (currentYear !in 2000..2100) return emptyList()
    val firstYear = admissionYear?.takeIf { it in 2000..currentYear } ?: currentYear
    return (firstYear..currentYear).toList().takeLast(8)
}

internal fun fitnessGradeYearTitle(testYear: Int, verifiedAdmissionYear: Int?): String {
    val grade = verifiedAdmissionYear
        ?.takeIf { it in 2000..2100 && testYear in 2000..2100 }
        ?.let { testYear - it + 1 }
        ?.takeIf { it in 1..8 }
        ?: return "$testYear 年"
    val gradeNumber = listOf("一", "二", "三", "四", "五", "六", "七", "八")[grade - 1]
    return "大$gradeNumber · $testYear 年"
}

internal fun fitnessTotalScoreColor(total: String?, grade: String?): Color? {
    val statusColor = fitnessGradeColor(grade)
    if (statusColor != null) return statusColor
    val score = total?.toBigDecimalOrNull() ?: return null
    if (score < java.math.BigDecimal.ZERO || score > java.math.BigDecimal("100")) return null
    return if (score >= java.math.BigDecimal("60")) Color(0xFF248565) else Color(0xFFD34D55)
}

private fun fitnessGradeColor(grade: String?): Color? {
    val normalized = grade?.filterNot(Char::isWhitespace)?.lowercase() ?: return null
    return when {
        normalized.contains("不及格") || normalized.contains("不合格") -> Color(0xFFD34D55)
        normalized.contains("及格") || normalized.contains("合格") ||
            normalized.contains("良好") || normalized.contains("优秀") -> Color(0xFF248565)
        else -> null
    }
}

internal fun fitnessVisibleItemDetail(measurement: String?, grade: String?): String =
    listOfNotNull(measurement, grade)
        .flatMap { value -> value.split('·').map(String::trim) }
        .filter { it.isNotEmpty() && it.lowercase() !in setOf("green", "red") }
        .distinct()
        .joinToString(" · ")

private fun fitnessResultColorToken(measurement: String?, grade: String?): Color? =
    when (listOfNotNull(measurement, grade)
        .flatMap { value -> value.split('·').map { it.trim().lowercase() } }
        .firstOrNull { it in setOf("green", "red") }) {
        "green" -> Color(0xFF248565)
        "red" -> Color(0xFFD34D55)
        else -> null
    }

private fun FitnessResult.Failure.detail(): String = when (this) {
    FitnessResult.Failure.Network -> "请检查网络连接，再点「重试」。"
    FitnessResult.Failure.Login -> "请先刷新校园登录，再返回体测成绩。若体育系统仍要求验证，可打开学校统一认证的官方页面继续。"
    FitnessResult.Failure.CampusLogin -> "校园登录已失效或尚未完成。请刷新校园登录，然后返回体测成绩。"
    FitnessResult.Failure.DifferentStudent -> "校方返回的学号与当前校园账号不一致。请退出并重新登录南师一览，再使用同一账号完成统一认证。"
    FitnessResult.Failure.UnverifiedStudent -> "校方未返回可核对的学号。请重试，或前往师院智慧体育查看。"
    FitnessResult.Failure.Format -> "暂时无法识别校方返回的成绩。请稍后重试，或前往师院智慧体育查看。"
    FitnessResult.Failure.BlockedPage -> "认证页面地址或证书无法验证。请重试，或直接前往师院智慧体育查看。"
    FitnessResult.Failure.Cancelled -> "已取消查询。点「重试」可重新查询。"
    FitnessResult.Failure.PageTimeout -> "校方认证页面加载超时。请检查网络连接，再点「重试」。"
    FitnessResult.Failure.UnexpectedPage -> "校方认证未返回预期的体测首页。请重试，或前往师院智慧体育查看。"
    FitnessResult.Failure.SchoolSync -> "教务同步正在进行。同步结束后，点「重试」查询体测成绩。"
    FitnessResult.Failure.Unavailable -> "当前校园账号不可用。请返回并确认登录状态后重试。"
    FitnessResult.Failure.WebViewUnavailable -> "系统网页组件无法打开。请检查 Android System WebView 后重新进入体测成绩。"
}
