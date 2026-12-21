package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P4.10 现场校准数据模型/过滤统计/合并/导出/ZIP/存储恢复单元测试（纯 JVM，不依赖 Android 定位）。 */
class CampusCalibrationTest {
    private val projector = CampusLocationProjector(112.48251, 32.9760)

    private fun fixAt(x: Float, y: Float, accuracy: Float, tMs: Long, mock: Boolean = false, provider: String = "gps"): WgsFix {
        val wgs = projector.localToWgs(x, y)!!
        return WgsFix(lon = wgs[0], lat = wgs[1], accuracyM = accuracy, timestampMs = tMs, source = provider, mock = mock)
    }

    @Test fun gpsSamplingFiltersStaleDuplicateAndBadAccuracyWhileKeepingAllRawSamples() {
        val start = 100_000L
        val raw = listOf(
            fixAt(10.5f, 20.2f, 5f, start + 1000),
            fixAt(9.6f, 20.3f, 6f, start + 2000),
            fixAt(10.1f, 19.9f, 4f, start + 3000),
            fixAt(10.2f, 20.0f, 999f, start + 4000),            // 精度异常
            fixAt(10.0f, 20.1f, 7f, start + 5000),
            fixAt(10.0f, 20.1f, 7f, start + 5000),             // 重复时间戳
            fixAt(10.2f, 20.0f, 6f, start - 60_000),           // 过期
            fixAt(10.3f, 20.2f, 8f, start + 9000),
        )
        val r = CalibrationGps.filterAndStat(raw, start, start + 9000, projector, refX = 10.4f, refY = 20.0f)
        assertEquals(raw.size, r.rawCount)
        assertEquals(raw.size, r.samples.size) // 原始样本全部保留（含过滤原因）
        assertEquals(5, r.validCount)
        assertEquals(3, r.samples.count { !it.accepted })
        assertTrue(r.rejectCounts.values.sum() == 3)
        assertTrue(r.rejectCounts.keys.any { "精度异常" in it })
        assertTrue(r.rejectCounts.keys.any { "过期" in it })
        assertTrue(r.rejectCounts.keys.any { "重复时间戳" in it })
        // 均值只统计有效样本：(10.5+9.6+10.1+10.0+10.3)/5 = 10.1
        assertEquals(10.1f, r.avgX, 0.25f)
        assertEquals(20.14f, r.avgY, 0.25f)
        assertTrue(r.medianX in 9.6f..10.5f && r.medianY in 19.9f..20.3f)
        assertTrue(r.dispersionM > 0.05f && r.p90RadiusM >= r.dispersionM * 0.9f)
        // 偏差相对手动参考点（参考点非测绘真值，仅差值）
        assertEquals(r.avgX - 10.4f, r.eastOffsetM!!, 0.001f)
        assertEquals(r.avgY - 20.0f, r.northOffsetM!!, 0.001f)
        assertEquals(kotlin.math.hypot(r.eastOffsetM!!, r.northOffsetM!!), r.totalOffsetM!!, 0.001f)
        assertEquals(CalibStability.GOOD, r.stability)
        assertFalse(r.suggestResample)
        // 平均坐标可反算 WGS84
        val back = projector.wgsToLocal(r.avgLon, r.avgLat)!!
        assertEquals(r.avgX.toDouble(), back[0], 0.01)
        assertEquals(r.avgY.toDouble(), back[1], 0.01)
    }

