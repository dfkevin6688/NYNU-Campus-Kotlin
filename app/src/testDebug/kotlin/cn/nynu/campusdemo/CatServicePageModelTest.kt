package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiDetailFit
import cn.nynu.campusdemo.feature.cats.MimiNativePanelTarget
import cn.nynu.campusdemo.feature.cats.MimiPanelCat
import cn.nynu.campusdemo.feature.cats.parseDetailMetadata
import cn.nynu.campusdemo.feature.cats.formatAlbumCountLabel
import cn.nynu.campusdemo.feature.cats.classifyDetailControls
import cn.nynu.campusdemo.feature.cats.mimiDetailVoteLabel
import cn.nynu.campusdemo.feature.cats.mimiDetailFit
import cn.nynu.campusdemo.feature.cats.mimiReportedCount
import cn.nynu.campusdemo.feature.cats.mimiUsesWorkspace
import cn.nynu.campusdemo.feature.cats.parseTileBadges

class CatServicePageModelTest {
    @Test
    fun parseDetailMetadata_splitsStatusAliasAndPrefersAlbumTotal() {
        val fromText = parseDetailMetadata("在校 · 别名 西区乖乖 · 12 张照片", null)
        assertEquals("在校", fromText.status)
        assertEquals(listOf("别名 西区乖乖"), fromText.tags)
        assertEquals("12 张照片", fromText.photoCount)

        val withTotal = parseDetailMetadata("在校 · 别名 西区乖乖 · 12 张照片", 29L)
        assertEquals("在校", withTotal.status)
        assertEquals(listOf("别名 西区乖乖"), withTotal.tags)
        assertEquals("29 张照片", withTotal.photoCount)
    }

    @Test
    fun parseDetailMetadata_handlesAllStatusesLoadingEmptyAndZeroTotal() {
        listOf("在校", "已领养", "失踪", "已离世", "待确认").forEach { status ->
            val parsed = parseDetailMetadata("$status · 加载中…", null)
            assertEquals(status, parsed.status)
            assertEquals(emptyList<String>(), parsed.tags)
            assertEquals("加载中…", parsed.photoCount)
        }

        val overriddenPending = parseDetailMetadata("待确认 · 待补照片", 0L)
        assertEquals("待确认", overriddenPending.status)
        assertEquals("0 张照片", overriddenPending.photoCount)

        val blankWithTotal = parseDetailMetadata("", 5L)
        assertEquals("", blankWithTotal.status)
        assertEquals(emptyList<String>(), blankWithTotal.tags)
        assertEquals("5 张照片", blankWithTotal.photoCount)
    }

    @Test
    fun formatAlbumCountLabel_formatsLoadedAgainstTotalOrFallback() {
        assertEquals("已加载 9 / 29", formatAlbumCountLabel(9, 29L))
        assertEquals("已加载 6 / 6", formatAlbumCountLabel(6, 6L))
        assertEquals("9 张", formatAlbumCountLabel(9, null))
        assertEquals("9 张", formatAlbumCountLabel(9, 8L))
    }

    @Test
    fun classifyDetailControls_separatesVoteUploadMenuAndExtra() {
        val controls = JSONArray()
            .put(JSONObject().put("action", "cat-ui-1").put("text", "取消关注"))
            .put(JSONObject().put("action", "cat-ui-2").put("text", "上传照片"))
            .put(JSONObject().put("action", "cat-ui-3").put("text", "投 1 票 · 18 票"))
            .put(JSONObject().put("action", "cat-ui-4").put("text", "建议修改"))
            .put(JSONObject().put("action", "cat-ui-5").put("text", "信息有误"))
            .put(JSONObject().put("action", "cat-ui-6").put("text", "管理"))
            .put(JSONObject().put("action", "").put("text", "无效空动作"))
            .put(JSONObject().put("action", "cat-ui-7").put("text", "   "))

        val detail = classifyDetailControls(controls, isDetail = true)
        assertEquals("cat-ui-3", detail.vote?.optString("action"))
        assertEquals("cat-ui-2", detail.upload?.optString("action"))
        assertEquals(listOf("建议修改", "信息有误", "管理"), detail.menu.map { it.optString("text") })
        assertEquals(listOf("取消关注"), detail.extra.map { it.optString("text") })

        val cancelVoteControls = JSONArray().put(JSONObject().put("action", "cat-ui-9").put("text", "取消投票"))
        assertEquals("cat-ui-9", classifyDetailControls(cancelVoteControls, isDetail = true).vote?.optString("action"))

        val nonDetail = classifyDetailControls(controls, isDetail = false)
        assertNull(nonDetail.vote)
        assertNull(nonDetail.upload)
        assertEquals(emptyList<JSONObject>(), nonDetail.menu)
        assertEquals(6, nonDetail.extra.size)
    }

    @Test
    fun compactDetailsUseActualCountsAndReserveRoomForLargerText() {
        assertEquals("6 / 29", formatAlbumCountLabel(6, 29, compact = true))
        assertEquals("6 张", formatAlbumCountLabel(6, null, compact = true))
        assertEquals("投 1 票", mimiDetailVoteLabel("投 票"))
        assertEquals("投 1 票 · 18 票", mimiDetailVoteLabel("投 1 票 · 18 票"))
        assertEquals("取消投票", mimiDetailVoteLabel("取消投票"))
        assertEquals(MimiDetailFit(true, 84), mimiDetailFit(328f, 1f))
        assertEquals(MimiDetailFit(false, 68), mimiDetailFit(258f, 1.25f))
        assertNull(mimiReportedCount(null, "votes"))
        assertNull(mimiReportedCount(JSONObject().put("votes", "0"), "votes"))
        assertEquals("0", mimiReportedCount(JSONObject().put("votes", 0), "votes"))
        assertEquals("7", mimiReportedCount(JSONObject().put("count", 7), "count"))
    }

    @Test
    fun mimiWorkspaceDoesNotTurnDeviceCodeAndMenusIntoFullPages() {
        val cat = MimiPanelCat("fixture", "合成")
        assertEquals(true, mimiUsesWorkspace(MimiNativePanelTarget.Ranking))
        assertEquals(true, mimiUsesWorkspace(MimiNativePanelTarget.Review))
        assertEquals(true, mimiUsesWorkspace(MimiNativePanelTarget.Submissions))
        assertEquals(true, mimiUsesWorkspace(MimiNativePanelTarget.Vote(cat)))
        assertEquals(true, mimiUsesWorkspace(MimiNativePanelTarget.Note(cat)))
        assertEquals(false, mimiUsesWorkspace(MimiNativePanelTarget.Device))
        assertEquals(false, mimiUsesWorkspace(MimiNativePanelTarget.About))
        assertEquals(false, mimiUsesWorkspace(MimiNativePanelTarget.AdminMenu(cat)))
    }

    @Test
    fun parseTileBadges_splitsNewAndLikesCleanly() {
        assertEquals(listOf("新增", "♥ 24"), parseTileBadges("新增 · ♥ 24"))
        assertEquals(listOf("♥ 8"), parseTileBadges(" ♥ 8 "))
        assertEquals(emptyList<String>(), parseTileBadges("  "))
    }
}
