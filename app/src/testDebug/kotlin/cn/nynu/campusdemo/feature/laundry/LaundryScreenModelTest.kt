package cn.nynu.campusdemo.feature.laundry

import androidx.compose.ui.unit.Dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Synthetic JVM tests for pure nearby-screen labels and layout rules. */
class LaundryScreenModelTest {
    @Test fun floorLabelsCoverAllKnownForms() {
        assertEquals("全部楼层", laundryFloorName(""))
        assertEquals("楼层待确认", laundryFloorName("unknown"))
        assertEquals("5楼", laundryFloorName("5"))
    }

    @Test fun emptyTextFollowsOtherFloorAndUnknownRules() {
        val other = LaundryNearbyState(area = LaundryArea.EAST, building = "其他", floor = "2")
        assertEquals("暂未查到其他洗衣点。", emptyNearbyText(other))
        val floor = LaundryNearbyState(area = LaundryArea.WEST, building = "7A", floor = "5")
        assertEquals("5 楼暂未查到洗衣点，可切换楼层或扫码查看。", emptyNearbyText(floor))
        val unknown = LaundryNearbyState(area = LaundryArea.WEST, building = "7A", floor = "unknown")
        assertEquals("楼层待确认的洗衣点暂未查到，可切换楼层或扫码查看。", emptyNearbyText(unknown))
        val all = LaundryNearbyState(area = LaundryArea.WEST, building = "7A", floor = "")
        assertEquals("当前条件下暂未查到洗衣点，可换一栋楼或扫码查看。", emptyNearbyText(all))
    }

    @Test fun columnsDependOnWidthAndFontScale() {
        assertEquals(2, laundryColumns(Dp(600f), 1f))
        assertEquals(2, laundryColumns(Dp(360f), 1f))
        assertEquals(1, laundryColumns(Dp(260f), 1f))
        assertEquals(1, laundryColumns(Dp(360f), 1.5f))
        assertEquals(2, laundryColumns(Dp(360f), 0.5f))
    }
}
