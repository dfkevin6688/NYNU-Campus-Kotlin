package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.home.utilityProjection
import cn.nynu.campusdemo.feature.laundry.laundryStores
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.water.waterDaily

class UtilityProjectionTest {
    @Test fun onlyReadModelsInTheirOwnModule() {
        for ((module, op) in listOf(
            "water" to "start", "water" to "order", "ujing" to "createOrder",
            "ujing" to "bills", "tasks" to "status", "ujing" to "pay"
        )) assertNull(utilityProjection(module, op, JSONObject()))
    }

    @Test fun matchesCampusAndUnitIncludingCompactNames() {
        val stores = JSONArray()
        listOf("西区8-4B1", "西区-8A4楼1", "东区8号楼4楼1", "西区11号楼-2楼1",
            "中区-7B5楼1", "西区-7B5楼1").forEachIndexed { index, name ->
            stores.put(JSONObject().put("id", index + 1).put("name", name))
        }
        fun check(building: String, expected: String) {
            val input = JSONObject().put("building", building).put("stores", stores)
            val rows = utilityProjection("ujing", "stores", input)!!.getJSONArray("rows")
            assertEquals(1, rows.length())
            assertEquals(expected, rows.getJSONObject(0).getString("id"))
        }
        check("西区 8B", "1")
        check("西区 8A", "2")
        check("东区 8号楼", "3")
        check("西区 11号楼", "4")
        check("中区 7B", "5")
        check("西区 7B", "6")
    }

    @Test fun incompleteCountsDoNotAppearAsOccupied() {
        val types = JSONArray().put(JSONObject().put("category", 1).put("access", " ").put("num", "1"))
        val stores = JSONArray().put(JSONObject().put("id", "a").put("name", "西区8-4B1").put("storeInfo", types))
        val row = laundryStores(JSONObject().put("building", "西区 8B").put("stores", stores))
            .getJSONArray("rows").getJSONObject(0)
        assertEquals(JSONObject.NULL, row.get("free"))
        assertEquals(1, row.getInt("total"))
    }

    private val day = LocalDate.of(2026, 12, 13)
    private val start = day.atStartOfDay(campusZone).toEpochSecond()
    private fun bill(id: String, time: Long) =
        JSONObject().put("id", id).put("ctime", time.toString()).put("payment", "1.25")

    @Test fun stringAmountsAndPageOverlapAreHandledBeforeOrdering() {
        val first = JSONArray().put(bill("a", start + 5)).put(bill("b", start + 4)).put(bill("c", start + 1))
        val second = JSONArray().put(bill("a", start + 5)).put(bill("d", start))
        val total = waterDaily(day) { JSONObject().put("code", 0).put("data", if (it == 1) first else second) }
        assertEquals(500L, total.getLong("cents"))
    }

    @Test fun outOfOrderOrMissingStatusCannotReportZero() {
        val rows = JSONArray().put(bill("a", start - 1)).put(bill("b", start))
        assertEquals(-999, waterDaily(day) { JSONObject().put("code", 0).put("data", rows) }.getInt("code"))
        assertEquals(-999, waterDaily(day) { JSONObject().put("data", JSONArray()) }.getInt("code"))
    }
}
