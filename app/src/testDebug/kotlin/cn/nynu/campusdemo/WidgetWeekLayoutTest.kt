package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetWeekSlot

import cn.nynu.campusdemo.widget.widgetPeriodLabel

import cn.nynu.campusdemo.widget.WIDGET_PERIOD_TEXT_DP

import cn.nynu.campusdemo.widget.WIDGET_PERIOD_WIDTH_DP

import cn.nynu.campusdemo.widget.WIDGET_WEEK_MAX_SLOTS

import cn.nynu.campusdemo.widget.WIDGET_WEEK_OVERFLOW_SLOT

import cn.nynu.campusdemo.widget.WIDGET_WEEK_SLOTS

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetWeekLayoutTest {
    private fun layout(name: String): String {
        val candidates = listOf(
            File("src/main/res/layout/$name"),
            File("app/src/main/res/layout/$name")
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Missing layout $name (cwd=${File("").absolutePath})")
    }

    @Test fun pairedPeriodLabelsStopAtPeriodTenAndKeepLegalEleventhPeriodInOverflowRow() {
        assertEquals(
            listOf("1–2", "3–4", "5–6", "7–8", "9–10"),
            (0 until WIDGET_WEEK_SLOTS).map(::widgetPeriodLabel)
        )
        assertEquals("9–10", widgetPeriodLabel(4))
        assertEquals("11+", widgetPeriodLabel(WIDGET_WEEK_OVERFLOW_SLOT))
        assertEquals("", widgetPeriodLabel(WIDGET_WEEK_MAX_SLOTS))
        assertEquals(5, WIDGET_WEEK_SLOTS)
        assertEquals(6, WIDGET_WEEK_MAX_SLOTS)
        // The portal publishes 11 slots and imported rows can carry later periods; never drop them.
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3, 3, 4, 4), (1..10).map { widgetWeekSlot(it) })
        assertEquals(WIDGET_WEEK_OVERFLOW_SLOT, widgetWeekSlot(11))
        assertEquals(WIDGET_WEEK_OVERFLOW_SLOT, widgetWeekSlot(24))
        assertEquals(null, widgetWeekSlot(0))
    }

    @Test fun periodColumnUsesFixedDpWidthAndDpTypeSoFontScaleCannotClip() {
        assertEquals(10f, WIDGET_PERIOD_TEXT_DP, 0f)
        assertTrue("Period column must stay wide enough for two digits", WIDGET_PERIOD_WIDTH_DP >= 32)
        for (name in listOf("widget_week_row.xml", "widget_week_head_row.xml")) {
            val xml = layout(name)
            val period = Regex("<TextView[^>]*android:id=\"@\\+id/week_period\"[^>]*/>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.value ?: error("$name has no week_period TextView")
            assertTrue("$name width", period.contains("android:layout_width=\"${WIDGET_PERIOD_WIDTH_DP}dp\""))
            assertTrue("$name text unit must be dp", period.contains("android:textSize=\"10dp\""))
            assertFalse("$name must not scale period text with sp", period.contains("android:textSize=\"10sp\""))
            assertTrue("$name single line", period.contains("android:maxLines=\"1\""))
            assertTrue("$name disables ellipsis", period.contains("android:ellipsize=\"none\""))
            assertTrue("$name compact padding", period.contains("android:paddingStart=\"0dp\"") &&
                period.contains("android:paddingEnd=\"0dp\""))
        }
    }
}