    @Test fun gpsSamplingWithoutValidSamplesIsUnusableAndLargeOffsetSuggestsResample() {
        val start = 200_000L
        val bad = listOf(fixAt(1f, 1f, 500f, start + 1000), fixAt(1f, 1f, 0f, start + 2000))
        val r0 = CalibrationGps.filterAndStat(bad, start, start + 3000, projector, 0f, 0f)
        assertFalse(r0.usable)
        assertTrue(r0.suggestResample)
        assertTrue(r0.eastOffsetM == null && r0.totalOffsetM == null)
        assertNull(
            CalibrationGps.toControlPoint(
                r0, "x", 1L, "west", "p", "", CalibEnvironment.OTHER, "", start, start + 3000,
                0f, 0f, "2.5D 矢量地面", "v", CalibOrigin(),
            ),
        )
        // 有效但样本少且相对参考点偏移大 → 建议重新采集
        val few = listOf(
            fixAt(0f, 0f, 5f, start + 1000), fixAt(0f, 0f, 5f, start + 2000),
            fixAt(0f, 0f, 5f, start + 3000), fixAt(0f, 0f, 5f, start + 4000),
        )
        val r1 = CalibrationGps.filterAndStat(few, start, start + 5000, projector, refX = 40f, refY = 0f)
        assertTrue(r1.usable); assertTrue(r1.suggestResample) // 有效<5 且综合偏差 40m
        assertEquals(-40f, r1.eastOffsetM!!, 0.2f)
        assertEquals(CalibStability.POOR, r1.stability)
    }

    @Test fun gpsControlPointRoundTripKeepsOriginAndCaveatFields() {
        val start = 300_000L
        val raw = (0 until 6).map { i -> fixAt(5f + i * 0.1f, 9f - i * 0.05f, 5f + i, start + 1000L * (i + 1)) }
        val res = CalibrationGps.filterAndStat(raw, start, start + 7000, projector, 5.2f, 8.9f)
        val origin = CalibOrigin(CalibOriginSource.EMULATOR_OR_MOCK, simulated = true, manualTest = false, fieldConfirmed = false, reviewed = false)
        val pt = CalibrationGps.toControlPoint(
            res, "gps-1", 999L, "west", "[W1] 西区图书馆", "W1", CalibEnvironment.BUILDING_ENTRANCE,
            "带壳，阴天", start, start + 7000, 5.2f, 8.9f, "2.5D 矢量地面", "map-v1", origin,
        )!!
        val decoded = GpsControlPoint.decode(JSONObject(pt.encode().toString()))!!
        assertEquals(pt.id, decoded.id)
        assertEquals(pt.validCount, decoded.validCount)
        assertEquals(pt.avgX, decoded.avgX, 0.001f)
        assertEquals(pt.eastOffsetM, decoded.eastOffsetM, 0.001f)
        assertEquals(pt.refLayer, decoded.refLayer)
        assertEquals("campus_local_m", decoded.refCoordSys)
        assertEquals(pt.samples.size, decoded.samples.size)
        assertTrue(decoded.origin.simulated)
        assertFalse(decoded.origin.eligibleForCalibration)
        assertTrue(origin.summary.contains("模拟位置") && origin.summary.contains("待审核"))
        // 仅现场真机 + 现场确认才具备校准参考资格（仍需人工审核）
        assertTrue(CalibOrigin(CalibOriginSource.REAL_DEVICE_FIELD, false, false, true, false).eligibleForCalibration)
        assertFalse(CalibOrigin(CalibOriginSource.REAL_DEVICE_FIELD, false, true, true, false).eligibleForCalibration)
        assertFalse(CalibOrigin(CalibOriginSource.IMPORTED, false, false, true, true).eligibleForCalibration)
    }

