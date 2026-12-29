package cn.nynu.campusdemo.feature.library

import org.json.JSONArray
import org.json.JSONObject

internal data class BookQuery(
    val keyword: String,
    val sort: String = "relevance",
    val years: Int = 0,
    val location: String = ""
) {
    fun request(page: Int, year: Int): JSONObject {
        val q = keyword.trim()
        require(q.isNotEmpty() && q.length <= 256) { "keyword must be 1..256 after trim" }
        require(page >= 1) { "page must be >= 1" }
        require(sort == "relevance" || sort == "publishYear" || sort == "title") { "invalid sort" }
        require(years == 0 || years == 5 || years == 10) { "invalid years" }

        return JSONObject().apply {
            put("docCode", JSONArray().put(JSONObject.NULL))
            put("litCode", JSONArray())
            put("searchFieldContent", q)
            put("searchField", "keyWord")
            put("matchMode", "2")
            put("resourceType", JSONArray())
            put("subject", JSONArray())
            put("discode1", JSONArray())
            put("publisher", JSONArray())
            put("locationId", if (location.isEmpty()) JSONArray() else JSONArray().put(location))
            put("collectionName", JSONArray())
            put("author", JSONArray())
            put("langCode", JSONArray())
            put("countryCode", JSONArray())
            put("publishBegin", if (years == 0) JSONObject.NULL else year - years)
            put("publishEnd", JSONObject.NULL)
            put("coreInclude", JSONArray())
            put("ddType", JSONArray())
            put("verifyStatus", JSONArray())
            put("group", JSONArray())
            put("sortField", sort)
            put("sortClause", JSONObject.NULL)
            put("page", page)
            put("rows", 10)
            put("onlyOnShelf", JSONObject.NULL)
            put("campusId", JSONArray())
            put("curLocationId", JSONArray())
            put("eCollectionIds", JSONArray())
            put("kindNo", JSONArray())
            put("libCode", JSONArray())
            put("neweCollectionIds", JSONArray())
            put("searchItems", JSONObject.NULL)
            put("newCoreInclude", JSONArray())
            put("customSub", JSONArray())
            put("customSub0", JSONArray())
            put("indexSearch", 1)
        }
    }
}
