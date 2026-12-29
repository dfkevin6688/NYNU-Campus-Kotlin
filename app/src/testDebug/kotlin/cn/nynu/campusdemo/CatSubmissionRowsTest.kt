package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catSubmissionRows

class CatSubmissionRowsTest {
    @Test
    fun mapsBasicFieldsAndMissingTextAsEmpty() {
        val input = JSONObject().put("items", JSONArray().apply {
            put(JSONObject().apply {
                put("cat_name", "小猫")
                put("status", "approved")
                put("caption", "可爱")
                put("created_at", "2024-01-02T03:04:05Z")
                put("thumbKey", "thumb-1")
                put("photo_id", "photo-1")
                put("id", 99)
            })
            put(JSONObject().apply {
                put("status", "pending")
            })
        })

        val rows = catSubmissionRows(input).getJSONArray("rows")
        assertEquals(2, rows.length())

        val row0 = rows.getJSONObject(0)
        assertEquals(0, row0.getInt("index"))
        assertEquals("小猫", row0.getString("name"))
        assertEquals("已公开", row0.getString("label"))
        assertEquals("可爱", row0.getString("caption"))
        assertEquals("2024-01-02T03:04:05Z", row0.getString("created"))
        assertEquals("thumb-1", row0.getString("thumbKey"))
        assertFalse(row0.getBoolean("cancel"))
        assertEquals(7, row0.length())
        assertFalse(row0.has("photo_id"))
        assertFalse(row0.has("id"))

        val row1 = rows.getJSONObject(1)
        assertEquals(1, row1.getInt("index"))
        assertEquals("", row1.getString("name"))
        assertEquals("待公审", row1.getString("label"))
        assertEquals("", row1.getString("caption"))
        assertEquals("", row1.getString("created"))
        assertEquals("", row1.getString("thumbKey"))
        assertFalse(row1.getBoolean("cancel"))
        assertEquals(7, row1.length())
    }

    @Test
    fun mapsStatusLabelsAndKeepsUnknownStatus() {
        val statuses = listOf<String?>("pending", "approved", "rejected", "cancelled", "other", null)
        val items = JSONArray()
        for (i in statuses.indices) {
            val status = statuses[i]
            val item = JSONObject().apply {
                put("cat_name", "cat$i")
                if (status != null) {
                    put("status", status)
                }
            }
            items.put(item)
        }

        val rows = catSubmissionRows(JSONObject().put("items", items)).getJSONArray("rows")
        assertEquals(6, rows.length())
        assertEquals("待公审", rows.getJSONObject(0).getString("label"))
        assertEquals("已公开", rows.getJSONObject(1).getString("label"))
        assertEquals("未通过", rows.getJSONObject(2).getString("label"))
        assertEquals("已撤销", rows.getJSONObject(3).getString("label"))
        assertEquals("other", rows.getJSONObject(4).getString("label"))
        assertEquals("", rows.getJSONObject(5).getString("label"))
    }

    @Test
    fun cancelsOnlyPendingWithNonEmptyStringPhotoId() {
        val items = JSONArray().apply {
            put(JSONObject().apply {
                put("status", "pending")
                put("photo_id", "p1")
            })
            put(JSONObject().apply {
                put("status", "pending")
                put("photo_id", "")
            })
            put(JSONObject().apply {
                put("status", "pending")
            })
            put(JSONObject().apply {
                put("status", "pending")
                put("photo_id", JSONObject.NULL)
            })
            put(JSONObject().apply {
                put("status", "pending")
                put("photo_id", 123)
            })
            put(JSONObject().apply {
                put("status", "approved")
                put("photo_id", "p2")
            })
            put(JSONObject().apply {
                put("status", "rejected")
                put("photo_id", "p3")
            })
            put(JSONObject().apply {
                put("status", "cancelled")
                put("photo_id", "p4")
            })
            put(JSONObject().apply {
                put("photo_id", "p5")
            })
            put(JSONObject().apply {
                put("status", "PENDING")
                put("photo_id", "p6")
            })
        }

        val rows = catSubmissionRows(JSONObject().put("items", items)).getJSONArray("rows")
        assertEquals(10, rows.length())
        assertTrue(rows.getJSONObject(0).getBoolean("cancel"))
        for (i in 1 until 10) {
            assertFalse("index=$i", rows.getJSONObject(i).getBoolean("cancel"))
        }
    }

    @Test
    fun skipsNonObjectItemsAndHandlesEmptyOrMissingItems() {
        val items = JSONArray().apply {
            put("not-an-object")
            put(JSONObject().apply {
                put("cat_name", "A")
            })
            put(123)
            put(JSONObject().apply {
                put("cat_name", "B")
            })
            put(JSONObject.NULL)
            put(JSONArray().put("nested"))
        }

        val rows = catSubmissionRows(JSONObject().put("items", items)).getJSONArray("rows")
        assertEquals(2, rows.length())
        assertEquals(1, rows.getJSONObject(0).getInt("index"))
        assertEquals("A", rows.getJSONObject(0).getString("name"))
        assertEquals(3, rows.getJSONObject(1).getInt("index"))
        assertEquals("B", rows.getJSONObject(1).getString("name"))

        val emptyRows = catSubmissionRows(JSONObject().put("items", JSONArray())).getJSONArray("rows")
        assertEquals(0, emptyRows.length())

        val missingRows = catSubmissionRows(JSONObject()).getJSONArray("rows")
        assertEquals(0, missingRows.length())
    }
}
