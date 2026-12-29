package cn.nynu.campusdemo.feature.home

import org.json.JSONObject
import cn.nynu.campusdemo.feature.laundry.laundryStores
import cn.nynu.campusdemo.feature.laundry.laundryStatus
import cn.nynu.campusdemo.feature.laundry.laundryModels
import cn.nynu.campusdemo.feature.laundry.laundrySaved
import cn.nynu.campusdemo.feature.laundry.laundryOptions
import cn.nynu.campusdemo.feature.laundry.laundryOrder
import cn.nynu.campusdemo.feature.water.waterBills
import cn.nynu.campusdemo.feature.water.waterBillDetail
import cn.nynu.campusdemo.feature.water.waterHomeSummary
import cn.nynu.campusdemo.feature.water.waterFlow
import cn.nynu.campusdemo.feature.water.waterSessions
import cn.nynu.campusdemo.feature.water.waterDevices
import cn.nynu.campusdemo.feature.water.waterFavoriteShelf
import cn.nynu.campusdemo.feature.water.waterDeviceState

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
