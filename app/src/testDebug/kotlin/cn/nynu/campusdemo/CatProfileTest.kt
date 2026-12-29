package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catProfile

class CatProfileTest {
    private val requiredKeys = setOf(
        "name",
        "aliases",
        "status",
        "description",
        "followed",
        "count"
    )

    @Test
    fun trimsTextAndUsesZeroTotalWhenLoading() {
        val input = JSONObject()
            .put("name", "  咪咪  ")
            .put("aliases", "  小咪, 阿咪  ")
            .put("status", "  待领养  ")
            .put("description", "   ")
            .put("followed", true)
            .put("total", 0)
            .put("loaded", 0)
            .put("hasCover", false)
            .put("loading", true)

        val out = catProfile(input)

        assertEquals(requiredKeys, out.keys().asSequence().toSet())
        assertEquals("咪咪", out.getString("name"))
        assertEquals("小咪, 阿咪", out.getString("aliases"))
        assertEquals("待领养", out.getString("status"))
        assertEquals("暂无介绍，欢迎补充。", out.getString("description"))
        assertTrue(out.getBoolean("followed"))
        assertEquals("0 张照片", out.getString("count"))
    }

    @Test
    fun defaultsMissingTextAndSpecialDescription() {
        val input = JSONObject()
            .put("description", "  校园猫档案整理中  ")
            .put("followed", false)
            .put("loaded", 0)
            .put("hasCover", false)
            .put("loading", false)

        val out = catProfile(input)

        assertEquals(requiredKeys, out.keys().asSequence().toSet())
        assertEquals("", out.getString("name"))
        assertEquals("", out.getString("aliases"))
        assertEquals("", out.getString("status"))
        assertEquals("暂无介绍，欢迎补充。", out.getString("description"))
        assertFalse(out.getBoolean("followed"))
        assertEquals("待补照片", out.getString("count"))
    }

    @Test
    fun showsLoadingWhenTotalMissingAndLoading() {
        val input = JSONObject()
            .put("name", "雪球")
            .put("aliases", "小白")
            .put("status", "在校")
            .put("description", "亲人")
            .put("followed", true)
            .put("loaded", 5)
            .put("hasCover", true)
            .put("loading", true)

        val out = catProfile(input)

        assertEquals(requiredKeys, out.keys().asSequence().toSet())
        assertEquals("雪球", out.getString("name"))
        assertEquals("小白", out.getString("aliases"))
        assertEquals("在校", out.getString("status"))
        assertEquals("亲人", out.getString("description"))
        assertTrue(out.getBoolean("followed"))
        assertEquals("加载中…", out.getString("count"))
    }

    @Test
    fun fallsBackToMaxLoadedOrCoverAndIgnoresInvalidTotal() {
        val withLoaded = JSONObject()
            .put("name", "团子")
            .put("aliases", "")
            .put("status", "在校")
            .put("description", "安静")
            .put("followed", true)
            .put("total", -1)
            .put("loaded", 3)
            .put("hasCover", false)
            .put("loading", false)

        val loadedOut = catProfile(withLoaded)
        assertEquals(requiredKeys, loadedOut.keys().asSequence().toSet())
        assertEquals("3 张照片", loadedOut.getString("count"))

        val withCover = JSONObject()
            .put("name", "花卷")
            .put("aliases", "")
            .put("status", "待领养")
            .put("description", "")
            .put("followed", false)
            .put("total", "5")
            .put("loaded", 0)
            .put("hasCover", true)
            .put("loading", false)

        val coverOut = catProfile(withCover)
        assertEquals(requiredKeys, coverOut.keys().asSequence().toSet())
        assertEquals("暂无介绍，欢迎补充。", coverOut.getString("description"))
        assertEquals("1 张照片", coverOut.getString("count"))
    }
}
