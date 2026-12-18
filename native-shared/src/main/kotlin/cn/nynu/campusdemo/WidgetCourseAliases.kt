package cn.nynu.campusdemo

// Display-only abbreviations, never modify the stored title.
object WidgetCourseAliases {
    private val prefix = Regex("^\\[[0-9]{7,8}\\]\\s*")

    // Retain java.lang.String.trim() exactly for unchanged legacy callers.
    @JvmStatic fun displayName(original: String): String = alias(original.trim { it <= ' ' })

    // The native widget previously used Kotlin trim, including Unicode spaces.
    fun nativeDisplayName(original: String): String = alias(original.trim())

    private fun alias(name: String): String {
        return when (name.replaceFirst(prefix, "").replace('－', '-').replace('—', '-')) {
            "高等数学" -> "高数"
            "大学物理" -> "大物"
            "大学英语" -> "英语"
            "大学英语三",
            "大学英语（三）",
            "大学英语(三)" -> "英语三"
            "数字电子技术" -> "数电技术"
            "概率论与数理统计" -> "概率统计"
            "中国近现代史纲要" -> "近代史纲要"
            "毛泽东思想和中国特色社会主义理论体系概论" -> "毛概"
            "果蔬种植与管理",
            "设施栽培",
            "露地栽培",
            "食用菌栽培",
            "昆虫标本采集与制作",
            "植物标本的采集与制作",
            "校园环境害虫调查及防治",
            "手机维修",
            "服装的初步设计与加工",
            "陶艺欣赏与创作",
            "中国剪纸艺术欣赏与创作",
            "插花与现代家政",
            "茶艺与茶道",
            "现代家庭生活艺术-酒水与咖啡品鉴制作",
            "计算机维护",
            "运动营养配餐",
            "球拍维护",
            "毛绒玩具手工",
            "创意家居用品制作",
            "传统发酵食品制作" -> "劳动课"
            else -> name
        }
    }
}
