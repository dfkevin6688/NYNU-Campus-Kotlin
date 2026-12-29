package cn.nynu.campusdemo.feature.laundry

import org.json.JSONObject

/** Local U净 catalogue and result display. The caller retains all external operations and permissions. */
internal object HostLaundryReadUi {
    private val BUILDING = Regex("(?:[东中西]区-?)?[1-9][0-9]{0,2}[A-Z]?")
    private val IDENTIFIER = Regex("[A-Za-z0-9_-]{1,128}")
    private val DISPLAY_IDS = listOf("orderId", "deviceId", "storeId", "serviceSubjectId")

    fun interface Building {
        @Throws(Exception::class)
        fun read(keyword: String): JSONObject
    }

    fun interface Nearby {
        @Throws(Exception::class)
        fun read(): JSONObject
    }

    fun interface Availability {
        @Throws(Exception::class)
        fun read(store: String, type: Int, name: String): JSONObject
    }

    fun interface Programs {
        @Throws(Exception::class)
        fun read(device: String): JSONObject
    }

    class Reply(val response: JSONObject?, val payload: JSONObject?, val issue: String = "")

    @JvmStatic
    fun handles(operation: String?): Boolean = when (operation) {
        "buildingStores", "eastNearbyStores", "storeAvailability", "programs" -> true
        else -> false
    }

    @JvmStatic
    @Throws(Exception::class)
    fun query(
        operation: String,
        args: JSONObject,
        building: Building,
        nearby: Nearby,
        availability: Availability,
        programs: Programs,
    ): Reply {
        return when (operation) {
            "buildingStores" -> {
                val keyword = args.optString("keyword").trim { it <= ' ' }
                if (!BUILDING.matches(keyword)) return reject("请先选择具体宿舍楼")
                catalogue(building.read(keyword))
            }
            "eastNearbyStores" -> catalogue(nearby.read())
            "storeAvailability" -> {
                val store = args.optString("storeId")
                if (!IDENTIFIER.matches(store)) return reject("洗衣房编号无效")
                val response = availability.read(store, args.optInt("deviceTypeId", 0), args.optString("name", ""))
                val raw = response.optJSONObject("data")
                Reply(response, raw?.let { JSONObject().put("devices", it.optJSONArray("devices")) })
            }
            "programs" -> {
                val device = args.optString("deviceId")
                if (!IDENTIFIER.matches(device)) return reject("洗衣机编号无效")
                val response = programs.read(device)
                Reply(response, response.optJSONObject("data"))
            }
            else -> reject("当前操作暂未开放")
        }
    }

    /** Only the existing, already accepted success branch can supply a display payload here. */
    @JvmStatic
    fun publishApprovedDisplay(
        operation: String, payload: JSONObject?, display: JSONObject, initialIssue: String? = "",
    ): String? {
        if (payload == null) return "U净返回的数据缺少必要信息"
        when (operation) {
            "scan" -> payload.remove("mobile")
            "programs" -> payload.remove("storeMobile")
        }
        for (id in DISPLAY_IDS) {
            if (!payload.isNull(id)) payload.put(id, payload.optString(id))
        }
        display.put("result", payload)
        return initialIssue
    }

    @JvmStatic
    fun replyScript(id: String, data: JSONObject, issue: String): String =
        "window.ujingResult?.(${JSONObject.quote(id)},$data,${JSONObject.quote(issue)})"

    private fun reject(issue: String) = Reply(null, null, issue)

    private fun catalogue(response: JSONObject) =
        Reply(response, LaundryCatalogue.snapshot(response.optJSONObject("data")))
}
