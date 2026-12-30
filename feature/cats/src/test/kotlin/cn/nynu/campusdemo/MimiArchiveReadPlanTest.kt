package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiArchiveReadPlan
import cn.nynu.campusdemo.feature.cats.catGalleryMerge

class MimiArchiveReadPlanTest {
    private fun row(id: String, key: String = id) = listOf(id,"thumb-$key","browse-$key")
    private fun args(mode: String, previous: List<List<String>>, fresh: List<List<String>>, same: Boolean = true) =
        JSONObject().put("version",1).put("mode",mode).put("previous",JSONArray(previous))
            .put("fresh",JSONArray(fresh)).put("sameRevision",same)
    private fun base(more: Boolean = true, append: Boolean = false, sameFirst: Boolean = false) =
        JSONObject().put("hasNext",more).put("append",append).put("sameFirst",sameFirst).put("hadNext",true)
    private fun refs(response: JSONObject): List<Int> = response.getJSONArray("rowRefs").let { array ->
        (0 until array.length()).map(array::getInt)
    }

    @Test fun openKeepsOnlyExactSameRevisionPublicTail() {
        val old = listOf(row("front"),row("tail"))
        val fresh = listOf(row("front"))
        assertEquals(MimiArchiveReadPlan(listOf(0,-2),true),
            MimiArchiveReadPlan.fromArguments(args("open",old,fresh),base()))
        assertEquals(listOf(0),MimiArchiveReadPlan.fromArguments(args("open",old,fresh,same = false),base())!!.rows)
        assertEquals(listOf(0),MimiArchiveReadPlan.fromArguments(args("open",old,listOf(row("front","changed"))),base())!!.rows)
        assertEquals(listOf(0),MimiArchiveReadPlan.fromArguments(args("refresh",old,fresh),base())!!.rows)
    }

    @Test fun prefetchDeduplicatesItsOwnFirstPageBeforeRetainingAPublicTail() {
        val old = listOf(row("front"),row("tail"))
        val fresh = listOf(row("front"),row("front","duplicate"))
        assertEquals(MimiArchiveReadPlan(listOf(0,-2),true),
            MimiArchiveReadPlan.fromArguments(args("prefetch",old,fresh),base(append = true)))
        assertEquals(MimiArchiveReadPlan(listOf(0),true),
            MimiArchiveReadPlan.fromArguments(args("prefetch",old,fresh),base(more = false)))
    }

    @Test fun appendKeepsOrderReplacesOnlySameIdWithLatestLiveRowAndDedupsNew() {
        val old = listOf(row("a"),row("b"),row("c"))
        val fresh = listOf(row("b","earlier-b"),row("d"),row("b","latest-b"),row("d","duplicate"))
        val result = catGalleryMerge(base(append = true).put("archivePlan",args("more",old,fresh)))
        assertEquals(listOf(-1,2,-3,1),refs(result))
        assertTrue(result.getBoolean("advance"))
    }

    @Test fun sameFirstKeepsExistingCursorButAuthoritativeEmptyClearsRows() {
        val old = listOf(row("a"),row("b"))
        val fresh = listOf(row("a"))
        assertEquals(MimiArchiveReadPlan(listOf(0,-2),false),
            MimiArchiveReadPlan.fromArguments(args("open",old,fresh),base(sameFirst = true)))
        assertEquals(MimiArchiveReadPlan(emptyList(),true),
            MimiArchiveReadPlan.fromArguments(args("refresh",old,emptyList(),same = false),base(more = false)))
    }

    @Test fun malformedExtendedPlanKeepsOldIdOnlyInterface() {
        val bad = args("open",emptyList(),listOf(row("a","x".repeat(1300))))
        val response = catGalleryMerge(base().put("incoming",JSONArray(listOf("a","a","b"))).put("archivePlan",bad))
        assertFalse(response.has("rowRefs"))
        assertEquals("[0,2]",response.getJSONArray("indexes").toString())
        assertNull(MimiArchiveReadPlan.fromArguments(args("unknown",emptyList(),listOf(row("a"))),base()))
    }
}
