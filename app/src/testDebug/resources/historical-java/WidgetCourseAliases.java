package cn.nynu.campusdemo;

/** Built-in aliases for narrow widget cells only; never change stored course titles. */
final class WidgetCourseAliases {
    private WidgetCourseAliases() {}

    static String displayName(String original) {
        String name = original.trim();
        // Match the entire title so different course levels or suffixes stay distinct.
        String key = name.replaceFirst("^\\[[0-9]{7,8}\\]\\s*", "");
        switch (key.replace('－', '-').replace('—', '-')) {
            case "高等数学": return "高数";
            case "大学物理": return "大物";
            case "大学英语": return "英语";
            case "大学英语三":
            case "大学英语（三）":
            case "大学英语(三)": return "英语三";
            case "数字电子技术": return "数电技术";
            case "概率论与数理统计": return "概率统计";
            case "中国近现代史纲要": return "近代史纲要";
            case "毛泽东思想和中国特色社会主义理论体系概论": return "毛概";
            // NYNU labor-course catalogue; display only.
            case "果蔬种植与管理":
            case "设施栽培":
            case "露地栽培":
            case "食用菌栽培":
            case "昆虫标本采集与制作":
            case "植物标本的采集与制作":
            case "校园环境害虫调查及防治":
            case "手机维修":
            case "服装的初步设计与加工":
            case "陶艺欣赏与创作":
            case "中国剪纸艺术欣赏与创作":
            case "插花与现代家政":
            case "茶艺与茶道":
            case "现代家庭生活艺术-酒水与咖啡品鉴制作":
            case "计算机维护":
            case "运动营养配餐":
            case "球拍维护":
            case "毛绒玩具手工":
            case "创意家居用品制作":
            case "传统发酵食品制作": return "劳动课";
            default: return name;
        }
    }
}
