package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiPublicSighting
import cn.nynu.campusdemo.feature.cats.MimiSightingsArea
import cn.nynu.campusdemo.feature.cats.mimiSightingsRequest
import cn.nynu.campusdemo.feature.cats.mimiSightingsPage
import cn.nynu.campusdemo.feature.cats.mimiSightingsMerge

/**
 * P1 分页回归（大于 20 条记录）。全部驱动真实生产函数：
 * - [mimiSightingsRequest]：首屏/翻页请求体构造与参数校验；
 * - [mimiSightingsPage]：服务端响应解析与形状校验；
 * - [mimiSightingsMerge]：会话层 `loadSightingsPage` 实际使用的合并规则。
 *
 * 服务端行为按 `server-go/internal/cats/sightings.go` 的 `PublicSightingsPage` 复刻：
 * cursor 形状为 `version:offset:catID`；cursor 版本/猫 ID/offset 越界或版本不一致时 `reset=true`
 * 并从头部返回；无 cursor 且版本不一致同样 `reset=true`；`next_cursor` 仅在仍有剩余记录时返回。
 */
class MimiSightingsPaginationTest {
    private val catId = "mimi-pagination"

    /** 生成 count 条互不重复的公开目击（同日同区视为同一条），日期从新到旧。 */
    private fun records(
        count: Int,
        startDate: LocalDate = LocalDate.parse("2026-12-24"),
    ): List<Pair<LocalDate, MimiSightingsArea>> {
        val areas = MimiSightingsArea.entries
        return (0 until count).map { index ->
            startDate.minusDays((index / areas.size).toLong()) to areas[index % areas.size]
        }
    }

    /** 复刻 Go 端 `PublicSightingsPage` 的分页与 reset 语义，不联网、不触库。 */
    private class FakeSightingsServer(private val catId: String) {
        var version = "v1"
        var records: List<Pair<LocalDate, MimiSightingsArea>> = emptyList()
        var offline = false
        val bodies = mutableListOf<JSONObject>()

        fun answer(request: JSONObject): JSONObject? {
            bodies.add(JSONObject(request.toString()))
            if (offline) return null
            val limit = (request.opt("limit") as? Int) ?: 20
            val cursor = (request.opt("cursor") as? String).orEmpty()
            val clientVersion = (request.opt("sightings_version") as? String).orEmpty()
            var start = 0
            var reset = false
            if (cursor.isNotEmpty()) {
                val parts = cursor.split(":")
                check(parts.size == 3) { "cursor shape" }
                val offset = parts[1].toIntOrNull() ?: error("cursor offset")
                if (clientVersion.isEmpty() || parts[0] != version || clientVersion != version ||
                    parts[2] != catId || offset > records.size
                ) reset = true else start = offset
            } else if (clientVersion.isNotEmpty() && clientVersion != version) {
                reset = true
            }
            val end = minOf(start + limit.coerceIn(1, 100), records.size)
            val items = JSONArray()
            for (index in start until end) {
                items.put(
                    JSONObject().put("date", records[index].first.toString())
                        .put("area", records[index].second.wire),
                )
            }
            return JSONObject().put("cat_id", catId).put("sightings_version", version)
                .put("items", items)
                .put("next_cursor", if (end < records.size) "$version:$end:$catId" else JSONObject.NULL)
                .put("reset", reset)
        }
    }

    /** 复刻会话层 `loadSightingsPage`：构造请求 → 解析 → 合并 → 仅在成功后推进游标。 */
    private class SightingsPager(private val server: FakeSightingsServer, private val catId: String) {
        var version: String? = null
            private set
        var items: List<MimiPublicSighting> = emptyList()
            private set
        var nextCursor: String? = null
            private set
        var failed = false
            private set
        var requests = 0
            private set

        /** 详情带回版本后的首屏：先清空本地历史，再发无 cursor 请求。 */
        fun loadFirst(detailVersion: String): Boolean {
            version = detailVersion
            items = emptyList()
            nextCursor = null
            failed = false
            return loadPage(null)
        }

        fun loadMore(): Boolean {
            val cursor = nextCursor ?: return false
            return loadPage(cursor)
        }

        fun loadPage(cursor: String?): Boolean {
            val current = version
            if (current.isNullOrBlank()) return false
            if (cursor != null && cursor != nextCursor) return false
            val body = mimiSightingsRequest(catId, 20, cursor, current) ?: return false
            requests++
            val page = server.answer(body)?.let { mimiSightingsPage(it, catId) }
            if (page == null) {
                // 失败：保留原 items 与 nextCursor，便于同游标重试。
                failed = true
                return false
            }
            items = mimiSightingsMerge(items, current, page)
            version = page.version
            nextCursor = page.nextCursor
            failed = false
            return true
        }
    }

