package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** 地图投稿选点状态机的合成用例：坐标顺序、非有限值拦截、选点模式与状态重置。 */
class CampusMapLocationPickTest {
    private val originLon = 112.48
    private val originLat = 32.97
    private val manifest = CampusMapManifest(
        schema = 1, version = "pick-test", demo = true,
        originLon = originLon, originLat = originLat,
        zones = emptyList(), buildings = emptyList(), roomIndex = emptyList(), checksums = emptyMap(),
    )

    private fun candidate() = MapTapCandidate(
        kind = TapCandidateKind.BUILDING, key = "b:1", buildingId = 1, buildingPkg = 1,
        zoneName = "central", buildingName = "测试楼",
    )

    @Test fun beginLocationPickMapsLongitudeToXLatitudeToY() {
        val lat = originLat + 0.001
        val lon = originLon + 0.002
        val expectedX = 0.002 * 111320.0 * cos(Math.toRadians(originLat))
        val expectedY = 0.001 * 110540.0
        val state = CampusMapUiState(manifest = manifest).withLocationPickStarted(manifest, lat, lon)
        assertTrue(state.locationPickMode)
        assertEquals(expectedX.toFloat(), state.pickedX!!, 0.05f)
        assertEquals(expectedY.toFloat(), state.pickedY!!, 0.05f)
        // 明确区分经纬度轴：纬度只进入局部 y（约 110.54m），经度只进入局部 x（约 186.7m）。
        assertEquals(110.54f, state.pickedY!!, 0.05f)
        assertTrue(state.pickedX!! > 180f)
        // 与投影器公开调用契约一致（lon, lat 顺序）。
        val direct = CampusLocationProjector(originLon, originLat).wgsToLocal(lon, lat)!!
        assertEquals(direct[0].toFloat(), state.pickedX!!, 0.001f)
        assertEquals(direct[1].toFloat(), state.pickedY!!, 0.001f)
    }

    @Test fun beginLocationPickResetsConflictingBrowseState() {
        val initial = CampusMapUiState(
            loading = false, manifest = manifest, searchOpen = true, query = "图书馆",
            tapCandidates = listOf(candidate()), navPick = NavPickTarget.START,
            notice = "提示", locationNotice = "定位提示",
            selectedBuildingId = 3, selectedPointId = 4, selectedPanoramaId = "scene-1", selectedPkg = 5,
            floorLevel = 2, roomName = "304", roomLevel = 2, roomKey = "room-key",
        )
        val state = initial.withLocationPickStarted(manifest, originLat, originLon)
        assertTrue(state.locationPickMode)
        assertEquals(0f, state.pickedX!!, 0.001f)
        assertEquals(0f, state.pickedY!!, 0.001f)
        assertFalse(state.searchOpen)
        assertEquals("", state.query)
        assertTrue(state.tapCandidates.isEmpty())
        assertNull(state.navPick)
        assertNull(state.notice)
        assertNull(state.locationNotice)
        assertEquals(0, state.selectedBuildingId)
        assertEquals(0, state.selectedPointId)
        assertEquals("", state.selectedPanoramaId)
        assertEquals(0, state.selectedPkg)
        assertNull(state.floorLevel)
        assertNull(state.roomName)
        assertNull(state.roomLevel)
        assertNull(state.roomKey)
    }

    @Test fun nonFiniteInitialCoordinatesDoNotPresetMarkerAndStillEnterPickMode() {
        val samples: List<Triple<Double?, Double?, CampusMapManifest?>> = listOf(
            Triple(Double.NaN, originLon, manifest),
            Triple(Double.POSITIVE_INFINITY, originLon, manifest),
            Triple(originLat, Double.NEGATIVE_INFINITY, manifest),
            Triple(null, originLon, manifest),
            Triple(originLat, null, manifest),
            Triple(originLat, originLon, null),
        )
        for ((lat, lon, m) in samples) {
            val state = CampusMapUiState(manifest = m).withLocationPickStarted(m, lat, lon)
            assertTrue(state.locationPickMode)
            assertNull(state.pickedX)
            assertNull(state.pickedY)
            val picked = state.withPickedMapLocation(12.5f, -3.5f)
            assertEquals(12.5f, picked.pickedX!!, 0.001f)
            assertEquals(-3.5f, picked.pickedY!!, 0.001f)
        }
    }

    @Test fun pickMapLocationRequiresPickModeAndFiniteCoordinates() {
        val browsing = CampusMapUiState(locationPickMode = false, pickedX = 1f, pickedY = 2f, selectedBuildingId = 7)
        assertSame(browsing, browsing.withPickedMapLocation(3f, 4f))
        assertEquals(1f, browsing.pickedX!!, 0.001f)
        assertEquals(2f, browsing.pickedY!!, 0.001f)

        val picking = browsing.copy(locationPickMode = true)
        val updated = picking.withPickedMapLocation(15.25f, -8.5f)
        assertTrue(updated.locationPickMode)
        assertEquals(15.25f, updated.pickedX!!, 0.001f)
        assertEquals(-8.5f, updated.pickedY!!, 0.001f)
        assertEquals(7, updated.selectedBuildingId)

        assertSame(updated, updated.withPickedMapLocation(Float.NaN, 5f))
        assertSame(updated, updated.withPickedMapLocation(5f, Float.NaN))
        assertSame(updated, updated.withPickedMapLocation(Float.POSITIVE_INFINITY, 5f))
        assertSame(updated, updated.withPickedMapLocation(5f, Float.NEGATIVE_INFINITY))
        assertEquals(15.25f, updated.pickedX!!, 0.001f)
        assertEquals(-8.5f, updated.pickedY!!, 0.001f)
    }
}
