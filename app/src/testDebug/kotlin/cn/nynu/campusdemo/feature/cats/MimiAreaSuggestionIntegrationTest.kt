package cn.nynu.campusdemo.feature.cats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiUploadArea
import cn.nynu.campusdemo.feature.cats.MimiUploadGps
import cn.nynu.campusdemo.feature.cats.mimiUploadSuggestArea

/** Verifies the provisional three-district classifier is wired as the upload suggestion source. */
class MimiAreaSuggestionIntegrationTest {
    private fun gps(latitude: Double, longitude: Double, accuracy: Double?) =
        MimiUploadGps.read(latitude, longitude, accuracy)!!

    @Test fun clearInCampusPointsMapToTentativeThreeDistricts() {
        assertEquals(MimiUploadArea.West, mimiUploadSuggestArea(gps(32.978, 112.474, 8.0)))
        assertEquals(MimiUploadArea.Central, mimiUploadSuggestArea(gps(32.978, 112.483, 8.0)))
        assertEquals(MimiUploadArea.East, mimiUploadSuggestArea(gps(32.978, 112.491, 8.0)))
    }

    @Test fun ambiguousOutsideAndInaccuratePointsStayManual() {
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.4790, 5.0)))
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.48675, 5.0)))
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.4787, 60.0)))
        assertNull(mimiUploadSuggestArea(gps(32.982, 112.468, 5.0)))
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.483, 51.0)))
        // 相机 EXIF 缺失精度时按 50 米保守估算：区域内部仍可自动判区，近边界/校外仍为 null。
        assertEquals(MimiUploadArea.Central, mimiUploadSuggestArea(gps(32.978, 112.483, null)))
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.4790, null)))
        assertEquals(MimiUploadArea.West, mimiUploadSuggestArea(gps(32.97554, 112.47514, null)))
        assertNull(mimiUploadSuggestArea(gps(32.978, 112.468, null)))
    }
}
