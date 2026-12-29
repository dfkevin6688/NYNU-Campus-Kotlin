package cn.nynu.campusdemo

import cn.nynu.campusdemo.feature.map.CampusMapRegion
import java.time.LocalDate
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiPublicSighting
import cn.nynu.campusdemo.feature.cats.MimiSightingsArea
import cn.nynu.campusdemo.feature.cats.MimiSightingsHistory
import cn.nynu.campusdemo.feature.cats.MimiSightingsPage
import cn.nynu.campusdemo.feature.cats.MimiSightingsSummary
import cn.nynu.campusdemo.feature.cats.mimiDetailSightings
import cn.nynu.campusdemo.feature.cats.mimiSightingAreaLabel
import cn.nynu.campusdemo.feature.cats.mimiSightingLatestLabel
import cn.nynu.campusdemo.feature.cats.mimiSightingsPage
import cn.nynu.campusdemo.feature.cats.mimiSightingHistoryDays
import cn.nynu.campusdemo.feature.cats.mimiSightingsRequest
import cn.nynu.campusdemo.feature.cats.mimiPublicAreaRegion
import cn.nynu.campusdemo.feature.cats.mimiCapturedAt
import cn.nynu.campusdemo.feature.cats.mimiCapturedDateBeijing

class MimiSightingsTest {
    private fun row(date: String, area: String) = JSONObject().put("date", date).put("area", area)

    @Test fun latestPhotoAreaUnknownIsDistinctFromMissingLatestSighting() {
        val cat = JSONObject()
            .put("latest_photo_area", JSONObject.NULL)
            .put("latest_sighting", row("2026-12-22", "west"))
        val summary = mimiDetailSightings(cat)
        assertNull(summary.latestPhotoArea)
        assertEquals("未知", mimiSightingAreaLabel(summary.latestPhotoArea))
        assertEquals(MimiPublicSighting(LocalDate.parse("2026-12-22"), MimiSightingsArea.West), summary.latestSighting)
        assertEquals("2026-12-22 · 西区", mimiSightingLatestLabel(summary.latestSighting!!))
    }

    @Test fun detailWithNoAreaOrSightingStaysUnknownAndEmpty() {
        val summary = mimiDetailSightings(JSONObject()
            .put("latest_photo_area", JSONObject.NULL)
            .put("latest_sighting", JSONObject.NULL))
        assertNull(summary.latestPhotoArea)
        assertNull(summary.latestSighting)
        assertEquals("未知", mimiSightingAreaLabel(summary.latestPhotoArea))
    }

    @Test fun detailRejectsMalformedAreaOrDateInsteadOfGuessing() {
        assertEquals(MimiSightingsSummary(null, null),
            mimiDetailSightings(JSONObject().put("latest_photo_area", "north")
                .put("latest_sighting", row("2026-12-22", "north"))))
        assertEquals(MimiSightingsSummary(null, null),
            mimiDetailSightings(JSONObject().put("latest_photo_area", JSONObject.NULL)
                .put("latest_sighting", row("2026-13-40", "east"))))
    }

