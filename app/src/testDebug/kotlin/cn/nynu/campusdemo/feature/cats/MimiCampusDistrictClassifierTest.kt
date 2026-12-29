package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiSightingsArea
import cn.nynu.campusdemo.feature.cats.mimiSuggestedArea

class MimiCampusDistrictClassifierTest {
    @Test fun recommendsEachInteriorDistrictFromSyntheticWgs84Coordinates() {
        assertEquals(MimiSightingsArea.West, mimiSuggestedArea(32.978, 112.474, 8.0))
        assertEquals(MimiSightingsArea.Central, mimiSuggestedArea(32.978, 112.483, 8.0))
        assertEquals(MimiSightingsArea.East, mimiSuggestedArea(32.978, 112.491, 8.0))
    }

    @Test fun leavesUncertaintyNearDistrictCutsForManualSelection() {
        assertNull(mimiSuggestedArea(32.978, 112.4790, 5.0))
        assertNull(mimiSuggestedArea(32.978, 112.48675, 5.0))
        assertNull(mimiSuggestedArea(32.978, 112.4787, 60.0))
        assertNull(mimiSuggestedArea(32.978, 112.4793, 60.0))
    }

    @Test fun rejectsCampusOuterEdgeAndOutsidePoints() {
        assertNull(mimiSuggestedArea(32.9796655, 112.4698016, 5.0))
        assertNull(mimiSuggestedArea(32.982, 112.468, 5.0))
        assertNull(mimiSuggestedArea(32.982, 112.497, 5.0))
        assertNull(mimiSuggestedArea(32.991, 112.482, 5.0))
    }

    @Test fun rejectsMissingInvalidAndInsufficientAccuracy() {
        assertNull(mimiSuggestedArea(null, 112.483, 8.0))
        assertNull(mimiSuggestedArea(32.978, null, 8.0))
        assertNull(mimiSuggestedArea(32.978, 112.483, null))
        assertNull(mimiSuggestedArea(32.978, 112.483, 0.0))
        assertNull(mimiSuggestedArea(32.978, 112.483, 50.001))
        assertNull(mimiSuggestedArea(32.978, 112.483, 51.0))
        assertNull(mimiSuggestedArea(Double.NaN, 112.483, 8.0))
        assertNull(mimiSuggestedArea(32.978, Double.POSITIVE_INFINITY, 8.0))
        assertNull(mimiSuggestedArea(32.978, 112.483, Double.NaN))
    }

    @Test fun acceptsAccuracyAtFiftyMetersOnlyWellInsideDistrict() {
        assertEquals(MimiSightingsArea.Central, mimiSuggestedArea(32.978, 112.483, 50.0))
        assertEquals(MimiSightingsArea.West, mimiSuggestedArea(32.978, 112.474, 8.0))
        assertEquals(MimiSightingsArea.East, mimiSuggestedArea(32.978, 112.491, 8.0))
    }
}