    @Test
    fun firstPageLoadsWithVersionOnlyRequestAndOpensCursor() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))

        // 首屏请求符合现有服务端契约：cat_id + limit + sightings_version，不带 cursor。
        val body = server.bodies.single()
        assertEquals(catId, body.getString("cat_id"))
        assertEquals(20, body.getInt("limit"))
        assertEquals("v1", body.getString("sightings_version"))
        assertFalse(body.has("cursor"))

        assertEquals(20, pager.items.size)
        assertEquals("v1:20:$catId", pager.nextCursor)
        assertEquals("v1", pager.version)
        assertFalse(pager.failed)
        assertEquals(
            records(45).take(20).map { it.first to it.second },
            pager.items.map { it.date to it.area },
        )
    }

    @Test
    fun secondPageAppendsWithoutRepeatingFirstPage() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        assertTrue(pager.loadMore())

        val second = server.bodies[1]
        assertEquals("v1:20:$catId", second.getString("cursor"))
        assertEquals("v1", second.getString("sightings_version"))
        assertEquals(20, second.getInt("limit"))

        assertEquals(40, pager.items.size)
        assertEquals(40, pager.items.distinct().size)
        assertEquals("v1:40:$catId", pager.nextCursor)
        assertEquals(
            records(45).take(40).map { it.first to it.second },
            pager.items.map { it.date to it.area },
        )
    }

    @Test
    fun lastPageClosesCursorAndStopsRequesting() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        assertTrue(pager.loadMore())
        assertTrue(pager.loadMore())

        assertEquals(45, pager.items.size)
        assertNull(pager.nextCursor)
        assertEquals(3, pager.requests)
        // 没有更多记录时不再发请求（不空转、不重复拉取）。
        assertFalse(pager.loadMore())
        assertEquals(3, pager.requests)
        assertEquals(
            records(45).map { it.first to it.second },
            pager.items.map { it.date to it.area },
        )
    }

    @Test
    fun versionChangeResetsLocalHistoryAndReloadsFromHead() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        assertTrue(pager.loadMore())
        assertEquals(40, pager.items.size)

        // 服务端新增一条最新目击 → 详情带回新版本。
        val newest = LocalDate.parse("2026-12-25") to MimiSightingsArea.East
        server.version = "v2"
        server.records = listOf(newest) + records(45)

        assertTrue(pager.loadFirst("v2"))

        assertEquals("v2", pager.version)
        assertEquals(20, pager.items.size)
        assertEquals(newest.first to newest.second, pager.items.first().let { it.date to it.area })
        assertEquals("v2:20:$catId", pager.nextCursor)
        assertEquals(
            server.records.take(20).map { it.first to it.second },
            pager.items.map { it.date to it.area },
        )
    }

    @Test
    fun staleCursorIsAnsweredWithResetAndReplacesTheWholeBatch() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        assertTrue(pager.loadMore())
        val staleCursor = pager.nextCursor!!
        val staleItems = pager.items

        val newest = LocalDate.parse("2026-12-25") to MimiSightingsArea.East
        server.version = "v2"
        server.records = listOf(newest) + records(45)

        // 客户端尚未收到新版本通知，仍以 v1 + v1 游标请求。
        val body = mimiSightingsRequest(catId, 20, staleCursor, "v1")!!
        val raw = server.answer(body)!!
        assertTrue(raw.getBoolean("reset"))
        val page = mimiSightingsPage(raw, catId)!!

        val merged = mimiSightingsMerge(staleItems, "v1", page)
        assertEquals(20, merged.size) // 整批替换，不是 40 + 20
        assertEquals("v2", page.version)
        assertEquals(newest.first to newest.second, merged.first().let { it.date to it.area })
    }

    @Test
    fun duplicateRowsAcrossPagesAreDeduplicated() {
        val server = FakeSightingsServer(catId)
        val unique = records(44)
        // 第 21 条与第 20 条相同 → 第二页首条与第一页末条重复。
        server.records = unique.take(20) + listOf(unique[19]) + unique.drop(20)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        assertEquals(20, pager.items.size)
        assertTrue(pager.loadMore())
        assertEquals(39, pager.items.size) // 40 条里 1 条重复被去重
        assertTrue(pager.loadMore())
        assertEquals(44, pager.items.size)
        assertEquals(44, pager.items.distinct().size)
        assertNull(pager.nextCursor)
        assertEquals(
            server.records.distinct().map { it.first to it.second },
            pager.items.map { it.date to it.area },
        )
    }

    @Test
    fun failedPageKeepsCursorAndRetryAppendsExactlyOnce() {
        val server = FakeSightingsServer(catId)
        server.records = records(45)
        val pager = SightingsPager(server, catId)

        assertTrue(pager.loadFirst("v1"))
        val cursor = pager.nextCursor

        server.offline = true
        assertFalse(pager.loadMore())
        assertTrue(pager.failed)
        assertEquals(20, pager.items.size)
        assertEquals(cursor, pager.nextCursor) // 失败不推进游标

        server.offline = false
        assertTrue(pager.loadMore())
        assertFalse(pager.failed)
        assertEquals(40, pager.items.size)
        assertEquals("v1:40:$catId", pager.nextCursor)
        assertEquals(3, pager.requests)
        assertEquals(listOf(null, cursor, cursor), server.bodies.map { it.opt("cursor") as? String })
    }

    @Test
    fun pageRequestKeepsCursorVersionPairingAndLimitGuards() {
        // 分页参数校验保留：cursor 必须与版本成对；limit 仍限制在 1..100；cat_id 仍受格式约束。
        assertNull(mimiSightingsRequest(catId, 20, "v1:20:$catId", null))
        assertNull(mimiSightingsRequest(catId, 0, null, "v1"))
        assertNull(mimiSightingsRequest(catId, 101, null, "v1"))
        assertNull(mimiSightingsRequest("bad id", 20, null, "v1"))
        assertNull(mimiSightingsRequest(catId, 20, null, " "))
        assertNull(mimiSightingsRequest(catId, 20, null, "v".repeat(513)))

        val first = mimiSightingsRequest(catId, 20, null, "v1")!!
        assertFalse(first.has("cursor"))
        assertEquals("v1", first.getString("sightings_version"))

        val next = mimiSightingsRequest(catId, 20, "v1:20:$catId", "v1")!!
        assertEquals("v1:20:$catId", next.getString("cursor"))
        assertEquals("v1", next.getString("sightings_version"))
    }
}
