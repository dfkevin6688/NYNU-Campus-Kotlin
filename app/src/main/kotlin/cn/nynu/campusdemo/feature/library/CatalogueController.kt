package cn.nynu.campusdemo.feature.library

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import cn.nynu.campusdemo.core.request.RequestRevision
import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.core.model.campusZone

internal data class LibraryLocation(val code: String, val name: String)
internal data class CatalogueState(
    val query: BookQuery = BookQuery(""),
    val results: CataloguePage? = null,
    val pending: Boolean = false,
    val problem: String = "",
    val cached: Boolean = false,
    val locations: List<LibraryLocation>? = null,
    val loadingLocations: Boolean = false,
    val locationError: Boolean = false,
    val locationName: String = "",
    val book: JSONObject? = null,
    val holdings: CataloguePage? = null,
    val groups: List<ShelfGroup> = emptyList(),
    val loadingCopies: Boolean = false,
    val copiesError: Boolean = false,
    val confirmedStock: Map<String, Int> = emptyMap(),
)

internal enum class CatalogueAccess(val privateLinks: Boolean) {
    Member(true), Guest(false);

    fun controller(scope: CoroutineScope, load: () -> String?, save: (String) -> Unit,
        fetch: suspend (String, JSONObject) -> JSONObject): CatalogueController =
        when (this) {
            Member -> CatalogueController(scope, load(), save, fetch)
            Guest -> CatalogueController(scope, null, null, fetch)
        }
}

internal class CatalogueViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs by lazy { app.services() }
    private fun newController(access: CatalogueAccess): CatalogueController {
        val client = CatalogueClient(CatalogueHttp::request)
        return access.controller(viewModelScope, { prefs.getString("catalogue", null) },
            { data -> prefs.edit { putString("catalogue", data) } },
            { op, body -> CatalogueHttp.queryCancellable(client, op, body.toString()) })
    }
    private val member by lazy { newController(CatalogueAccess.Member) }
    private val guest by lazy { newController(CatalogueAccess.Guest) }
    fun controller(access: CatalogueAccess) = if (access == CatalogueAccess.Guest) guest else member
}

