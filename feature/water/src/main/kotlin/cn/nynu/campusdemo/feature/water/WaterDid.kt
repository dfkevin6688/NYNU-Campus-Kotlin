package cn.nynu.campusdemo.feature.water

fun waterDidFrom(qr: String): String? {
    val text = qr.trim()
    Regex("/q/\\d+/(\\d{6,24})").find(text)?.groupValues?.getOrNull(1)?.let { return it }
    return text.takeIf { it.matches(Regex("\\d{10,24}")) }
}
