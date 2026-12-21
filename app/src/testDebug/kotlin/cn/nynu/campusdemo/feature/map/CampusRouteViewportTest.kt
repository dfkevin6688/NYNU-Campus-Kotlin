package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusRouteViewportTest {
    @Test fun crossZoneRouteKeepsBothEndsClearOfControls() {
        val route = MapBounds(-700f, -400f, 1050f, 520f)
        val cam = requireNotNull(MapCameraMath.fitRoute(route, 640f, 1380f, 48f, 176f, 620f, 128f, 8f))
        assertTrue(MapCameraMath.screenX(route.minX, cam, 640f) >= 47.99f)
        assertTrue(MapCameraMath.screenX(route.maxX, cam, 640f) <= 464.01f)
        assertTrue(MapCameraMath.screenY(route.maxY, cam, 1380f) >= 223.99f)
        assertTrue(MapCameraMath.screenY(route.minY, cam, 1380f) <= 712.01f)
    }

    @Test fun shortRouteStaysCenteredAtTileLimit() {
        val route = MapBounds(0f, 0f, 10f, 10f)
        val cam = requireNotNull(MapCameraMath.fitRoute(route, 720f, 1520f, 48f, 160f, 640f, 128f, 6f))
        assertEquals(6f, cam.scale, .001f)
        assertEquals(296f, MapCameraMath.screenX(5f, cam, 720f), .001f)
        assertEquals(520f, MapCameraMath.screenY(5f, cam, 1520f), .001f)
    }

    @Test fun noViewportWhilePanelsAreBeingMeasured() {
        assertNull(MapCameraMath.fitRoute(MapBounds(0f, 0f, 20f, 20f), 720f, 800f, 48f, 180f, 640f, 128f, 6f))
    }
}