// All transitions run on Main. Network calls are injected so obsolete replies can be tested.
internal class CatalogueController(
    private val scope: CoroutineScope,
    cache: String?,
    private val save: ((String) -> Unit)?,
    private val fetch: suspend (String, JSONObject) -> JSONObject
) {
    private val mutable = MutableStateFlow(restore(cache))
    val state = mutable.asStateFlow()
    private var current: CatalogueState
        get() = mutable.value
        set(value) { mutable.value = value }
    private var searchJob: Job? = null
    private var copiesJob: Job? = null
    private val searchRevision = RequestRevision()
    private val selectionRevision = RequestRevision()
    private val locationRevision = RequestRevision()

    init {
        val cached = current.results
        if (cached != null) scope.launch {
            enrichCovers(cached)?.let { covered ->
                if (searchRevision.current == 0L && current.results === cached) withCovers(covered)
            }
        }
    }

    private val cachedFields = arrayOf("title","recordId","author","publishYear","publisher","physicalCount",
        "onShelfCountI","isbn","isbns","chiClassNo","subjectWord","price","pagesNum","bookPage",
        "adstract","abstract")

    private fun restore(raw: String?): CatalogueState = runCatching {
        if (raw.isNullOrEmpty() || raw.length > 256_000) return CatalogueState()
        val obj = JSONObject(raw)
        val query = BookQuery(obj.getString("q"), obj.getString("sort"), obj.getInt("years"), obj.getString("location"))
        query.request(1, LocalDate.now(campusZone).year)
        val page = obj.getInt("page")
        val books = obj.getJSONArray("books")
        val total = obj.getInt("total")
        val more = obj.getBoolean("more")
        require(validPublicCachePage(page, books.length(), total, more))
        val rows = List(books.length()) { books.getJSONObject(it) }
        val results = CataloguePage(rows, total, page, more)
        CatalogueState(query, results, cached = true, locationName = obj.optString("locationName"))
    }.getOrDefault(CatalogueState())

    private fun rememberPage(page: CataloguePage) {
        val persist = save ?: return
        if (!validPublicCachePage(page.page, page.rows.size, page.total, page.more)) return
        val q = current.query
        val books = JSONArray()
        for (row in page.rows) {
            val book = JSONObject()
            for (key in cachedFields) if (!row.isNull(key)) book.put(key, row.opt(key))
            books.put(book)
        }
        val raw = JSONObject().put("q", q.keyword).put("sort", q.sort).put("years", q.years)
            .put("location", q.location).put("locationName", current.locationName)
            .put("books", books).put("page", page.page)
            .put("total", page.total).put("more", page.more).toString()
        if (raw.length <= 256_000) persist(raw)
    }

    fun search(query: BookQuery, locationName: String = "") {
        if (query.keyword.isBlank()) return
        val same = current.query == query
        back()
        searchJob?.cancel()
        searchRevision.invalidate()
        current = current.copy(query = query, locationName = locationName,
            results = if (same) current.results else null, cached = same && current.results != null,
            confirmedStock = emptyMap())
        load(null)
    }

    fun more() {
        val page = current.results ?: return
        if (!current.pending && page.more) load(page)
    }

    private fun load(previous: CataloguePage?) {
        val ticket = searchRevision.next()
        val query = current.query
        val page = (previous?.page ?: 0) + 1
        current = current.copy(pending = true, problem = "")
        searchJob = scope.launch {
            try {
                val reply = fetch("search", query.request(page, LocalDate.now(campusZone).year))
                if (!ticket.isActive) return@launch
                val result = searchPage(reply, page, previous)
                current = current.copy(results = result, pending = false, cached = previous != null && current.cached)
                rememberPage(result)
                enrichCovers(result)?.let { covered ->
                    if (ticket.isActive) withCovers(covered)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket.isActive) current = current.copy(pending = false,
                    problem = if (previous == null) "检索失败，请重试" else "加载失败，请重试这一页")
            }
        }
    }

    fun locations() {
        if (current.locations != null || current.loadingLocations) return
        val ticket = locationRevision.next()
        current = current.copy(loadingLocations = true, locationError = false)
        scope.launch {
            try {
                val array = fetch("dict", JSONObject()).getJSONArray("locations")
                if (!ticket.isActive) return@launch
                val entries = (0 until array.length()).mapNotNull { i ->
                    val row = array.optJSONObject(i) ?: return@mapNotNull null
                    val code = row.optString("code", "").trim()
                    val name = row.optString("name", "").trim()
                    if (code.isBlank() || name.isBlank()) null else LibraryLocation(code, name)
                }.distinctBy { it.code }
                current = current.copy(locations = entries, loadingLocations = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket.isActive) current = current.copy(locationError = true, loadingLocations = false)
            }
        }
    }

    fun open(book: JSONObject) {
        back()
        current = current.copy(book = book)
        copies()
    }

    /** Batch cover URLs for rows the existing `covers` op can resolve; failures keep the placeholder. */
    private suspend fun enrichCovers(page: CataloguePage): CataloguePage? {
        val missing = page.rows.filter { it.optString("duxiuImageUrl").isBlank() }
        if (missing.isEmpty()) return null
        val items = JSONArray()
        for (row in missing) {
            // The covers endpoint expects recordId in its original JSON type (number); a string
            // value is rejected with errCode 9999. The old page forwarded item.recordId unchanged.
            val item = JSONObject().put("title", row.optString("title")).put("recordId", row.opt("recordId"))
            (row.opt("isbn") as? String)?.takeIf { it.isNotBlank() }?.let { item.put("isbn", it) }
            items.put(item)
        }
        return try {
            val reply = fetch("covers", JSONObject().put("items", items))
            val data = reply.optJSONObject("data") ?: return null
            val rows = ArrayList<JSONObject>(page.rows.size)
            var changed = false
            for (row in page.rows) {
                val hit = data.optJSONObject(row.optString("recordId"))
                val url = hit?.optString("duxiuImageUrl").orEmpty().trim()
                if (url.isNotEmpty() && url.length <= 2048 &&
                    (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("//"))) {
                    // New row instances: MutableStateFlow only emits when the state differs, and the
                    // old rows list must not compare equal to the enriched one.
                    rows += JSONObject(row.toString()).put("duxiuImageUrl", url)
                    changed = true
                } else rows += row
            }
            if (changed) page.copy(rows = rows) else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Applies enriched rows and refreshes an open detail row with the same recordId. */
    private fun withCovers(covered: CataloguePage) {
        val book = current.book?.let { open ->
            covered.rows.firstOrNull { it.optString("recordId") == open.optString("recordId") } ?: open
        }
        current = current.copy(results = covered, book = book)
    }

    fun copies() {
        val book = current.book ?: return
        val previous = current.holdings
        if (current.loadingCopies || previous?.more == false) return
        val ticket = selectionRevision.next()
        val page = (previous?.page ?: 0) + 1
        current = current.copy(loadingCopies = true, copiesError = false)
        copiesJob = scope.launch {
            try {
                val id = book.optString("recordId", "")
                require(id.isNotBlank())
                val request = JSONObject().put("page", page).put("rows", 50)
                    .put("entrance", JSONObject.NULL).put("recordId", id).put("isUnify", true)
                val response = fetch("items", request)
                if (!ticket.isActive) return@launch
                val result = shelfPage(response, page, previous,
                    searchReportsNoCopies = book.opt("physicalCount")?.toString() == "0")
                val groups = groupShelves(JSONArray(result.rows))
                val state = current
                // The detail endpoint is unfiltered. Never replace a location-filtered result
                // with an all-location count, nor publish a partial holdings page as a total.
                val stock = if (state.query.location.isBlank() && !state.pending && !result.more &&
                    result.confirmedHoldingsTotal == result.rows.size &&
                    groups.none { g -> g.copies.any { it.kind == "other" && it.label == "状态待确认" } } &&
                    state.results?.rows?.any { it.optString("recordId") == id } == true
                ) state.confirmedStock + (id to groups.sumOf { it.available })
                else state.confirmedStock
                current = state.copy(holdings = result, groups = groups, confirmedStock = stock,
                    loadingCopies = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (ticket.isActive) current = current.copy(loadingCopies = false, copiesError = true)
            }
        }
    }

    fun back(): Boolean {
        if (current.book == null) return false
        selectionRevision.invalidate()
        copiesJob?.cancel()
        current = current.copy(book = null, holdings = null, groups = emptyList(),
            loadingCopies = false, copiesError = false)
        return true
    }
}
