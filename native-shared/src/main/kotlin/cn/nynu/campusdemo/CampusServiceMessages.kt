package cn.nynu.campusdemo

/** Presentation only. Callers retain the original request, total, and success handling. */
object CampusServiceMessages {
    private val laundryLabels = mapOf(
        0 to "",
        401 to "U净登录已过期，请重新登录",
        429 to "请求太频繁，请稍后重试",
        1002 to "请求参数不对",
        2005 to "洗衣机已停用（每日 22:30–次日 06:00），请 06:00 后再使用",
        1614 to "U净未返回此洗衣房的汇总状态（1614），可扫码查单台",
        -999 to "U净返回了无法读取的结果",
    )

    private val waterLabels = mapOf(
        0 to "",
        -15 to "这台设备正在被别人使用，换一台或等一会儿",
        -2 to "上一次接水还没结算，请到饮水机上按「结算」键",
        -21 to "需要重新登录",
        -88 to "还没有开通支付宝免密，请先在慧生活798 里开通",
        -87 to "免密签约已过期，请重新签约",
        -98 to "操作太频繁，稍后再试",
        -99 to "登录已过期，请重新登录",
    )

    @JvmStatic fun laundry(code: Int, supplied: String?): String = label(laundryLabels, code, supplied)
    @JvmStatic fun water(code: Int, supplied: String?): String = label(waterLabels, code, supplied)

    private fun label(known: Map<Int, String>, code: Int, supplied: String?): String =
        known[code] ?: if (supplied.isNullOrEmpty()) "操作失败（$code）" else supplied
}