    @Test fun collectionMergeDeduplicatesUpdatesNewerAndZipRoundTrips() {
        val base = CalibrationCollection(
            updatedAtMs = 1L,
            gpsPoints = listOf(
                GpsControlPoint(
                    id = "g1", createdAtMs = 100, zone = "west", placeName = "[W1] 测试点", presetId = "W1",
                    startedAtMs = 0, endedAtMs = 25000, durationMs = 25000, refX = -567f, refY = 205f,
                    refLayer = "2.5D 矢量地面", rawCount = 8, validCount = 6, avgLon = 112.47, avgLat = 32.97,
                    avgX = -566f, avgY = 206f, medianX = -566f, medianY = 206f, dispersionM = 1.2f,
                    accuracyMedianM = 6f, eastOffsetM = 1f, northOffsetM = 1f, totalOffsetM = 1.414f,
                    stability = "稳定", suggestResample = false, mapVersion = "v1", samples = emptyList(),
                    origin = CalibOrigin(CalibOriginSource.REAL_DEVICE_FIELD, false, false, true, false),
                ),
            ),
            entrances = listOf(
                EntranceSurveyRecord("e1", 5573, "张衡教学楼", "南门", -445f, 300f, 0, CalibEntranceSide.SOUTH, CalibEntranceUsage.MAIN, true, false, true, false, false, note = "原备注", createdAtMs = 100, updatedAtMs = 100)
            ),
            roads = listOf(
                RoadVerifyRecord("r1", 42, 1f, 2f, listOf(10, 11), listOf("主路", "支路"), decision = CalibRoadDecision.STRAIGHT_ONLY, explicitTurns = listOf("10|11"), createdAtMs = 100, updatedAtMs = 100)
            ),
            indoor = listOf(
                IndoorConnectionRecord("i1", 5571, "西区图书馆", 0, CalibIndoorKind.DOOR, 3f, 4f, corridorHint = "东侧走廊", verdict = CalibIndoorVerdict.CONFIRM, createdAtMs = 100, updatedAtMs = 100)
            ),
        )
        // 编解码往返
        val decoded = CalibrationCollection.decode(base.encode())!!
        assertEquals(4, decoded.total)
        assertEquals(base.entrances[0].side, decoded.entrances[0].side)
        assertEquals(base.roads[0].explicitTurns, decoded.roads[0].explicitTurns)
        assertEquals(base.indoor[0].verdict, decoded.indoor[0].verdict)
        assertNull(CalibrationCollection.decode("not-json"))
        assertNull(CalibrationCollection.decode("""{"schema":2}"""))
        // 同内容合并 → 全部识别为重复
        val dupRes = CalibrationMerge.merge(base, decoded, 500L)
        assertEquals(4, dupRes.duplicates)
        assertEquals(0, dupRes.updated)
        assertEquals(4, dupRes.merged.total)
        // 更新版本（updatedAt 更新 / 新增一条）→ 覆盖旧记录并新增
        val newer = base.copy(
            entrances = listOf(base.entrances[0].copy(note = "新备注", updatedAtMs = 200, usage = CalibEntranceUsage.ACCESSIBLE)),
            indoor = base.indoor + base.indoor[0].copy(id = "i2", x = 30f, y = 40f),
        )
        val merged = CalibrationMerge.merge(base, newer, 600L).merged
        assertEquals(5, merged.total)
        assertEquals("新备注", merged.entrances[0].note)
        assertEquals(CalibEntranceUsage.ACCESSIBLE, merged.entrances[0].usage)
        assertEquals("", merged.gpsPoints[0].note) // 未被覆盖
        // 导出：JSON / GeoJSON / CSV / ZIP 往返
        val geo = CalibGeoOrigin(projector.let { 112.48251 }, 32.9760)
        val fullObj = JSONObject(CalibrationExport.fullJson(base))
        assertEquals(1, fullObj.getJSONArray("gpsPoints").length())
        assertEquals(1, fullObj.getJSONArray("entrances").length())
        assertEquals(1, fullObj.getJSONArray("roads").length())
        assertEquals(1, fullObj.getJSONArray("indoor").length())
        val typed = CalibrationExport.parseImport(CalibrationExport.entranceJson(base, 1L).toByteArray(Charsets.UTF_8))
        assertEquals(1, typed?.entrances?.size)
        val gj = JSONObject(CalibrationExport.gpsGeoJson(base, geo))
        assertEquals("FeatureCollection", gj.getString("type"))
        assertEquals(1, gj.getJSONArray("features").length())
        val coords = gj.getJSONArray("features").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        val backLocal = projector.wgsToLocal(coords.getDouble(0), coords.getDouble(1))!!
        assertEquals(-566.0, backLocal[0], 0.5)
        assertEquals(206.0, backLocal[1], 0.5)
        val csv = CalibrationExport.gpsCsv(base)
        assertEquals(2, csv.trim().lines().size)
        assertTrue(csv.contains("eastOffsetM"))
        val zip = CalibrationExport.zipBundle(base, geo, emptyList(), setOf(5571), 123L)
        assertTrue(zip.size > 200 && zip[0] == 'P'.code.toByte())
        val parsed = CalibrationExport.parseImport(zip)!!
        assertEquals(4, parsed.total)
        assertEquals(1, parsed.gpsPoints.size)
        assertEquals("原备注", parsed.entrances[0].note)
        // 单文件 JSON 导入
        val single = CalibrationExport.parseImport(CalibrationCollection.decodeAny(base.encode())!!.encode().toByteArray())!!
        assertEquals(4, single.total)
        assertNull(CalibrationExport.parseImport("garbage".toByteArray()))
    }

