package cn.nynu.campusdemo.feature.laundry

import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.UjingApi
import org.json.JSONObject

/**
 * 把现有 `UjingApi` 回包（`UjingApi.buildingStores`/`eastNearbyStores`/`storeAvailability` 的返回值）分类为
 * 模块读取回包。复用 `UjingApi.succeeded` 与 `CampusServiceMessages.laundry`，不新增错误协议：
 *  - `code == 401` → [LaundryReadReply.Unauthorized]（宿主须先完成 401 清理）；
 *  - 成功（0/200）→ [LaundryReadReply.Ok]（取 `data`）；
 *  - `code == 2005` 或 `msg` 含 `2005`/`已停用`/`22:30` → [LaundryReadReply.Unavailable]；
 *  - 其余失败 → [LaundryReadReply.Failed]（沿用现有文案；未知为空时给通用提示）。
 */
internal object LaundryReadReplies {
    private val stoppedHint = Regex("2005|已停用|22:30")

    fun from(response: JSONObject?): LaundryReadReply {
        if (response == null) return LaundryReadReply.Failed("U净没有返回结果，请稍后重试")
        val code = response.optInt("code", -999)
        if (code == 401) return LaundryReadReply.Unauthorized
        if (UjingApi.succeeded(response)) {
            return LaundryReadReply.Ok(response.optJSONObject("data") ?: JSONObject())
        }
        val supplied = response.optString("msg")
        val canonical = CampusServiceMessages.laundry(code, supplied)
        if (code == 2005 || stoppedHint.containsMatchIn(supplied)) {
            return LaundryReadReply.Unavailable(canonical.ifBlank { "U净当前暂停服务，请稍后再试" })
        }
        return LaundryReadReply.Failed(canonical.ifBlank { "U净请求失败，请稍后重试" })
    }
}
