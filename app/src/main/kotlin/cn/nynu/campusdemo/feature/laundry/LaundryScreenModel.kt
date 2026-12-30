package cn.nynu.campusdemo.feature.laundry

import androidx.compose.ui.unit.Dp

internal fun emptyNearbyText(nearby: LaundryNearbyState): String = when {
    nearby.other -> "暂未查到其他洗衣点。"
    nearby.floor.isNotEmpty() && nearby.floor != "unknown" -> "${nearby.floor} 楼暂未查到洗衣点，可切换楼层或扫码查看。"
    nearby.floor == "unknown" -> "楼层待确认的洗衣点暂未查到，可切换楼层或扫码查看。"
    else -> "当前条件下暂未查到洗衣点，可换一栋楼或扫码查看。"
}

/** Two card columns when the available width fits two 250dp-equivalent cards at the current font scale. */
internal fun laundryColumns(width: Dp, fontScale: Float): Int =
    if (width.value - 32f < 250f * fontScale.coerceAtLeast(1f)) 1 else 2
