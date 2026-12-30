package cn.nynu.campusdemo.feature

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.roomSelectedTermLabel

class RoomSelectedTermLabelTest {
    @Test fun closedSelectorUsesSchoolYearAndOrdinalSemester() {
        assertEquals("2026–2027 · 第一学期", roomSelectedTermLabel("2026,0", "2026-2027学年第一学期"))
        assertEquals("2026–2027 · 第二学期", roomSelectedTermLabel("2026,1", "2026年春季"))
    }

    @Test fun unexpectedTermIdentifiersKeepTheirOfficialText() {
        assertEquals("馆方指定学期", roomSelectedTermLabel("2026,2", "馆方指定学期"))
        assertEquals("未选择", roomSelectedTermLabel("", "未选择"))
    }
}
