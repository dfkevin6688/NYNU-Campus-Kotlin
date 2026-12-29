package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.CatSummary
import cn.nynu.campusdemo.feature.cats.mimiDirectoryNickname
import cn.nynu.campusdemo.feature.cats.readCatList
import cn.nynu.campusdemo.feature.cats.selectCats
import cn.nynu.campusdemo.feature.cats.label

class CatListModelTest {
    @Test fun directoryCaptionOnlyUsesNamesAndConfirmedCounts() {
        assertEquals("小脑虎", mimiDirectoryNickname("虎头", "小脑虎", "评论区称图中可能为某只猫"))
        assertEquals("中二彩狸虎妈", mimiDirectoryNickname("虎妈", null, "中二彩狸虎妈"))
        assertEquals(null, mimiDirectoryNickname("胖汤圆", null, "评论区称图中可能为猫狗，待确认"))
        assertEquals(null, mimiDirectoryNickname("同个名字", "同个名字", "备注（未确认）"))
        val data = JSONObject("""{"items":[
            {"id":"known","name":"数字","count":0},
            {"id":"unknown","name":"待同步"},
            {"id":"invalid","name":"坏数","count":-1},
            {"id":"invalidString","name":"文数","count":"9"}]}""")
        assertEquals(listOf(0, null, null, null), readCatList(data).map { it.photoCount })
    }

    @Test fun activatedNotesOverrideOldFollowBitsWithoutChangingBadgesOrListOrder() {
        val data = JSONObject("""{"items":[{"id":"cat-a","name":"A","status":"campus","followed":true,"added":2},
            {"id":"cat-b","name":"B","status":"campus","followed":false,"added":1}]}""")
        val active = readCatList(data,setOf("cat-b"))
        assertEquals(listOf("cat-a","cat-b"),active.map { it.id })
        assertEquals(listOf(2,1),active.map { it.added })
        assertEquals(listOf("cat-b"),selectCats(active,"followed","").map { it.id })
        assertEquals(listOf("cat-a"),selectCats(readCatList(data),"followed","").map { it.id })
        assertEquals(emptyList<CatSummary>(),selectCats(readCatList(data,emptySet()),"followed",""))
    }

    @Test
    fun readCatList_skipsEmptyIdAndName_keepsFirstDuplicateAndClampsNegativeCount() {
        val data = JSONObject().put("items", JSONArray().apply {
            put(catJson("a", "Alpha", aliases = "AA", status = "campus", label = "L", photoKey = "p", followed = true, added = 7, count = -3))
            put(catJson("a", "Duplicate", count = 9))
            put(catJson("", "NoId", count = 4))
            put(catJson("b", "", count = 4))
            put(catJson("   ", "Empty"))
            put(JSONObject().put("name", "Null").put("id", JSONObject.NULL))
            put(catJson("c", "Gamma", count = 5))
        })

        val rows = readCatList(data)

        assertEquals(listOf("a", "c"), rows.map { it.id })
        val first = rows[0]
        assertEquals("Alpha", first.name)
        assertEquals("AA", first.aliases)
        assertEquals("campus", first.status)
        assertEquals("L", first.label)
        assertEquals("p", first.photoKey)
        assertTrue(first.followed)
        assertEquals(7, first.added)
        assertEquals(0, first.count)
        assertEquals(5, rows[1].count)
    }

    @Test
    fun selectCats_usesCampusByDefaultAndSupportsOtherFilters() {
        val rows = listOf(
            cat("c1", "Campus One", status = "campus"),
            cat("c2", "Campus Followed", status = "campus", followed = true),
            cat("a1", "Adopted", status = "adopted"),
            cat("m1", "Missing", status = "missing"),
            cat("d1", "Deceased", status = "deceased"),
            cat("p1", "Pending", status = "pending"),
            cat("f1", "Followed Missing", status = "missing", followed = true)
        )

        assertEquals(listOf("c1", "c2"), selectCats(rows, "", "").map { it.id })
        assertEquals(listOf("c1", "c2"), selectCats(rows, "campus", "").map { it.id })
        assertEquals(listOf("c1", "c2"), selectCats(rows, "unknown", "").map { it.id })
        assertEquals(listOf("c2", "f1"), selectCats(rows, "followed", "").map { it.id })
        assertEquals(listOf("c1", "c2", "a1", "m1", "d1", "p1", "f1"), selectCats(rows, "all", "").map { it.id })
        assertEquals(listOf("a1"), selectCats(rows, "adopted", "").map { it.id })
        assertEquals(listOf("m1", "f1"), selectCats(rows, "missing", "").map { it.id })
        assertEquals(listOf("c1", "c2"), selectCats(rows, "deceased", "").map { it.id })
        assertEquals(listOf("p1"), selectCats(rows, "pending", "").map { it.id })
    }

    @Test
    fun selectCats_trimsAndCaseInsensitivelySearchesNameAliasesAndLabelWithoutSkippingFilter() {
        val rows = listOf(
            cat("n1", "Blackie", status = "campus"),
            cat("a1", "Whiskers", aliases = "Black Cat", status = "campus"),
            cat("l1", "Tom", label = "BLACK", status = "campus"),
            cat("x1", "Black Adopted", status = "adopted"),
            cat("w1", "White", status = "campus")
        )

        assertEquals(
            listOf("n1", "a1", "l1"),
            selectCats(rows, "campus", "  bLaCk  ").map { it.id }
        )
    }

    @Test
    fun selectCats_putsRowsWithPhotoKeyFirstAndKeepsRelativeOrder() {
        val rows = listOf(
            cat("n1", "No Photo 1", status = "campus"),
            cat("p1", "Photo 1", status = "adopted", photoKey = "p1"),
            cat("n2", "No Photo 2", status = "missing"),
            cat("p2", "Photo 2", status = "pending", photoKey = "p2")
        )

        assertEquals(
            listOf("p1", "p2", "n1", "n2"),
            selectCats(rows, "all", "").map { it.id }
        )
    }

    private fun cat(
        id: String,
        name: String,
        aliases: String = "",
        status: String = "campus",
        label: String = "",
        photoKey: String = "",
        followed: Boolean = false,
        added: Int = 0,
        count: Int = 0
    ): CatSummary = CatSummary(id, name, aliases, status, label, photoKey, followed, added, count)

    private fun catJson(
        id: String,
        name: String,
        aliases: String = "",
        status: String = "campus",
        label: String = "",
        photoKey: String = "",
        followed: Boolean = false,
        added: Int = 0,
        count: Int = 0
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("aliases", aliases)
        .put("status", status)
        .put("label", label)
        .put("photoKey", photoKey)
        .put("followed", followed)
        .put("added", added)
        .put("count", count)
}