    @Test fun fileStoreAtomicSaveAndBackupRecoveryKeepsFieldData() {
        val dir = Files.createTempDirectory("calib-store").toFile()
        try {
            val store = CalibrationFileStore(dir)
            assertTrue(store.load().collection.total == 0 && store.load().warning == null)
            val c1 = CalibrationCollection(
                updatedAtMs = 10L,
                entrances = listOf(EntranceSurveyRecord("e1", 5571, "西区图书馆", "正门", -567f, 205f, 0, note = "首次", createdAtMs = 10)),
            )
            assertTrue(store.save(c1))
            val loaded = store.load()
            assertFalse(loaded.recoveredFromBackup)
            assertEquals("首次", loaded.collection.entrances[0].note)
            // 第二次保存生成备份；随后模拟主文件损坏
            val c2 = c1.copy(updatedAtMs = 20L, entrances = c1.entrances.map { it.copy(note = "第二次") })
            assertTrue(store.save(c2))
            File(dir, "collection-v1.json").writeText("{broken-json", Charsets.UTF_8)
            val recovered = store.load()
            assertTrue(recovered.recoveredFromBackup)
            assertNotNull(recovered.warning)
            assertEquals("首次", recovered.collection.entrances[0].note) // 备份是上一版
            assertTrue(File(dir, "collection-v1.json").isFile) // 主文件已恢复
            assertTrue(dir.listFiles()!!.any { it.name.startsWith("collection-v1.corrupt-") })
            // 主文件缺失但备份在 → 从备份恢复
            File(dir, "collection-v1.json").delete()
            val fromBak = store.load()
            assertTrue(fromBak.recoveredFromBackup)
            assertEquals(1, fromBak.collection.total)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun presetsRoadCrossingsAndProgressSummariesAreConsistent() {
        val presets = CalibrationPresets.REFERENCE_POINTS
        assertEquals(15, presets.size)
        assertEquals(5, presets.count { it.zone == "west" })
        assertEquals(5, presets.count { it.zone == "central" })
        assertEquals(5, presets.count { it.zone == "east" })
        assertEquals(15, presets.map { it.id }.toSet().size)
        // 合成小网络：节点 1 为未核实内部交叉（allowTransfer=0），连接道路 7 与 8
        val netText = JSONObject()
            .put("schema", 1).put("version", "test").put("status", "inferred")
            .put("origin", org.json.JSONArray().put(112.48251).put(32.976)).put("kx", 93387.0).put("ky", 110540.0)
            .put("nodes", org.json.JSONArray()
                .put(org.json.JSONArray().put(0.0).put(0.0).put(1))
                .put(org.json.JSONArray().put(10.0).put(0.0).put(0))
                .put(org.json.JSONArray().put(10.0).put(10.0).put(1)))
            .put("edges", org.json.JSONArray()
                .put(org.json.JSONArray().put(0).put(1).put(7).put(10000).put(0).put("footway").put("主路").put(org.json.JSONArray().put(0.0).put(0.0).put(10.0).put(0.0)))
                .put(org.json.JSONArray().put(1).put(2).put(8).put(10000).put(0).put("footway").put("支路").put(org.json.JSONArray().put(10.0).put(0.0).put(10.0).put(10.0))))
            .toString()
        val net = NavNetwork.parse(netText)!!
        val crossings = CalibrationRoadNodes.unverifiedCrossings(net)
        assertEquals(1, crossings.size)
        val node = crossings[0]
        assertEquals(1, node.nodeId)
        assertEquals(listOf(7, 8), node.roadIds)
        assertEquals(listOf("主路", "支路"), node.roadNames)
        assertEquals(listOf("7|8"), node.turnKeys)
        assertEquals("主路 ↔ 支路", node.turnLabel("7|8"))
        // 进度与分区统计
        val coll = CalibrationCollection(
            gpsPoints = listOf(
                samplePoint("a", "west", "W1", 2f, 0f, 2f, false),
                samplePoint("b", "west", "", 4f, 0f, 4f, false),
                samplePoint("c", "east", "E1", -3f, 4f, 5f, true),
            ),
            entrances = listOf(EntranceSurveyRecord("e1", 5573, "张衡教学楼", "南门", 0f, 0f, 0, createdAtMs = 1)),
            roads = listOf(RoadVerifyRecord("r1", 1, 10f, 0f, listOf(7, 8), listOf("主路", "支路"), createdAtMs = 1)),
            indoor = listOf(IndoorConnectionRecord("i1", 5571, "西区图书馆", 0, CalibIndoorKind.DOOR, 0f, 0f, createdAtMs = 1)),
        )
        val zones = CalibrationAnalytics.zoneSummaries(coll.gpsPoints)
        assertEquals(listOf("west", "east"), zones.map { it.zone })
        assertEquals(2, zones[0].count)
        assertEquals(3f, zones[0].avgTotalM, 0.01f)
        assertEquals(3f, zones[0].medianTotalM, 0.01f)
        assertEquals(0, zones[1].eligibleCount) // 模拟记录不计入正式校准资格
        val prog = CalibrationAnalytics.progress(coll, crossings, setOf(5571, 5573, 5569))
        assertEquals(2, prog.gpsPresetCovered)
        assertEquals(15, prog.gpsPresetTotal)
        assertEquals(1, prog.entranceBatch1Covered)
        assertEquals(5, prog.entranceBatch1Total)
        assertEquals(1, prog.roadCrossingsCovered)
        assertEquals(1, prog.roadCrossingsTotal)
        assertEquals(1, prog.indoorBuildingsCovered)
        assertEquals(1, prog.simulatedCount)
        assertEquals(1, CalibrationAnalytics.indoorPilotCovered(coll))
        // 汇总 JSON 含模拟提示与分区
        val summary = JSONObject(CalibrationExport.summaryJson(coll, crossings, setOf(5571, 5573), 9L))
        assertEquals(1, summary.getJSONObject("counts").getInt("simulated"))
        assertEquals("west", summary.getJSONArray("gpsZones").getJSONObject(0).getString("zone"))
        // 路口组合键归一化 + 已登记记录键匹配
        assertEquals("7|8", CalibRoadNode.turnKey(8, 7))
        assertTrue(CalibrationMerge.merge(CalibrationCollection(roads = listOf(coll.roads[0])), CalibrationCollection(), 1L).merged.roads.isNotEmpty())
    }

    private fun samplePoint(
        id: String, zone: String, preset: String, east: Float, north: Float, total: Float, simulated: Boolean,
    ): GpsControlPoint = GpsControlPoint(
        id = id, createdAtMs = 1L, zone = zone, placeName = id, presetId = preset, startedAtMs = 0, endedAtMs = 1000,
        durationMs = 1000, refX = 0f, refY = 0f, refLayer = "2.5D 矢量地面", rawCount = 6, validCount = 6,
        avgLon = 112.48, avgLat = 32.97, avgX = 1f, avgY = 1f, medianX = 1f, medianY = 1f, dispersionM = 1f,
        accuracyMedianM = 6f, eastOffsetM = east, northOffsetM = north, totalOffsetM = total, stability = "稳定",
        suggestResample = false, mapVersion = "v", samples = emptyList(),
        origin = CalibOrigin(if (simulated) CalibOriginSource.EMULATOR_OR_MOCK else CalibOriginSource.REAL_DEVICE_FIELD, simulated, false, !simulated, false),
    )
}

