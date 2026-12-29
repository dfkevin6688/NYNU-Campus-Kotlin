package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiPanelCache
import cn.nynu.campusdemo.feature.cats.MimiPanelCat
import cn.nynu.campusdemo.feature.cats.mimiUploadHint
import cn.nynu.campusdemo.feature.cats.mimiUploadCandidates
import cn.nynu.campusdemo.feature.cats.mimiPanelUploadBody
import cn.nynu.campusdemo.feature.cats.mimiPanelIsImageData
import cn.nynu.campusdemo.feature.cats.mimiPublicRankingPreview
import cn.nynu.campusdemo.feature.cats.mimiReviewCountPreview
import cn.nynu.campusdemo.feature.cats.mimiPanelReviewRequest

class MimiNativeFeaturePanelsTest {
    private val first = MimiPanelCat("demo-cat", "示例猫", "campus")
    private val second = MimiPanelCat("demo-sibling", "示例同伴", "campus")
    private val placeholder = MimiPanelCat("cat-multi-placeholder", "旧多猫")
    private val image = "data:image/jpeg;base64,YWJjZGVmZ2hp"

    @Test fun uploadDoesNotNeedAnExtraConfirmationAfterPhotoSelection() {
        assertNotNull(mimiUploadHint(false, false, 1, false))
        assertNull(mimiUploadHint(true, false, 1, false))
        assertNotNull(mimiUploadHint(true, true, 1, false))
        assertNull(mimiUploadHint(true, true, 1, true))
        assertNull(mimiUploadHint(true, true, 8, false))
        assertNotNull(mimiUploadHint(true, true, 9, false))
    }

    @Test fun pickerMatchesAliasesAndExcludesDuplicateOrInvalidArchives() {
        val named = first.copy(aliases = "阿花 Mimi")
        val cats = listOf(named, second, placeholder, first, second.copy(id = " invalid"))
        assertEquals(listOf(named, second), mimiUploadCandidates(cats, ""))
        assertEquals(listOf(named), mimiUploadCandidates(cats, " mimi "))
        assertEquals(listOf(second), mimiUploadCandidates(cats, "同伴"))
        assertEquals(emptyList<MimiPanelCat>(), mimiUploadCandidates(cats, "没找到"))
    }

    @Test fun singleUploadKeepsSelectedArchiveAndNeverSendsTokenOrGroupFields() {
        val result = requireNotNull(mimiPanelUploadBody(
            first, listOf(first, second), setOf(second.id), false, true, "西区", image, false,
        ))
        assertEquals(first.id, result.getString("cat_id"))
        assertEquals(first.name, result.getString("cat_name"))
        assertEquals("拍摄区域：西区", result.getString("caption"))
        assertEquals(image, result.getString("image"))
        assertEquals(0, result.getJSONArray("marks").length())
        assertTrue(result.getBoolean("raw"))
        assertFalse(result.getBoolean("direct"))
        assertFalse(result.getBoolean("unknown_cats"))
        assertFalse(result.has("token"))
    }

    @Test fun groupUploadUsesFirstSelectedForPrimaryAndPassesExplicitGroupIntent() {
        val result = requireNotNull(mimiPanelUploadBody(
            first, listOf(first, second), linkedSetOf(second.id, first.id), true, true, "东区", image, true,
        ))
        assertEquals(second.id, result.getString("cat_id"))
        assertEquals(first.id, result.getJSONArray("marks").getJSONObject(0).getString("cat_id"))
        assertTrue(result.getBoolean("unknown_cats"))
        assertTrue(result.getBoolean("direct"))
    }

    @Test fun incompleteGroupUnknownCatalogueAndInvalidRegionAreRejected() {
        val cats = listOf(first, second, placeholder)
        fun body(ids: Set<String>, unknown: Boolean = false, region: String = "中区") =
            mimiPanelUploadBody(first, cats, ids, true, unknown, region, image, false)
        assertNull(body(setOf(first.id)))
        assertNotNull(body(setOf(first.id), unknown = true))
        assertNull(body(setOf(first.id, placeholder.id)))
        assertNull(body(setOf(first.id, "not-in-catalogue")))
        assertNull(body(setOf(first.id, second.id), region = "新区"))
        val nine = (1..9).map { MimiPanelCat("cat-n-$it", "猫") }
        assertNull(mimiPanelUploadBody(first, listOf(first) + nine, nine.map { it.id }.toSet(),
            true, false, "中区", image, false))
    }

    @Test fun inlineImageValidationRejectsNonImageProtocolsAndUnboundedPayload() {
        assertTrue(mimiPanelIsImageData(image))
        assertFalse(mimiPanelIsImageData("https://example.test/image.jpg"))
        assertFalse(mimiPanelIsImageData("data:image/svg+xml;base64,YWJjZGVmZ2hp"))
        assertFalse(mimiPanelIsImageData("data:image/jpeg;base64," + "a".repeat(7_000_000)))
    }

    @Test fun warmPanelsNeverKeepPersonalVotesModerationNamesOrTasks() {
        val ranking = org.json.JSONObject("""{"remaining":2,"voted":["demo-cat"],"code":"private",
            "cats":[{"id":"demo-cat","name":"示例猫","votes":7,"token":"private"}]}""")
        val warm = requireNotNull(mimiPublicRankingPreview(ranking))
        assertEquals(setOf("cats"), warm.keys().asSequence().toSet())
        assertEquals(setOf("id", "name", "votes"), warm.getJSONArray("cats").getJSONObject(0).keys().asSequence().toSet())
        assertEquals(7L, warm.getJSONArray("cats").getJSONObject(0).getLong("votes"))
        val counters = requireNotNull(mimiReviewCountPreview(org.json.JSONObject(
            """{"photo":{"count":2,"names":["竞审档案"],"task_id":"private"},
                "note":{"count":0},"appeal":{"count":-1},"unexpected":{"count":7}}""")))
        assertEquals(setOf("photo", "note"), counters.keys().asSequence().toSet())
        assertEquals(setOf("count"), counters.getJSONObject("photo").keys().asSequence().toSet())
        assertEquals(2L, counters.getJSONObject("photo").getLong("count"))
    }

    @Test fun publicPreviewExpiresWithoutRevivingOnClockRollback() {
        var tick = 100L
        val entry = MimiPanelCache.Entry<String> { tick }
        entry.put("known")
        assertEquals("known", entry.recent())
        tick -= 50
        assertNull(entry.recent())
        tick = 30_000_000_100
        assertNull(entry.recent())
        entry.put(null)
        assertNull(entry.recent())
    }

    @Test fun reviewExclusionsAreBoundedDeduplicatedAndDoNotVote() {
        val a = "a".repeat(32)
        val b = "b".repeat(32)
        val result = requireNotNull(mimiPanelReviewRequest("photo", listOf(a, a, b, "invalid")))
        assertEquals("photo", result.getString("kind"))
        assertEquals(2, result.getJSONArray("viewed").length())
        assertEquals(a, result.getJSONArray("viewed").getString(0))
        assertEquals(b, result.getJSONArray("viewed").getString(1))
        assertFalse(result.has("vote"))
        assertFalse(result.has("token"))
        assertFalse(requireNotNull(mimiPanelReviewRequest("overview", emptyList())).has("viewed"))
        assertNull(mimiPanelReviewRequest("unknown", emptyList()))
        assertNull(mimiPanelReviewRequest("photo", (0..100).map { "%032x".format(it) }))
    }
}
