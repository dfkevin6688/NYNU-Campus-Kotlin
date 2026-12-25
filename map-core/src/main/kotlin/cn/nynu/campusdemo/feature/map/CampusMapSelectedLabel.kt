package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/** 选中地点名称胶囊的背景透明度（0=全透明，1=不透明）：留一点底图可见，又不影响文字对比度。 */
const val SELECTED_PILL_ALPHA = 0.84f

/** 选中地点胶囊的落位结果；[below] 表示胶囊在圆点下方，否则在上方。 */
data class SelectedLabelPlacement(
    val pill: Rect,
    val textTopLeft: Offset,
    val below: Boolean,
)

/**
 * 为选中地点的名称胶囊选址：胶囊永远不与地点圆点相交（优先在圆点正上方，放不下翻到下方，
 * 仍与已占用区域冲突时再左右微移），并尽量避开 [reserved] 里已占用的矩形（其它标签/图标/屋顶标记）。
 * 圆点不在可视裁剪区内、或胶囊比视口还宽时返回 null（此时只画圆点、不画胶囊）。
 *
 * @param dot 地点圆点的屏幕坐标（也是胶囊的避让锚点）
 * @param textWidth/textHeight 文字排版尺寸（像素）
 * @param dp 1dp 对应的像素数（由 DrawScope 传入）
 */
fun placeSelectedLabel(
    dot: Offset,
    textWidth: Float,
    textHeight: Float,
    w: Float,
    h: Float,
    dp: Float,
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
    reserved: List<Rect> = emptyList(),
): SelectedLabelPlacement? {
    if (!dot.x.isFinite() || !dot.y.isFinite() || !textWidth.isFinite() || !textHeight.isFinite()) return null
    val padH = 6f * dp
    val padV = 3f * dp
    val pillW = textWidth + padH * 2
    val pillH = textHeight + padV * 2
    val gap = 14f * dp
    val margin = 4f * dp
    val areaTop = avoidTop + margin
    val areaBottom = h - avoidBottom - margin
    if (dot.x < 0f || dot.x > w || dot.y < areaTop || dot.y > areaBottom) return null
    if (pillW > w - margin * 2 || pillH > areaBottom - areaTop) return null
    val centered = (dot.x - pillW / 2f).coerceIn(margin, w - margin - pillW)
    val step = pillW * 0.55f + 6f * dp
    val all = ArrayList<Pair<Boolean, Rect>>(6)
    for (below in listOf(false, true)) {
        val top = if (below) dot.y + gap else dot.y - gap - pillH
        if (top < areaTop || top + pillH > areaBottom) continue
        for (s in floatArrayOf(0f, 1f, -1f)) {
            val left = (centered + s * step).coerceIn(margin, w - margin - pillW)
            all.add(below to Rect(left, top, left + pillW, top + pillH))
        }
    }
    if (all.isEmpty()) return null
    // 圆点禁布区：圆点半径约 9dp，再留一点余量；上下间隔 14dp 已保证不相交，这里再兜底一次。
    val keepOut = Rect(dot.x - 11f * dp, dot.y - 11f * dp, dot.x + 11f * dp, dot.y + 11f * dp)
    val slack = 2f * dp
    val chosen = all.firstOrNull { (_, rect) ->
        !rect.overlaps(keepOut) && reserved.none { it.overlaps(rect.inflate(slack)) }
    } ?: all.firstOrNull { (_, rect) -> !rect.overlaps(keepOut) }
    if (chosen == null) return null
    val (below, rect) = chosen
    return SelectedLabelPlacement(rect, Offset(rect.left + padH, rect.top + padV), below)
}
