package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catUploadDraft
import cn.nynu.campusdemo.feature.cats.catUploadPlan

class CatUploadDraftTest {
    private fun make(mode: String, change: String, picks: List<String>, key: Any = "item-1",
                     unknown: Boolean = false): JSONObject = JSONObject().put("mode",mode).put("change",change)
        .put("selected",JSONArray(picks)).put("allowed",JSONArray((1..9).map { "item-$it" }))
        .put("unknown",unknown).put("id",key)
    private fun selected(data: JSONObject): List<String> = data.getJSONArray("selected").let { rows ->
        (0 until rows.length()).map(rows::getString)
    }

    @Test fun editingOnePhotoPreservesOrderedMultiSelectionAcrossModeSwitches() {
        val before = listOf("item-3","item-1")
        val single = catUploadDraft(make("multiple","single",before,unknown=true))!!
        assertEquals("single",single.getString("mode"))
        assertEquals(before,selected(single))
        assertTrue(single.getBoolean("unknown"))
        val multi = catUploadDraft(make("single","multiple",selected(single),unknown=single.getBoolean("unknown")))!!
        assertEquals("multiple",multi.getString("mode"))
        assertEquals(before,selected(multi))
        val after = catUploadDraft(make("multiple","pick",selected(multi),key="item-1"))!!
        assertEquals(listOf("item-3"),selected(after))
        assertEquals(emptyList<String>(),selected(catUploadDraft(make("multiple","pick",selected(after),key="item-3"))!!))
    }

    @Test fun capAndUnknownKeysCannotSpillIntoTheLaterExistingSubmitFlow() {
        val full = (1..8).map { "item-$it" }
        val tooMany = catUploadDraft(make("multiple","pick",full,key="item-9"))!!
        assertTrue(tooMany.getBoolean("limit"))
        assertFalse(tooMany.has("selected"))
        assertNull(catUploadDraft(make("multiple","pick",full,key="unlisted")))
        assertNull(catUploadDraft(make("multiple","pick",full,key=57)))
        assertNull(catUploadDraft(make("multiple","submit",listOf("item-1", "item-2"))))
        assertNull(catUploadDraft(make("single","pick",full,key="item-1")))
    }

    @Test fun interimIncompleteDraftDoesNotMeanItIsSubmittable() {
        val base = listOf("item-1")
        val toggled = catUploadDraft(make("multiple","unknown",base))!!
        assertTrue(toggled.getBoolean("unknown"))
        val reverted = catUploadDraft(make("multiple","unknown",selected(toggled),unknown=true))!!
        val final = catUploadPlan(make("multiple","unused",selected(reverted))
            .put("kind","selection").put("unknown",reverted.getBoolean("unknown")))
        assertFalse(final.getBoolean("valid"))
    }
}
