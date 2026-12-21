package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.13 搜索历史/高亮匹配 与 P4.12 导航进度稳定性（原地保持方向、边界滞回、连续性）单元测试。 */
class CampusMapP413Test {
    @Test fun searchHistoryDeduplicatesCapsAndSanitizesLocalOnly() {
        val h0 = MapSearchHistory.EMPTY
        assertEquals(emptyList<String>(), h0.add("   \n\t ").entries)
        val h1 = h0.add("  图书馆  ").add("304").add("张衡教学楼 520")
        assertEquals(listOf("张衡教学楼 520", "304", "图书馆"), h1.entries)
        // 重复搜索提前到最前且不重复
        assertEquals(listOf("304", "张衡教学楼 520", "图书馆"), h1.add("304").entries)
        // 换行/制表符清洗 + 截断
        val cleaned = MapSearchHistory.sanitize("  张衡\t教学楼\n520  ")!!
        assertEquals("张衡 教学楼 520", cleaned)
        assertEquals(40, MapSearchHistory.sanitize("a".repeat(80))!!.length)
        // 最多 8 条，编码往返
        var h = MapSearchHistory.EMPTY
        for (i in 1..12) h = h.add("q$i")
        assertEquals(8, h.entries.size)
        assertEquals("q12", h.entries.first())
        assertEquals(h, MapSearchHistory.decode(h.encode()))
        assertEquals(emptyList<String>(), MapSearchHistory.decode("").entries)
        assertEquals(emptyList<String>(), MapSearchHistory.decode("  \n  ").entries)
        // 解码时也做去重/清洗
        assertEquals(listOf("a b", "c"), MapSearchHistory.decode("a\tb\na b\nc\n").entries)
    }

    @Test fun searchMatchRangesHighlightsWholeThenTokensWithoutOverlap() {
        assertEquals(emptyList<IntRange>(), searchMatchRanges("张衡教学楼 520", "  "))
        val whole = searchMatchRanges("张衡教学楼 520", "张衡教学楼")
        assertEquals(listOf(0..4), whole)
        // 整词不命中时按空白拆词：张衡 + 520
        val tokens = searchMatchRanges("张衡教学楼 520", "张衡 520")
        assertEquals(listOf(0..1, 6..8), tokens)
        // 多词命中与合并
        val multi = searchMatchRanges("图书馆 304 图书馆", "图书馆")
        assertEquals(listOf(0..2, 8..10), multi)
        // 部分词不命中时仍高亮命中的词
        assertEquals(listOf(0..1), searchMatchRanges("张衡教学楼", "张衡 999"))
        assertEquals(emptyList<IntRange>(), searchMatchRanges("博睿教学楼", "张衡"))
        // 大小写不敏感
        assertEquals(listOf(0..3), searchMatchRanges("Nynu Campus", "nynu"))
    }

    @Test fun navDirectionKeepsStableWhenStandingStillAndAtBoundary() {
        val pts = floatArrayOf(0f, 0f, 100f, 0f) // 正东
        val t = NavProgressTracker(pts)
        val p1 = t.update(20f, 0f, 6f, headingDeg = 90f, nowMs = 1000L)
        assertEquals(NavDirection.STRAIGHT, p1.direction)
        // 原地站立（位移 0.3m<1m）时指南针航向突变不应导致方向提示翻成“向右”
        val stand = t.update(20.3f, 0.05f, 6f, headingDeg = 0f, nowMs = 2000L)
        assertEquals(NavDirection.STRAIGHT, stand.direction)
        // 实际移动 4.7m 后大幅转向 → 立即提示
        val moved = t.update(25f, 0f, 6f, headingDeg = 0f, nowMs = 3000L)
        assertEquals(NavDirection.RIGHT, moved.direction)

        // 阈值(35°)附近抖动需要连续两帧才切换方向
        val b = NavProgressTracker(pts)
        assertEquals(NavDirection.STRAIGHT, b.update(10f, 0f, 6f, headingDeg = 90f, nowMs = 1000L).direction)
        val near1 = b.update(15f, 0f, 6f, headingDeg = 54f, nowMs = 2000L) // diff=36° 刚过边界
        assertEquals(NavDirection.STRAIGHT, near1.direction)
        val near2 = b.update(20f, 0f, 6f, headingDeg = 54f, nowMs = 3000L)
        assertEquals(NavDirection.RIGHT, near2.direction)
        // 回到直行（diff=0，远离边界）立即生效
        assertEquals(NavDirection.STRAIGHT, b.update(25f, 0f, 6f, headingDeg = 90f, nowMs = 4000L).direction)
        // 航向不可靠（null）→ 明确返回 UNKNOWN，不沿用旧方向
        assertEquals(NavDirection.UNKNOWN, b.update(30f, 0f, 6f, headingDeg = null, nowMs = 5000L).direction)
        // reset 清除稳定方向状态
        b.reset()
        assertEquals(NavDirection.STRAIGHT, b.update(20f, 0f, 6f, headingDeg = 90f, nowMs = 6000L).direction)
    }

    @Test fun navProgressContinuityPrefersNearbyProgressAndStillHandlesBacktracking() {
        val pts = floatArrayOf(0f, 0f, 100f, 0f)
        val t = NavProgressTracker(pts)
        t.update(20f, 0f, 6f, 90f, 1000L)
        // 小漂移回退 0.8m：投影应贴近当前位置，不跳到远处
        val jitter = t.update(19.2f, 0.4f, 6f, 90f, 2000L)
        assertTrue(jitter.progressM in 18.6f..19.6f)
        assertTrue(jitter.remainingM in 80f..82f)
        // 真实后退（-5m）仍能反映（惩罚只用于多个近似等距候选之间的取舍）
        val back = t.update(14f, 0f, 6f, 270f, 3000L)
        assertTrue(back.progressM in 13.5f..14.5f)
        assertTrue(back.remainingM > 85f)
        // 路线分两段：拐角后进度连续不倒退
        val corner = NavProgressTracker(floatArrayOf(0f, 0f, 50f, 0f, 50f, 50f))
        corner.update(45f, 0f, 5f, 90f, 1000L)
        val afterCorner = corner.update(50f, 10f, 5f, 0f, 2000L)
        assertTrue(afterCorner.progressM >= 59f && afterCorner.progressM <= 61f)
    }
}