    @Test fun publicSightingJsonCarriesOnlyDateAndArea() {
        val json = MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.East).toJson()
        assertEquals(setOf("date", "area"), json.keys().asSequence().toSet())
        assertEquals("2026-12-23", json.getString("date"))
        assertEquals("east", json.getString("area"))
    }

    @Test fun sightingsPageValidatesShapeAndCursor() {
        val valid = JSONObject().put("cat_id", "mimi")
            .put("sightings_version", "v1")
            .put("items", JSONArray().put(row("2026-12-23", "east")).put(row("2026-12-22", "central")))
            .put("next_cursor", "cursor-2")
            .put("reset", false)
        val page = mimiSightingsPage(valid, "mimi")!!
        assertEquals("v1", page.version)
        assertEquals(2, page.items.size)
        assertEquals("cursor-2", page.nextCursor)
        assertFalse(page.reset)

        assertNull(mimiSightingsPage(JSONObject(valid.toString()), "other"))
        assertNull(mimiSightingsPage(JSONObject(valid.toString()).put("items", JSONArray().put(row("2026-12-23", "south"))), "mimi"))
        assertNull(mimiSightingsPage(JSONObject(valid.toString()).put("reset", "false"), "mimi"))
        assertNull(mimiSightingsPage(JSONObject(valid.toString()).put("next_cursor", "   "), "mimi"))
    }

    @Test fun historyPaginationReplacesOnResetOrVersionChangeAndDeduplicatesDates() {
        val first = MimiSightingsHistory("v1",
            listOf(MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.East)), "c2")
        val appended = first.next(MimiSightingsPage("mimi", "v1",
            listOf(
                MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.East),
                MimiPublicSighting(LocalDate.parse("2026-12-22"), MimiSightingsArea.West),
            ), "c3", false))
        assertEquals(2, appended.items.size)
        assertEquals("c3", appended.nextCursor)

        val reset = appended.next(MimiSightingsPage("mimi", "v2",
            listOf(MimiPublicSighting(LocalDate.parse("2026-12-21"), MimiSightingsArea.Central)), null, true))
        assertEquals("v2", reset.version)
        assertEquals(listOf(LocalDate.parse("2026-12-21")), reset.items.map { it.date })
        assertNull(reset.nextCursor)
    }

    @Test fun historyGroupsByDateDescendingAndDistrictOrder() {
        val items = listOf(
            MimiPublicSighting(LocalDate.parse("2026-12-21"), MimiSightingsArea.West),
            MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.West),
            MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.East),
            MimiPublicSighting(LocalDate.parse("2026-12-23"), MimiSightingsArea.East),
            MimiPublicSighting(LocalDate.parse("2026-12-22"), MimiSightingsArea.Central),
        )
        val days = mimiSightingHistoryDays(items)
        assertEquals(listOf(LocalDate.parse("2026-12-23"), LocalDate.parse("2026-12-22"), LocalDate.parse("2026-12-21")),
            days.map { it.date })
        assertEquals(listOf(MimiSightingsArea.East, MimiSightingsArea.West), days.first().rows.map { it.area })
    }

    @Test fun requestPairsCursorWithVersionAndRejectsInvalidLimits() {
        val first = mimiSightingsRequest("mimi", 20)!!
        assertEquals("mimi", first.getString("cat_id"))
        assertEquals(20, first.getInt("limit"))
        assertFalse(first.has("cursor"))
        assertFalse(first.has("sightings_version"))

        // 首屏：详情已带回 sightings_version，但还没有 cursor；必须照常发出。
        val firstWithVersion = mimiSightingsRequest("mimi", 20, null, "v1")!!
        assertEquals("mimi", firstWithVersion.getString("cat_id"))
        assertEquals(20, firstWithVersion.getInt("limit"))
        assertEquals("v1", firstWithVersion.getString("sightings_version"))
        assertFalse(firstWithVersion.has("cursor"))

        val next = mimiSightingsRequest("mimi", 100, "c2", "v1")!!
        assertEquals("c2", next.getString("cursor"))
        assertEquals("v1", next.getString("sightings_version"))

        assertNull(mimiSightingsRequest("mimi", 0))
        assertNull(mimiSightingsRequest("mimi", 101))
        assertNull(mimiSightingsRequest("bad id", 20))
        assertNull(mimiSightingsRequest("mimi", 20, "c2", null))
        assertNull(mimiSightingsRequest("mimi", 20, "   ", "v1"))
        assertNull(mimiSightingsRequest("mimi", 20, null, "   "))
        assertNull(mimiSightingsRequest("mimi", 20, null, "v".repeat(513)))
    }

    @Test fun districtLinksUseExistingLocalMapZoneIds() {
        assertEquals(CampusMapRegion.East, mimiPublicAreaRegion(MimiSightingsArea.East))
        assertEquals(CampusMapRegion.Central, mimiPublicAreaRegion(MimiSightingsArea.Central))
        assertEquals(CampusMapRegion.West, mimiPublicAreaRegion(MimiSightingsArea.West))
        assertTrue(CampusMapRegion.entries.all { region -> mimiPublicAreaRegion(MimiSightingsArea.parse(region.zoneId)!!) == region })
    }

    @Test fun capturedAtNeverFabricatesTimeOrUsesUploadTime() {
        assertNull(mimiCapturedAt(null))
        assertNull(mimiCapturedAt(""))
        assertNull(mimiCapturedAt("2026-12-23 19:20:00"))
        val captured = mimiCapturedAt("2026-12-23T19:20:00+08:00")!!
        assertEquals(LocalDate.parse("2026-12-23"), mimiCapturedDateBeijing(captured))
        val utcLate = mimiCapturedAt(OffsetDateTime.parse("2026-12-23T17:00:00Z").toString())!!
        assertEquals(LocalDate.parse("2026-12-24"), mimiCapturedDateBeijing(utcLate))
    }
}
