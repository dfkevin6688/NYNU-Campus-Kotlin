package cn.nynu.campusdemo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import cn.nynu.campusdemo.feature.water.flowCupHalo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The enamel cup is drawn inside the spout block, so the block colour is its outline in both
 * the idle home-card icon and the pouring state. Dark mode's casing colour (#B9E3EB) is almost
 * the same as the recessed panel (#B4E4ED); the halo must stay near-white in both themes so the
 * cup under the tap remains visible.
 */
class WaterCupHaloTest {
    private val panel = Color(0xFFB4E4ED)
    private val darkCasing = Color(0xFFB9E3EB)
    private val cup = Color(0xFF70DAEF)

    @Test fun haloIsBrightInBothThemes() {
        assertEquals(Color(0xFFFBFFFF), flowCupHalo(false))
        assertEquals(Color(0xFFF2FDFF), flowCupHalo(true))
        for (dark in listOf(false, true)) {
            val halo = flowCupHalo(dark)
            assertTrue("halo must be near-white in dark=$dark", halo.luminance() > .9f)
            assertTrue("halo must stand out from the panel", halo.luminance() - panel.luminance() > .2f)
            assertTrue("halo must stand out from the cup", halo.luminance() - cup.luminance() > .3f)
        }
    }

    @Test fun darkCasingAloneWouldNotOutlineTheCup() {
        // Regression guard: the old dark-mode outline (milk = #B9E3EB) nearly matched the panel.
        assertTrue(kotlin.math.abs(darkCasing.luminance() - panel.luminance()) < .05f)
        assertTrue(flowCupHalo(true).luminance() - darkCasing.luminance() > .2f)
    }
}
