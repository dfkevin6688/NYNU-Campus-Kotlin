package cn.nynu.campusdemo.feature.map

/** 楼栋终点候选道路的界面摘要（脱敏：只含道路编号/距离/路线长度与几何属性）。 */
internal data class NavEndpointCandidateInfo(
    val roadId: Int,
    val roadName: String,
    val highway: String,
    val distanceM: Float,
    val routeLengthM: Float?,
    val deadEnd: Boolean,
    val selected: Boolean,
)
