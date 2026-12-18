package cn.nynu.campusdemo

import org.json.JSONObject

internal fun utilityProjection(module: String, op: String, input: JSONObject): JSONObject? = when (module) {
    "ujing" -> when (op) {
        "stores" -> laundryStores(input)
        "status" -> laundryStatus(input)
        "models" -> laundryModels(input)
        "saved" -> laundrySaved(input)
        "options" -> laundryOptions(input)
        "order" -> laundryOrder(input)
        else -> null
    }
    "water" -> when (op) {
        "bills" -> waterBills(input)
        "billDetail" -> waterBillDetail(input)
        "homeSummary" -> waterHomeSummary(input)
        "flow" -> waterFlow(input)
        "sessions" -> waterSessions(input)
        "devices" -> waterDevices(input)
        "favoriteShelf" -> waterFavoriteShelf(input)
        "status" -> waterDeviceState(input)
        else -> null
    }
    else -> null
}
